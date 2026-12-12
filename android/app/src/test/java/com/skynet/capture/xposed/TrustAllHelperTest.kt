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

        // When given [leaf, root], must return only [leaf] so Chromium X509Util
        // does not mark isIssuedByKnownRoot=true and enforce CT/HPKP.
        val dummyLeaf = DummyCert()
        val dummyRoot = DummyCert()
        val chain = arrayOf<X509Certificate>(dummyLeaf, dummyRoot)
        val result3 = method3.invoke(tm, chain, "ECDHE_ECDSA", "koc-img.lizhibj.cn") as List<*>
        assertEquals(1, result3.size)
        assertEquals(dummyLeaf, result3[0])

        val result5 = method5.invoke(tm, chain, null, null, "ECDHE_ECDSA", "koc-img.lizhibj.cn") as List<*>
        assertEquals(1, result5.size)
        assertEquals(dummyLeaf, result5[0])
    }

    private class DummyCert : X509Certificate() {
        override fun getEncoded(): ByteArray = ByteArray(0)
        override fun verify(key: java.security.PublicKey?) = Unit
        override fun verify(key: java.security.PublicKey?, sigProvider: String?) = Unit
        override fun toString(): String = "DummyCert"
        override fun getPublicKey(): java.security.PublicKey = throw UnsupportedOperationException()
        override fun hasUnsupportedCriticalExtension(): Boolean = false
        override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun getExtensionValue(oid: String?): ByteArray? = null
        override fun checkValidity() = Unit
        override fun checkValidity(date: java.util.Date?) = Unit
        override fun getVersion(): Int = 3
        override fun getSerialNumber(): java.math.BigInteger = java.math.BigInteger.ONE
        override fun getIssuerDN(): java.security.Principal = throw UnsupportedOperationException()
        override fun getSubjectDN(): java.security.Principal = throw UnsupportedOperationException()
        override fun getNotBefore(): java.util.Date = java.util.Date(0)
        override fun getNotAfter(): java.util.Date = java.util.Date(Long.MAX_VALUE)
        override fun getTBSCertificate(): ByteArray = ByteArray(0)
        override fun getSignature(): ByteArray = ByteArray(0)
        override fun getSigAlgName(): String = "SHA256withECDSA"
        override fun getSigAlgOID(): String = "1.2.840.10045.4.3.2"
        override fun getSigAlgParams(): ByteArray? = null
        override fun getIssuerUniqueID(): BooleanArray? = null
        override fun getSubjectUniqueID(): BooleanArray? = null
        override fun getKeyUsage(): BooleanArray? = null
        override fun getBasicConstraints(): Int = -1
    }
}
