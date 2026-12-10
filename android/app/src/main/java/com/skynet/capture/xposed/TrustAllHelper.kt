package com.skynet.capture.xposed

import android.annotation.SuppressLint
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Reusable TrustAll TLS primitives for local HTTPS packet capture debugging.
 */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager", "BadHostnameVerifier")
object TrustAllHelper {

    val trustManager: X509ExtendedTrustManager = object : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    val trustManagers: Array<TrustManager> = arrayOf(trustManager)

    val hostnameVerifier: HostnameVerifier = HostnameVerifier { _, _ -> true }

    @Volatile
    private var cachedSocketFactory: SSLSocketFactory? = null

    fun getOrCreateSocketFactory(): SSLSocketFactory? {
        cachedSocketFactory?.let { return it }
        return try {
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustManagers, SecureRandom())
            ctx.socketFactory.also { cachedSocketFactory = it }
        } catch (_: Throwable) {
            null
        }
    }
}
