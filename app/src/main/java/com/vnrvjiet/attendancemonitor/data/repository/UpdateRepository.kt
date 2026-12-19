package com.vnrvjiet.attendancemonitor.data.repository

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.content.FileProvider
import com.vnrvjiet.attendancemonitor.BuildConfig
import com.vnrvjiet.attendancemonitor.MainActivity
import com.vnrvjiet.attendancemonitor.R
import com.vnrvjiet.attendancemonitor.data.model.GitHubRelease
import com.vnrvjiet.attendancemonitor.data.model.UpdateManifest
import com.vnrvjiet.attendancemonitor.data.remote.UpdateApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.File
import java.util.concurrent.TimeUnit

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    data class Available(val manifest: UpdateManifest, val isManual: Boolean) : UpdateState()
    object NotAvailable : UpdateState()
    data class Error(val message: String) : UpdateState()
    data class Downloading(val progress: Int) : UpdateState()
    data class ReadyToInstall(val uri: Uri, val manifest: UpdateManifest) : UpdateState()
    data class DownloadFailed(val message: String) : UpdateState()
}

class UpdateRepository private constructor(private val context: Context) {

    private val TAG = "UpdateRepository"
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile
        private var INSTANCE: UpdateRepository? = null

        fun getInstance(context: Context): UpdateRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: UpdateRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private val api: UpdateApi by lazy {
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
        Retrofit.Builder()
            .baseUrl("https://api.github.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(UpdateApi::class.java)
    }

    suspend fun checkForUpdate(manualCheck: Boolean = false) {
        if (_updateState.value is UpdateState.Checking || _updateState.value is UpdateState.Downloading) {
            return
        }

        if (manualCheck) {
            _updateState.value = UpdateState.Checking
        }
        
        try {
            val response = api.getLatestRelease(BuildConfig.GITHUB_OWNER, BuildConfig.GITHUB_REPO)
            if (response.isSuccessful) {
                val release = response.body()
                if (release != null) {
                    val manifest = parseGitHubRelease(release, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                    if (manifest != null) {
                        val currentVersionCode = BuildConfig.VERSION_CODE
                        if (manifest.versionCode > currentVersionCode) {
                            if (manualCheck) {
                                _updateState.value = UpdateState.Available(manifest, true)
                            } else {
                                handleAutomaticUpdateDetection(manifest)
                            }
                        } else {
                            if (manualCheck) {
                                _updateState.value = UpdateState.NotAvailable
                            }
                        }
                    } else {
                        if (manualCheck) _updateState.value = UpdateState.Error("Invalid release information")
                    }
                } else {
                    if (manualCheck) _updateState.value = UpdateState.Error("No release found")
                }
            } else {
                if (manualCheck) _updateState.value = UpdateState.Error("GitHub API Error: ${response.code()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Update check failed", e)
            if (manualCheck) {
                _updateState.value = UpdateState.Error("Unable to check for updates. Please try again later.")
            }
        }
    }

    private suspend fun handleAutomaticUpdateDetection(manifest: UpdateManifest) {
        val settings = SettingsRepository.getInstance(context)
        val lastPromptAt = settings.lastUpdatePromptAt.first()
        val oneMonthMillis = 30L * 24 * 60 * 60 * 1000
        
        // We only show the AUTOMATIC prompt once per month.
        if (System.currentTimeMillis() - lastPromptAt > oneMonthMillis) {
            _updateState.value = UpdateState.Available(manifest, isManual = false)
            showUpdateNotification(manifest)
            settings.setLastUpdatePromptAt(System.currentTimeMillis())
        } else {
            Log.d(TAG, "Automatic update prompt suppressed by monthly timer.")
        }
    }

    private fun showUpdateNotification(manifest: UpdateManifest) {
        // We reuse the existing notification channel for simplicity, or create a new one.
        val title = "Pharos update available"
        val message = "Version ${manifest.versionName} is ready to download."
        
        // We need a specific action to open the update dialog.
        // We can just open the MainActivity and let it handle the UpdateState
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra("SHOW_UPDATE_DIALOG", true)
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = NotificationCompat.Builder(context, "pharos_notifications")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        with(NotificationManagerCompat.from(context)) {
            try {
                notify(2001, builder.build())
            } catch (e: SecurityException) {
                // Ignore missing POST_NOTIFICATIONS permission
            }
        }
    }

    fun dismissUpdate() {
        _updateState.value = UpdateState.Idle
    }

    fun downloadAndInstallUpdate(manifest: UpdateManifest) {
        if (_updateState.value is UpdateState.Downloading) return
        _updateState.value = UpdateState.Downloading(0)
        downloadScope.launch {
            val downloadManager = context.getSystemService(DownloadManager::class.java)
            var downloadId: Long? = null
            try {
                val directory = checkNotNull(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS))
                val fileName = "pharos_update.apk"
                val file = File(directory, fileName)
                check(!file.exists() || file.delete())

                val request = DownloadManager.Request(Uri.parse(manifest.downloadUrl))
                    .setTitle("Downloading Pharos update")
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)
                downloadId = downloadManager.enqueue(request)
                val query = DownloadManager.Query().setFilterById(downloadId)
                while (true) {
                    val status = downloadManager.query(query)?.use { cursor ->
                        check(cursor.moveToFirst())
                        cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    } ?: error("Update download is missing")
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> break
                        DownloadManager.STATUS_FAILED -> error("Update download failed")
                        else -> delay(500)
                    }
                }

                @Suppress("DEPRECATION")
                val apk = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
                if (apk == null || apk.packageName != BuildConfig.APPLICATION_ID ||
                    PackageInfoCompat.getLongVersionCode(apk) <= BuildConfig.VERSION_CODE
                ) {
                    downloadManager.remove(downloadId)
                    _updateState.value = UpdateState.DownloadFailed("The downloaded APK cannot update this app.")
                    return@launch
                }
                val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
                _updateState.value = UpdateState.ReadyToInstall(uri, manifest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                downloadId?.let { runCatching { downloadManager.remove(it) } }
                Log.e(TAG, "Update download failed", e)
                _updateState.value = UpdateState.DownloadFailed("Could not download the update. Please try again.")
            }
        }
    }

    fun installUpdate(uri: Uri) {
        val ready = _updateState.value as? UpdateState.ReadyToInstall ?: return
        if (uri != ready.uri) return
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Installation intent failed", e)
            _updateState.value = UpdateState.DownloadFailed("Could not launch package installer")
        }
    }
}

