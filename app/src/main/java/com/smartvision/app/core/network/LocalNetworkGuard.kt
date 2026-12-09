package com.smartvision.app.core.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress

/**
 * Enforces security requirement: cleartext HTTP is only permitted for local/private RFC1918
 * addresses (such as the XIAO ESP32-S3 camera stream). Any public host must use HTTPS.
 */
object LocalNetworkGuard {

    fun isAllowedCleartextHost(host: String): Boolean {
        val trimmed = host.trim().lowercase()
        if (trimmed == "localhost" || trimmed == "127.0.0.1") return true
        return try {
            val parts = trimmed.split(".")
            if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                val a = parts[0].toInt()
                val b = parts[1].toInt()
                a == 10 ||
                    (a == 192 && b == 168) ||
                    (a == 172 && b in 16..31) ||
                    (a == 169 && b == 254) ||
                    a == 127
            } else {
                val addr = InetAddress.getByName(trimmed)
                addr.isSiteLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress
            }
        } catch (_: Exception) {
            false
        }
    }

    class CleartextLocalOnlyInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            if (!req.isHttps && !isAllowedCleartextHost(req.url.host)) {
                throw IOException("Blocked insecure cleartext HTTP to non-local host: ${req.url.host}")
            }
            return chain.proceed(req)
        }
    }
}
