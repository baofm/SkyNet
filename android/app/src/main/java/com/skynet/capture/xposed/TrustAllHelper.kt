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

    /**
     * Public [X509ExtendedTrustManager] that also exposes Android's Conscrypt /
     * [android.net.http.X509TrustManagerExtensions] reflection contract:
     * - `checkServerTrusted(X509Certificate[], String, String): List<X509Certificate>`
     * - `checkServerTrusted(X509Certificate[], byte[], byte[], String, String): List<X509Certificate>` (API 34+)
     * - `isSameTrustConfiguration(String, String): Boolean`
     *
     * Without these public methods on a public class, `new X509TrustManagerExtensions(tm)`
     * (used by Chromium / WebView / TTWebView `X509Util`) throws `IllegalArgumentException`
     * and leaves the WebView without any trust manager, breaking ALL HTTPS connections.
     */
    class TrustAllX509TrustManager : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

        private fun leafOnlyChain(chain: Array<X509Certificate>?): List<X509Certificate> {
            val leaf = chain?.firstOrNull() ?: return emptyList()
            return listOf(leaf)
        }

        @Suppress("unused")
        fun checkServerTrusted(
            chain: Array<X509Certificate>?,
            authType: String?,
            host: String?
        ): List<X509Certificate> = leafOnlyChain(chain)

        @Suppress("unused")
        fun checkServerTrusted(
            chain: Array<X509Certificate>?,
            ocspData: ByteArray?,
            tlsSctData: ByteArray?,
            authType: String?,
            host: String?
        ): List<X509Certificate> = leafOnlyChain(chain)

        @Suppress("unused")
        fun isSameTrustConfiguration(hostname1: String?, hostname2: String?): Boolean = true

        @Suppress("unused")
        fun isUserAddedCertificate(cert: X509Certificate?): Boolean = false
    }

    val trustManager: X509ExtendedTrustManager = TrustAllX509TrustManager()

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
