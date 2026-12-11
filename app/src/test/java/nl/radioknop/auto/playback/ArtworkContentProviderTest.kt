package nl.radioknop.auto.playback

import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import nl.radioknop.auto.RadioknopApplication
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Station
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkContentProviderTest {

    @Test
    fun opensValidPngDescriptorForKnownIconKeysAndRejectsUnknown() {
        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val validKeys = listOf("logo", "tab_recent", "tab_genres", "genre_radio")
        for (key in validKeys) {
            val uri = ArtworkContentProvider.uriForIcon(authority, key)
            assertEquals("image/png", provider.getType(uri))
            val pfd = provider.openFile(uri, "r")
            assertNotNull("Expected descriptor for $key", pfd)
            pfd.use { descriptor ->
                val bytes = FileInputStream(descriptor.fileDescriptor).readBytes()
                assertTrue("Expected PNG bytes for $key", bytes.size > 8)
                // PNG magic header: 89 50 4E 47
                assertEquals(0x89.toByte(), bytes[0])
                assertEquals(0x50.toByte(), bytes[1])
                assertEquals(0x4E.toByte(), bytes[2])
                assertEquals(0x47.toByte(), bytes[3])
            }
        }

        for (badKey in listOf("unknown", "../secret", "logo/../../etc/passwd")) {
            val badUri = ArtworkContentProvider.uriForIcon(authority, badKey)
            try {
                provider.openFile(badUri, "r")
                fail("Expected FileNotFoundException for $badKey")
            } catch (_: FileNotFoundException) {
                // expected
            }
        }
    }

    @Test
    fun concurrentOpenFileCallsSucceedWithoutTmpFileRace() {
        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val uri = ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_GENRE_RADIO)
        val errors = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val latch = java.util.concurrent.CountDownLatch(1)
        val threads = (1..8).map {
            Thread {
                latch.await()
                try {
                    provider.openFile(uri, "r").use { pfd ->
                        val bytes = FileInputStream(pfd.fileDescriptor).readBytes()
                        assertTrue(bytes.size > 8)
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }.apply { start() }
        }
        latch.countDown()
        threads.forEach { it.join(5_000) }

        assertTrue("Expected no concurrent errors, got: $errors", errors.isEmpty())
    }

    @Test
    fun logoArtworkUsesOfficialRadioknopPaletteAndInvalidatesLegacyCache() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val legacyDir = java.io.File(context.cacheDir, "artwork").apply { mkdirs() }
        val staleFile = java.io.File(legacyDir, "logo.png")
        staleFile.writeBytes(byteArrayOf(1, 2, 3, 4))

        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val uri = ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO)
        val bytes = provider.openFile(uri, "r").use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }

        // Must render fresh valid PNG instead of serving stale legacy cache bytes
        assertTrue("Expected valid PNG larger than stale stub", bytes.size > 100)
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals(0x50.toByte(), bytes[1])
        assertTrue("Expected versioned cache directory", java.io.File(context.cacheDir, "artwork/${ArtworkContentProvider.CACHE_VERSION}/logo.png").exists())
    }

    @Test
    fun servesCachedFaviconAndTrackArtworkAndFallsBackToLogoWithoutNetworkForUnknownOrEvictedHashes() {
        val context = ApplicationProvider.getApplicationContext<RadioknopApplication>()
        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val validHost = "nporadio1.nl"
        val validFaviconHash = FaviconHostNormalizer.hashForHost(validHost)
        context.container.faviconHostRegistry.registerStations(
            listOf(
                Station(
                    id = "radio1",
                    name = "NPO Radio 1",
                    description = "Nieuws",
                    streamUrl = "https://stream.example.nl/radio1",
                    website = "https://$validHost",
                    genreId = "nieuws"
                )
            )
        )
        val faviconBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        File(context.cacheDir, "artwork/favicons/v1/$validFaviconHash.png").apply {
            parentFile?.mkdirs()
            writeBytes(faviconBytes)
            setLastModified(System.currentTimeMillis())
        }

        val validTrackHash = "0123456789abcdef0123456789abcdef"
        val evictedTrackHash = "fedcba9876543210fedcba9876543210"
        val unregisteredFaviconHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        val trackBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7)
        File(context.cacheDir, "artwork/tracks/v1/$validTrackHash.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(trackBytes)
        }

        val faviconUri = ArtworkContentProvider.uriForFavicon(authority, validFaviconHash)
        val unregisteredFaviconUri = ArtworkContentProvider.uriForFavicon(authority, unregisteredFaviconHash)
        val trackUri = ArtworkContentProvider.uriForTrack(authority, validTrackHash)
        val evictedTrackUri = ArtworkContentProvider.uriForTrack(authority, evictedTrackHash)

        assertEquals(ArtworkContentProvider.MIME_PNG, provider.getType(faviconUri))
        assertEquals(ArtworkContentProvider.MIME_PNG, provider.getType(unregisteredFaviconUri))
        assertEquals(ArtworkContentProvider.MIME_JPEG, provider.getType(trackUri))
        assertEquals(ArtworkContentProvider.MIME_PNG, provider.getType(evictedTrackUri))

        val logoBytes = provider.openFile(
            ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO),
            "r"
        ).use { pfd -> FileInputStream(pfd.fileDescriptor).readBytes() }

        val servedFaviconBytes = provider.openFile(faviconUri, "r").use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }
        assertArrayEquals(faviconBytes, servedFaviconBytes)

        val servedTrackBytes = provider.openFile(trackUri, "r").use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }
        assertArrayEquals(trackBytes, servedTrackBytes)

        val evictedFallbackBytes = provider.openFile(evictedTrackUri, "r").use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }
        assertArrayEquals(logoBytes, evictedFallbackBytes)

        val unregisteredFallbackBytes = provider.openFile(unregisteredFaviconUri, "r").use { pfd ->
            FileInputStream(pfd.fileDescriptor).readBytes()
        }
        assertArrayEquals(logoBytes, unregisteredFallbackBytes)

        val invalidUris = listOf(
            ArtworkContentProvider.uriForFavicon(authority, "not-a-hash"),
            Uri.parse("content://$authority/track/../logo"),
            Uri.parse("content://$authority/favicon/a/b")
        )
        for (badUri in invalidUris) {
            assertNull("Expected null getType for $badUri", provider.getType(badUri))
            try {
                provider.openFile(badUri, "r")
                fail("Expected FileNotFoundException for $badUri")
            } catch (_: FileNotFoundException) {
                // expected
            }
        }

        for (badMode in listOf("w", "rw", "wa")) {
            try {
                provider.openFile(faviconUri, badMode)
                fail("Expected FileNotFoundException for mode=$badMode")
            } catch (_: FileNotFoundException) {
                // expected
            }
        }
    }

    @Test
    fun fallsBackToLogoForFaviconAndTrackWhenArtworkFetchIsDisabled() {
        val context = ApplicationProvider.getApplicationContext<RadioknopApplication>()
        val authority = "nl.radioknop.auto.artwork"
        val info = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(ArtworkContentProvider::class.java)
            .create(info)
            .get()

        val validHost = "privacy-provider.nl"
        val validFaviconHash = FaviconHostNormalizer.hashForHost(validHost)
        context.container.faviconHostRegistry.registerStations(
            listOf(
                Station(
                    id = "priv",
                    name = "Privacy FM",
                    description = "Test",
                    streamUrl = "https://stream.example.nl/priv",
                    website = "https://$validHost",
                    genreId = "pop"
                )
            )
        )
        val faviconBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 4, 5, 6)
        File(context.cacheDir, "artwork/favicons/v1/$validFaviconHash.png").apply {
            parentFile?.mkdirs()
            writeBytes(faviconBytes)
            setLastModified(System.currentTimeMillis())
        }
        val validTrackHash = "11223344556677889900aabbccddeeff"
        val trackBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        File(context.cacheDir, "artwork/tracks/v1/$validTrackHash.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(trackBytes)
        }

        val faviconUri = ArtworkContentProvider.uriForFavicon(authority, validFaviconHash)
        val trackUri = ArtworkContentProvider.uriForTrack(authority, validTrackHash)
        val logoBytes = provider.openFile(
            ArtworkContentProvider.uriForIcon(authority, ArtworkContentProvider.KEY_LOGO),
            "r"
        ).use { pfd -> FileInputStream(pfd.fileDescriptor).readBytes() }

        runBlocking { context.container.appSettingsStore.setFetchArtwork(false) }
        try {
            assertEquals(ArtworkContentProvider.MIME_PNG, provider.getType(faviconUri))
            assertEquals(ArtworkContentProvider.MIME_PNG, provider.getType(trackUri))

            val servedFavicon = provider.openFile(faviconUri, "r").use { pfd ->
                FileInputStream(pfd.fileDescriptor).readBytes()
            }
            val servedTrack = provider.openFile(trackUri, "r").use { pfd ->
                FileInputStream(pfd.fileDescriptor).readBytes()
            }
            assertArrayEquals(logoBytes, servedFavicon)
            assertArrayEquals(logoBytes, servedTrack)
        } finally {
            runBlocking { context.container.appSettingsStore.setFetchArtwork(true) }
        }
    }
}
