package com.skynet.capture.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.security.cert.X509Certificate

class TrustAllHelperTest {

    @Test
    fun trustManagerSatisfiesX509TrustManagerExtensionsContract() {
        val tm = TrustAllHelper.trustManager
        val cls = tm.javaClass

        // X509TrustManagerExtensions is in android.net.http and invokes via reflection
        assertTrue("TrustManager class must be public", Modifier.isPublic(cls.modifiers))

        val method3 = cls.getMethod(
            "checkServerTrusted",
            Array<X509Certificate>::class.java,
            String::class.java,
            String::class.java
        )
        assertTrue(Modifier.isPublic(method3.modifiers))
        assertTrue(List::class.java.isAssignableFrom(method3.returnType))

        val emptyResult = method3.invoke(tm, emptyArray<X509Certificate>(), "RSA", "example.com")
        assertEquals(emptyList<X509Certificate>(), emptyResult)

        // Android 14+ (API 34+) overload with OCSP & SCT
        val method5 = cls.getMethod(
            "checkServerTrusted",
            Array<X509Certificate>::class.java,
            ByteArray::class.java,
            ByteArray::class.java,
            String::class.java,
            String::class.java
        )
        assertTrue(Modifier.isPublic(method5.modifiers))
        assertTrue(List::class.java.isAssignableFrom(method5.returnType))

        val emptyResult5 = method5.invoke(tm, emptyArray<X509Certificate>(), null, null, "RSA", "example.com")
        assertEquals(emptyList<X509Certificate>(), emptyResult5)

        val sameCfg = cls.getMethod("isSameTrustConfiguration", String::class.java, String::class.java)
        assertEquals(true, sameCfg.invoke(tm, "a.example.com", "b.example.com"))
    }
}
