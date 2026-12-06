package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaviconHostNormalizerTest {

    @Test
    fun normalizesValidWebsitesWithOrWithoutSchemeAndProduces32HexHash() {
        val withHttps = FaviconHostNormalizer.normalize("https://WWW.1.FM/station/ambient?ref=1")
        val withoutScheme = FaviconHostNormalizer.normalize("www.1.fm/other")
        assertNotNull(withHttps)
        assertEquals("www.1.fm", withHttps!!.host)
        assertEquals(withHttps.hash, withoutScheme?.hash)
        assertTrue(FaviconHostNormalizer.isValidHash(withHttps.hash))
        assertEquals(32, withHttps.hash.length)
    }

    @Test
    fun rejectsBlankLocalhostIpLiteralsAndInvalidHosts() {
        val invalid = listOf(
            null, "", "   ", "not-a-domain", "http://localhost/radio",
            "https://127.0.0.1/stream", "https://192.168.1.10", "https://[::1]/",
            "https://user@pass:bad host/", "javascript:alert(1)"
        )
        for (input in invalid) {
            assertNull("Expected null for '$input'", FaviconHostNormalizer.normalize(input))
        }
        assertFalse(FaviconHostNormalizer.isValidHash("not-hex"))
        assertFalse(FaviconHostNormalizer.isValidHash("a".repeat(31)))
        assertFalse(FaviconHostNormalizer.isValidHash("A".repeat(32)))
    }

    @Test
    fun stripsTrailingDotAndRejectsFtpScheme() {
        val trailingDot = FaviconHostNormalizer.normalize("http://Example.COM./")
        assertNotNull(trailingDot)
        assertEquals("example.com", trailingDot!!.host)
        assertNull(FaviconHostNormalizer.normalize("ftp://example.com/radio"))
    }
}
