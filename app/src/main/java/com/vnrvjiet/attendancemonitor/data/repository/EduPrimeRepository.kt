package com.vnrvjiet.attendancemonitor.data.repository

import com.google.gson.JsonParseException
import com.google.gson.stream.MalformedJsonException
import com.vnrvjiet.attendancemonitor.data.model.LoginResult
import com.vnrvjiet.attendancemonitor.data.remote.EduPrimeApi
import com.vnrvjiet.attendancemonitor.data.remote.SessionCookieJar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class EduPrimeRepository {
    private val cookieJar = SessionCookieJar()
    private val BASE_URL = "https://automation.vnrvjiet.ac.in/"
    
    private val okHttpClient = OkHttpClient.Builder().apply {
        cookieJar(cookieJar)
        connectTimeout(30, TimeUnit.SECONDS)
        readTimeout(30, TimeUnit.SECONDS)
        callTimeout(45, TimeUnit.SECONDS)
        retryOnConnectionFailure(false)
        followRedirects(true)
        followSslRedirects(true)
    }.build()

    private val api = Retrofit.Builder()
        .baseUrl(BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(ScalarsConverterFactory.create())
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(EduPrimeApi::class.java)

    suspend fun testLogin(user: String, pass: String, dob: String): LoginResult {
        return try {
            cookieJar.clear()
            performLogin(user, pass, dob)
        } catch (e: UnknownHostException) {
            LoginResult.NetworkUnavailable
        } catch (e: SocketTimeoutException) {
            LoginResult.Timeout
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SyncException) {
            exception.httpStatus?.let { LoginResult.HttpError(it) }
                ?: LoginResult.Error(exception.category.message)
        } catch (_: Exception) {
            LoginResult.Error("Unable to check EduPrime login.")
        } finally {
            cookieJar.clear()
        }
    }

    private suspend fun performLogin(user: String, pass: String, dob: String): LoginResult {
        if (user.isEmpty() || pass.isEmpty()) {
            return LoginResult.InvalidCredentials
        }

        val loginPageResponse = api.getLoginPage()
        if (!loginPageResponse.isSuccessful) {
            throw portalHttpFailure(loginPageResponse.code(), loginPageResponse.headers()["Retry-After"], authenticated = false)
        }
        
        val html = loginPageResponse.body() ?: return LoginResult.UnexpectedResponse
        val document = Jsoup.parse(html)
        val token = document.select("input[name=__RequestVerificationToken]").`val`() ?: ""
        val captchaId = document.select("input[name=xCaptchaId]").`val`() ?: ""
        
        if (token.isEmpty()) return LoginResult.TokenExtractionFailed

        val loginResponse = api.login(
            tokenHeader = token,
            referer = BASE_URL,
            origin = BASE_URL.trimEnd('/'),
            token = MultipartBody.Part.createFormData("__RequestVerificationToken", token),
            username = MultipartBody.Part.createFormData("username", user),
            password = MultipartBody.Part.createFormData("xpassword", pass),
            captchaId = MultipartBody.Part.createFormData("xCaptchaId", captchaId),
            captchaAnswer = MultipartBody.Part.createFormData("xCaptchaAnswer", ""),
            dob = MultipartBody.Part.createFormData("xDob", dob)
        )
        
        if (!loginResponse.isSuccessful) {
            throw portalHttpFailure(loginResponse.code(), loginResponse.headers()["Retry-After"], authenticated = false)
        }
        val responseBody = loginResponse.body() ?: ""
        val isStatusSuccess = responseBody.contains("\"Status\":1")
        val isStatusFailure = responseBody.contains("\"Status\":0") || responseBody.contains("Invalid Username or Password", ignoreCase = true)
        
        return if (isStatusSuccess) {
            LoginResult.Success
        } else if (isStatusFailure) {
            LoginResult.InvalidCredentials
        } else {
            LoginResult.AuthenticationFailed
        }
    }

    internal suspend fun fetchAttendance(user: String, pass: String, dob: String): PortalSemesterAttendance {
        var authenticated = false
        try {
            cookieJar.clear()

            when (performLogin(user, pass, dob)) {
                LoginResult.Success -> authenticated = true
                LoginResult.InvalidCredentials -> throw SyncException(SyncFailure.AUTHENTICATION)
                else -> throw SyncException(SyncFailure.INVALID_RESPONSE)
            }

            val stdInfoResponse = api.getStdInfo()
            if (!stdInfoResponse.isSuccessful) {
                throw portalHttpFailure(stdInfoResponse.code(), stdInfoResponse.headers()["Retry-After"], authenticated = true)
            }
            val studentId = stdInfoResponse.body()?.let(::extractStudentId)
                ?: throw SyncException(SyncFailure.INVALID_RESPONSE)

            val attendanceResponse = api.getAttendanceData(studentId)
            if (!attendanceResponse.isSuccessful) {
                throw portalHttpFailure(attendanceResponse.code(), attendanceResponse.headers()["Retry-After"], authenticated = true)
            }
            val response = attendanceResponse.body() ?: throw SyncException(SyncFailure.INVALID_RESPONSE)
            if (response.status != 1) throw SyncException(SyncFailure.PORTAL)

            return PortalSemesterAttendance(
                response.semesterId?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in setOf("undefined", "null", "0") },
                EduPrimeAttendanceParser.parse(response.data ?: throw SyncException(SyncFailure.INVALID_RESPONSE))
            )
        } catch (exception: SocketTimeoutException) {
            throw SyncException(SyncFailure.TIMEOUT)
        } catch (exception: JsonParseException) {
            throw SyncException(SyncFailure.INVALID_RESPONSE)
        } catch (exception: MalformedJsonException) {
            throw SyncException(SyncFailure.INVALID_RESPONSE)
        } catch (exception: IOException) {
            currentCoroutineContext().ensureActive()
            throw SyncException(SyncFailure.NETWORK)
        } finally {
            try {
                currentCoroutineContext().ensureActive()
                if (authenticated) withTimeoutOrNull(5_000) { api.logout() }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
            } finally {
                cookieJar.clear()
            }
        }
    }

    private fun extractStudentId(html: String): String? {
        val studentIdRegex = "GetStdAttPer\\?studentId=([^&]+)".toRegex(RegexOption.IGNORE_CASE)
        val match = studentIdRegex.find(html)
        val studentId = match?.groupValues?.get(1)
        
        if (!studentId.isNullOrEmpty()) return studentId
        
        val jsRegex = "studentId\\s*[:=]\\s*['\"]([^'\"]+)['\"]".toRegex(RegexOption.IGNORE_CASE)
        jsRegex.find(html)?.groupValues?.get(1)?.let { return it }
        
        return null
    }
}
