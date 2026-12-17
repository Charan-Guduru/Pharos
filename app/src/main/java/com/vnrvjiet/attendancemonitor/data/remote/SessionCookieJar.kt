package com.vnrvjiet.attendancemonitor.data.remote

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

class SessionCookieJar : CookieJar {
    private data class CookieKey(val name: String, val domain: String, val path: String)
    private val cookieStore = mutableMapOf<CookieKey, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        cookies.forEach { cookie ->
            val key = CookieKey(cookie.name, cookie.domain, cookie.path)
            if (cookie.expiresAt <= now) cookieStore.remove(key) else cookieStore[key] = cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookieStore.values.removeAll { it.expiresAt <= now }
        return cookieStore.values.filter { it.matches(url) }
    }

    @Synchronized
    fun clear() {
        cookieStore.clear()
    }
}
