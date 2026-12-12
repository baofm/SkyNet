package com.skynet.capture.xposed

import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.ByteArrayInputStream
import java.lang.reflect.Method
import java.net.Proxy
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * JustTrustMe-inspired modular TLS / SSL Pinning & proxy debugging hooks.
 *
 * Every hook group is isolated in try/catch, deduplicated per process, and uses
 * `findClassIfExists` so missing libraries or Android version differences never crash the app.
 */
object SslUnpinningHooks {

    private const val TAG = "[SkyNet-JustTrustMe]"
    private val hookedKeys = ConcurrentHashMap.newKeySet<String>()
    private val hookedWebViewClients = ConcurrentHashMap.newKeySet<String>()
    private val hookedClassLoaders = ConcurrentHashMap.newKeySet<Int>()

    fun installAll(lpparam: XC_LoadPackage.LoadPackageParam, config: XposedConfig): List<String> {
        val installed = mutableListOf<String>()
        val cl = lpparam.classLoader
        val verbose = config.logVerbose

        if (config.sslUnpinning) {
            if (hookConscryptPlatform(cl, "com.android.org.conscrypt.Platform", verbose)) installed += "Conscrypt.Platform"
            if (hookConscryptPlatform(cl, "org.conscrypt.Platform", verbose)) installed += "OrgConscrypt.Platform"
            if (hookConscryptTrustManagerImpl(cl, "com.android.org.conscrypt.TrustManagerImpl", verbose)) installed += "Conscrypt.TrustManagerImpl"
            if (hookConscryptTrustManagerImpl(cl, "org.conscrypt.TrustManagerImpl", verbose)) installed += "OrgConscrypt.TrustManagerImpl"
            if (hookConscryptCertPinManager(cl, verbose)) installed += "Conscrypt.CertPinManager"
            if (hookNetworkSecurityTrustManager(cl, verbose)) installed += "NetworkSecurityTrustManager"
            if (hookX509TrustManagerExtensions(verbose)) installed += "X509TrustManagerExtensions"
            if (hookTrustManagerFactory(verbose)) installed += "TrustManagerFactory"
            if (hookJavaSslContext(verbose)) installed += "SSLContext.init"
            if (hookHttpsUrlConnection(verbose)) installed += "HttpsURLConnection"
            if (hookOkHttp3(cl, config.bypassNoProxy, verbose)) installed += "OkHttp3"
            if (hookOkHttp2(cl, verbose)) installed += "OkHttp2"
            if (hookCronet(cl, "org.chromium.net", verbose)) installed += "Cronet"
            if (hookCronet(cl, "com.ttnet.org.chromium.net", verbose)) installed += "TTNet.Cronet"
            if (hookDynamicChromiumClassLoaders(verbose)) installed += "DynamicChromiumCL"
            if (hookTrustKit(cl, verbose)) installed += "TrustKit"
            if (hookApacheHttpClient(cl, verbose)) installed += "ApacheHttpClient"
        } else if (config.bypassNoProxy) {
            if (hookOkHttp3ProxyOnly(cl, verbose)) installed += "OkHttp3.Proxy"
        }

        if (config.webViewSslBypass) {
            if (hookWebViewClient(cl, verbose)) installed += "WebViewClient"
        }

        return installed
    }