internal fun parseGitHubRelease(release: GitHubRelease, localName: String, localCode: Int): UpdateManifest? {
    // GitHub can omit the release title and notes.
    val versionPattern = Regex("""[vV]?(\d+(?:\.\d+)*)(?:\s+\(\d+\))?""")
    val tag = release.tagName?.trim() ?: return null
    val remoteName = versionPattern.matchEntire(tag)?.groupValues?.get(1) ?: return null
    val remote = remoteName.split('.').map { it.toIntOrNull() ?: return null }
    val local = localName.split('.').map { it.toIntOrNull() ?: return null }
    val codePattern = Regex("""\((\d+)\)""")
    val explicitCode = release.name?.let(codePattern::find) ?: codePattern.find(tag)
    val code = if (explicitCode != null) {
        explicitCode.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    } else {
        val differingIndex = (0 until maxOf(remote.size, local.size)).firstOrNull {
            remote.getOrElse(it) { 0 } != local.getOrElse(it) { 0 }
        }
        if (differingIndex != null && remote.getOrElse(differingIndex) { 0 } > local.getOrElse(differingIndex) { 0 }) {
            localCode + 1
        } else localCode
    }
    val apk = release.assets.orEmpty().firstOrNull {
        it.name?.endsWith(".apk", ignoreCase = true) == true &&
            it.downloadUrl?.startsWith("https://github.com/", ignoreCase = true) == true
    } ?: return null
    return UpdateManifest(code, remoteName, requireNotNull(apk.downloadUrl), release.body.orEmpty())
}