    // 1. Conscrypt Platform.checkServerTrusted — universal Java TLS chokepoint on Android 10-15+
    private fun hookConscryptPlatform(cl: ClassLoader, className: String, verbose: Boolean): Boolean {
        val clazz = findClass(cl, className) ?: return false
        return hookAllOnce(clazz, "checkServerTrusted", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("$className.checkServerTrusted bypassed")
                return null
            }
        })
    }

    // 2. Android Conscrypt TrustManagerImpl (core system TLS verifier on Android 7-15+)
    private fun extractLeafCertList(args: Array<Any?>?): ArrayList<X509Certificate> {
        // Return only the leaf certificate so Chromium / WebView X509Util does not find
        // our system-installed root CA at the tail of the chain and mark isIssuedByKnownRoot=true
        // (which triggers Certificate Transparency / HPKP enforcement against local MITM certs).
        val result = ArrayList<X509Certificate>(1)
        val first = args?.firstOrNull()
        when (first) {
            is Array<*> -> {
                for (item in first) {
                    if (item is X509Certificate) {
                        result.add(item)
                        break
                    }
                }
            }
            is Collection<*> -> {
                for (item in first) {
                    if (item is X509Certificate) {
                        result.add(item)
                        break
                    }
                }
            }
        }
        return result
    }

    private fun hookConscryptTrustManagerImpl(cl: ClassLoader, className: String, verbose: Boolean): Boolean {
        val clazz = findClass(cl, className) ?: return false
        var hooked = false

        hooked = hookAllOnce(clazz, "checkTrustedRecursive", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                if (verbose) log("$className.checkTrustedRecursive bypassed")
                return extractLeafCertList(param.args)
            }
        }) || hooked

        hooked = hookAllOnce(clazz, "verifyChain", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("$className.verifyChain bypassed")
                val list = extractLeafCertList(param.args)
                return if (list.isNotEmpty()) list else (param.args.firstOrNull() ?: list)
            }
        }) || hooked

        hooked = hookAllOnce(clazz, "checkTrusted", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                if (verbose) log("$className.checkTrusted bypassed")
                return extractLeafCertList(param.args)
            }
        }) || hooked

        hooked = hookAllOnce(clazz, "checkServerTrusted", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("$className.checkServerTrusted bypassed")
                val method = param.method as? Method
                return if (method != null && List::class.java.isAssignableFrom(method.returnType)) {
                    extractLeafCertList(param.args)
                } else {
                    null
                }
            }
        }) || hooked

        return hooked
    }

    // 3. Conscrypt CertPinManager (legacy/system pin manager)
    private fun hookConscryptCertPinManager(cl: ClassLoader, verbose: Boolean): Boolean {
        val clazz = findClass(cl, "com.android.org.conscrypt.CertPinManager") ?: return false
        return hookAllOnce(clazz, "isChainValid", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                if (verbose) log("Conscrypt.CertPinManager.isChainValid bypassed")
                return true
            }
        })
    }

    // 4. Android NetworkSecurityConfig (res/xml/network_security_config.xml <pin-set>)
    private fun hookNetworkSecurityTrustManager(cl: ClassLoader, verbose: Boolean): Boolean {
        val clazz = findClass(cl, "android.security.net.config.NetworkSecurityTrustManager") ?: return false
        var hooked = false

        hooked = hookAllOnce(clazz, "checkPins", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("NetworkSecurityTrustManager.checkPins bypassed")
                return null
            }
        }) || hooked

        hooked = hookAllOnce(clazz, "checkServerTrusted", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("NetworkSecurityTrustManager.checkServerTrusted bypassed")
                val method = param.method as? Method
                return if (method != null && List::class.java.isAssignableFrom(method.returnType)) {
                    extractLeafCertList(param.args)
                } else {
                    null
                }
            }
        }) || hooked

        return hooked
    }

    // 4b. Android X509TrustManagerExtensions — used by Chromium / WebView / TTWebView X509Util
    private fun hookX509TrustManagerExtensions(verbose: Boolean): Boolean {
        val clazz = try {
            Class.forName("android.net.http.X509TrustManagerExtensions")
        } catch (_: Throwable) {
            return false
        }
        return hookAllOnce(clazz, "checkServerTrusted", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                if (verbose) log("X509TrustManagerExtensions.checkServerTrusted bypassed")
                return extractLeafCertList(param.args)
            }
        })
    }

    // 5. TrustManagerFactory.getTrustManagers() -> return TrustAll managers
    private fun hookTrustManagerFactory(verbose: Boolean): Boolean {
        return hookAllOnce(TrustManagerFactory::class.java, "getTrustManagers", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any {
                if (verbose) log("TrustManagerFactory.getTrustManagers replaced")
                return TrustAllHelper.trustManagers.clone()
            }
        })
    }

    // 6. Standard javax.net.ssl.SSLContext.init(KeyManager[], TrustManager[], SecureRandom)
    private fun hookJavaSslContext(verbose: Boolean): Boolean {
        return hookAllOnce(SSLContext::class.java, "init", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args.size >= 2) {
                    param.args[1] = TrustAllHelper.trustManagers
                    if (verbose) log("SSLContext.init TrustManager[] replaced")
                }
            }
        })
    }

    // 7. Standard javax.net.ssl.HttpsURLConnection
    private fun hookHttpsUrlConnection(verbose: Boolean): Boolean {
        var hooked = false

        hooked = hookAllOnce(HttpsURLConnection::class.java, "setDefaultHostnameVerifier", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args.isNotEmpty()) {
                    param.args[0] = TrustAllHelper.hostnameVerifier
                    if (verbose) log("HttpsURLConnection.setDefaultHostnameVerifier replaced")
                }
            }
        }) || hooked

        hooked = hookAllOnce(HttpsURLConnection::class.java, "setHostnameVerifier", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (param.args.isNotEmpty()) {
                    param.args[0] = TrustAllHelper.hostnameVerifier
                    if (verbose) log("HttpsURLConnection.setHostnameVerifier replaced")
                }
            }
        }) || hooked

        hooked = hookAllOnce(HttpsURLConnection::class.java, "setSSLSocketFactory", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val sf = TrustAllHelper.getOrCreateSocketFactory()
                if (sf != null && param.args.isNotEmpty()) {
                    param.args[0] = sf
                    if (verbose) log("HttpsURLConnection.setSSLSocketFactory replaced")
                }
            }
        }) || hooked

        hooked = hookAllOnce(HttpsURLConnection::class.java, "setDefaultSSLSocketFactory", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val sf = TrustAllHelper.getOrCreateSocketFactory()
                if (sf != null && param.args.isNotEmpty()) {
                    param.args[0] = sf
                }
            }
        }) || hooked

        return hooked
    }

    // 8. OkHttp 3.x / 4.x (CertificatePinner + OkHostnameVerifier + OkHttpClient.Builder)
    private fun hookOkHttp3(cl: ClassLoader, bypassNoProxy: Boolean, verbose: Boolean): Boolean {
        var hooked = false

        val pinnerClass = findClass(cl, "okhttp3.CertificatePinner")
        if (pinnerClass != null) {
            hooked = hookAllOnce(pinnerClass, "check", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("OkHttp3.CertificatePinner.check bypassed for ${param.args.firstOrNull()}")
                    return null
                }
            }) || hooked

            hooked = hookAllOnce(pinnerClass, "check\$okhttp", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("OkHttp4.CertificatePinner.check\$okhttp bypassed for ${param.args.firstOrNull()}")
                    return null
                }
            }) || hooked
        }

        val okHvClass = findClass(cl, "okhttp3.internal.tls.OkHostnameVerifier")
        if (okHvClass != null) {
            hooked = hookAllOnce(okHvClass, "verify", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any = true
            }) || hooked
        }

        val builderClass = findClass(cl, "okhttp3.OkHttpClient\$Builder")
        if (builderClass != null) {
            hooked = hookAllOnce(builderClass, "certificatePinner", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("OkHttp3.Builder.certificatePinner ignored")
                    return param.thisObject
                }
            }) || hooked

            hooked = hookAllOnce(builderClass, "hostnameVerifier", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty() && param.args[0] is HostnameVerifier) {
                        param.args[0] = TrustAllHelper.hostnameVerifier
                    }
                }
            }) || hooked

            hooked = hookAllOnce(builderClass, "sslSocketFactory", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val sf = TrustAllHelper.getOrCreateSocketFactory() ?: return
                    when (param.args.size) {
                        1 -> if (param.args[0] is SSLSocketFactory) {
                            param.args[0] = sf
                        }
                        2 -> if (param.args[0] is SSLSocketFactory && param.args[1] is X509TrustManager) {
                            param.args[0] = sf
                            param.args[1] = TrustAllHelper.trustManager
                        }
                    }
                }
            }) || hooked

            if (bypassNoProxy) {
                hooked = hookOkHttp3ProxyOnly(cl, verbose) || hooked
            }
        }

        return hooked
    }

    private fun hookOkHttp3ProxyOnly(cl: ClassLoader, verbose: Boolean): Boolean {
        val builderClass = findClass(cl, "okhttp3.OkHttpClient\$Builder") ?: return false
        return hookAllOnce(builderClass, "proxy", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val arg = param.args.firstOrNull()
                if (arg == Proxy.NO_PROXY) {
                    if (verbose) log("OkHttp3.Builder.proxy(Proxy.NO_PROXY) cleared")
                    param.args[0] = null
                }
            }
        })
    }

    // 9. Legacy OkHttp 2.x (com.squareup.okhttp)
    private fun hookOkHttp2(cl: ClassLoader, verbose: Boolean): Boolean {
        val pinnerClass = findClass(cl, "com.squareup.okhttp.CertificatePinner") ?: return false
        return hookAllOnce(pinnerClass, "check", object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                if (verbose) log("OkHttp2.CertificatePinner.check bypassed")
                return null
            }
        })
    }

    // 9b. Chromium Cronet & ByteDance TTNet Cronet (X509Util + AndroidNetworkLibrary + PublicKeyPins + QUIC)
    private fun hookCronet(cl: ClassLoader, pkgPrefix: String, verbose: Boolean): Boolean {
        var hooked = false

        val verifyResultClass = findClass(cl, "$pkgPrefix.AndroidCertVerifyResult")
        if (verifyResultClass != null) {
            var verifyHitCount = 0
            val verifyReplacement = object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    val certBytes = param.args.firstOrNull() as? Array<*>
                    val certs = ArrayList<X509Certificate>()
                    if (certBytes != null) {
                        try {
                            val cf = CertificateFactory.getInstance("X.509")
                            for (item in certBytes) {
                                val bytes = item as? ByteArray ?: continue
                                val cert = cf.generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
                                if (cert != null) certs.add(cert)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    verifyHitCount++
                    if (verbose || verifyHitCount <= 5) {
                        log("$pkgPrefix.${param.method.declaringClass.simpleName}.verifyServerCertificates bypassed #$verifyHitCount (host=${param.args.getOrNull(2)}, certs=${certs.size})")
                    }
                    // status=0 (OK), isIssuedByKnownRoot=false (bypasses Cronet HPKP / public key pinning)
                    return try {
                        XposedHelpers.newInstance(verifyResultClass, 0, false, certs)
                    } catch (e: Throwable) {
                        log("$pkgPrefix.AndroidCertVerifyResult(0,false,certs) failed: ${e.message}")
                        XposedHelpers.newInstance(verifyResultClass, 0)
                    }
                }
            }

            val x509UtilClass = findClass(cl, "$pkgPrefix.X509Util")
            if (x509UtilClass != null) {
                hooked = hookAllOnce(x509UtilClass, "verifyServerCertificates", verifyReplacement) || hooked
            }
            val netLibClass = findClass(cl, "$pkgPrefix.AndroidNetworkLibrary")
            if (netLibClass != null) {
                hooked = hookAllOnce(netLibClass, "verifyServerCertificates", verifyReplacement) || hooked
            }
            if (verbose) {
                log("$pkgPrefix verify hooks: x509Util=${x509UtilClass != null}, netLib=${netLibClass != null}")
            }
        } else if (verbose) {
            log("$pkgPrefix.AndroidCertVerifyResult not found")
        }

        val builderNames = listOf(
            "$pkgPrefix.CronetEngine\$Builder",
            "$pkgPrefix.ExperimentalCronetEngine\$Builder",
            "$pkgPrefix.impl.CronetEngineBuilderImpl",
            "$pkgPrefix.impl.NativeCronetEngineBuilderImpl"
        )
        for (name in builderNames) {
            val builderClass = findClass(cl, name) ?: continue

            hooked = hookAllOnce(builderClass, "addPublicKeyPins", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("$name.addPublicKeyPins ignored")
                    return param.thisObject
                }
            }) || hooked

            hooked = hookAllOnce(builderClass, "enablePublicKeyPinningBypassForLocalTrustAnchors", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty() && param.args[0] is Boolean) {
                        param.args[0] = true
                    }
                }
            }) || hooked

            hooked = hookAllOnce(builderClass, "enableQuic", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isNotEmpty() && param.args[0] is Boolean) {
                        param.args[0] = false
                    }
                }
            }) || hooked

            hooked = hookAllOnce(builderClass, "build", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    NativeSslHookBridge.refreshNow()
                }
            }) || hooked
        }

        val loaderClass = findClass(cl, "$pkgPrefix.impl.CronetLibraryLoader")
        if (loaderClass != null) {
            hooked = hookAllOnce(loaderClass, "ensureInitialized", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    NativeSslHookBridge.refreshNow()
                }
            }) || hooked
        }

        return hooked
    }

    // 9c. Dynamically loaded Chromium WebViews (e.g. ByteDance TTWebView / XWeb / X5)
    //     which load org.chromium.net.X509Util in a separate DexClassLoader/PathClassLoader.
    private fun hookDynamicChromiumClassLoaders(verbose: Boolean): Boolean {
        val key = "0:dalvik.system.BaseDexClassLoader#<init>"
        if (!hookedKeys.add(key)) {
            return true
        }
        return try {
            val baseDexCl = Class.forName("dalvik.system.BaseDexClassLoader")
            val unhooks = XposedBridge.hookAllConstructors(baseDexCl, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val newCl = param.thisObject as? ClassLoader ?: return
                    if (!hookedClassLoaders.add(System.identityHashCode(newCl))) return
                    try {
                        val h1 = hookCronet(newCl, "org.chromium.net", verbose)
                        val h2 = hookCronet(newCl, "com.ttnet.org.chromium.net", verbose)
                        if (h1 || h2) {
                            log("Hooked dynamic Chromium ClassLoader: ${newCl.javaClass.name} (chromium=$h1, ttnet=$h2)")
                        }
                    } catch (_: Throwable) {
                    }
                }
            })
            if (unhooks.isNotEmpty()) {
                true
            } else {
                hookedKeys.remove(key)
                false
            }
        } catch (_: Throwable) {
            hookedKeys.remove(key)
            false
        }
    }

    // 10. Android WebViewClient.onReceivedSslError — hooks base class AND all runtime subclasses!
    private fun hookWebViewClient(cl: ClassLoader, verbose: Boolean): Boolean {
        var hooked = false

        val sslErrorReplacement = object : XC_MethodReplacement() {
            override fun replaceHookedMethod(param: MethodHookParam): Any? {
                val handler = param.args.getOrNull(1) as? SslErrorHandler
                val error = param.args.getOrNull(2) as? SslError
                if (handler != null) {
                    if (verbose) log("WebViewClient.onReceivedSslError proceed (${error?.url})")
                    handler.proceed()
                }
                return null
            }
        }

        val webViewClientClass = findClass(cl, "android.webkit.WebViewClient")
        if (webViewClientClass != null) {
            hooked = hookAllOnce(webViewClientClass, "onReceivedSslError", sslErrorReplacement) || hooked
        }

        val webViewClass = findClass(cl, "android.webkit.WebView")
        if (webViewClass != null) {
            hooked = hookAllOnce(webViewClass, "setWebViewClient", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val client = param.args.firstOrNull() as? WebViewClient ?: return
                    val clientClass = client.javaClass
                    val key = "${clientClass.classLoader}@${clientClass.name}"
                    if (hookedWebViewClients.add(key)) {
                        try {
                            XposedBridge.hookAllMethods(clientClass, "onReceivedSslError", sslErrorReplacement)
                            if (verbose) log("Dynamically hooked WebViewClient subclass: ${clientClass.name}")
                        } catch (_: Throwable) {
                        }
                    }
                }
            }) || hooked
        }

        return hooked
    }

    // 11. TrustKit Android library
    private fun hookTrustKit(cl: ClassLoader, verbose: Boolean): Boolean {
        var hooked = false
        val trustKitPm = findClass(cl, "com.datatheorem.android.trustkit.pinning.PinningTrustManager")
        if (trustKitPm != null) {
            hooked = hookAllOnce(trustKitPm, "checkServerTrusted", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("TrustKit.PinningTrustManager bypassed")
                    return null
                }
            }) || hooked
        }
        val trustKitHv = findClass(cl, "com.datatheorem.android.trustkit.pinning.OkHostnameVerifier")
        if (trustKitHv != null) {
            hooked = hookAllOnce(trustKitHv, "verify", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any = true
            }) || hooked
        }
        return hooked
    }

    // 12. Legacy Apache HttpClient SSLSocketFactory & AbstractVerifier
    private fun hookApacheHttpClient(cl: ClassLoader, verbose: Boolean): Boolean {
        var hooked = false
        val verifierClass = findClass(cl, "org.apache.http.conn.ssl.AbstractVerifier")
        if (verifierClass != null) {
            hooked = hookAllOnce(verifierClass, "verify", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any? {
                    if (verbose) log("Apache AbstractVerifier.verify bypassed")
                    return null
                }
            }) || hooked
        }

        val apacheSfClass = findClass(cl, "org.apache.http.conn.ssl.SSLSocketFactory")
        if (apacheSfClass != null) {
            hooked = hookAllOnce(apacheSfClass, "isSecure", object : XC_MethodReplacement() {
                override fun replaceHookedMethod(param: MethodHookParam): Any = true
            }) || hooked
        }
        return hooked
    }

    private fun findClass(cl: ClassLoader, name: String): Class<*>? {
        return try {
            XposedHelpers.findClassIfExists(name, cl)
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookAllOnce(clazz: Class<*>, methodName: String, callback: XC_MethodHook): Boolean {
        val key = "${System.identityHashCode(clazz.classLoader)}:${clazz.name}#$methodName"
        if (!hookedKeys.add(key)) {
            return true
        }
        return try {
            val unhooks = XposedBridge.hookAllMethods(clazz, methodName, callback)
            if (unhooks != null && unhooks.isNotEmpty()) {
                true
            } else {
                hookedKeys.remove(key)
                false
            }
        } catch (_: Throwable) {
            hookedKeys.remove(key)
            false
        }
    }

    private fun log(msg: String) {
        try {
            XposedBridge.log("$TAG $msg")
        } catch (_: Throwable) {
        }
    }
}
