package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Station
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkInfrastructureTest {

    @Test
    fun rejectsNonHttpsUrlsHttpsToHttpRedirectsAndOversizedBodies() = runTest {
        var observedUserAgent: String? = null
        val redirectingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                observedUserAgent = req.header("User-Agent")
                when (req.url.toString()) {
                    "https://example.com/downgrade" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://insecure.example.com/icon.png")
                        .body(ByteArray(0).toResponseBody())
                        .build()
                    "https://example.com/huge" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(1024).toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(byteArrayOf(1, 2, 3).toResponseBody())
                        .build()
                }
            }
            .build()

        val fetcher = OkHttpArtworkFetcher(redirectingClient, "RADIOKNOP_Test/1.0")
        assertFalse(fetcher.httpClient.followSslRedirects)
        assertTrue(fetcher.httpClient.followRedirects)
        assertNull(fetcher.fetchBytes("http://example.com/icon.png", maxBytes = 1024, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/downgrade", maxBytes = 1024, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/huge", maxBytes = 512, callTimeoutMs = 2_000))
        assertEquals(3, fetcher.fetchBytes("https://example.com/ok", maxBytes = 512, callTimeoutMs = 2_000)?.size)
        assertEquals("RADIOKNOP_Test/1.0", observedUserAgent)
    }

    @Test
    fun rejectsNon2xxResponsesInvalidUrlsAndOversizedContentLengthHeader() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                when (req.url.toString()) {
                    "https://example.com/not-found" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body(ByteArray(0).toResponseBody())
                        .build()
                    "https://example.com/huge-header" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", "999999")
                        .body(byteArrayOf(1, 2, 3).toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(byteArrayOf(1, 2, 3).toResponseBody())
                        .build()
                }
            }
            .build()

        val fetcher = OkHttpArtworkFetcher(client, "RADIOKNOP_Test/1.0")
        assertNull(fetcher.fetchBytes("not a url", maxBytes = 512, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/not-found", maxBytes = 512, callTimeoutMs = 2_000))
        assertNull(fetcher.fetchBytes("https://example.com/huge-header", maxBytes = 512, callTimeoutMs = 2_000))
    }

    @Test
    fun faviconProcessorRejectsTinyIconsAndRendersDarkLogoOnLightNeutral256Card() {
        val tinyPng = encodeSolidPng(16, 16, Color.BLACK)
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard(tinyPng))

        val darkLogoPng = encodeSolidPng(64, 64, Color.BLACK)
        val rendered = ArtworkImageProcessor.decodeAndRenderFaviconCard(darkLogoPng)
        assertNotNull(rendered)

        val decoded = BitmapFactory.decodeByteArray(rendered!!, 0, rendered.size)
        assertEquals(256, decoded.width)
        assertEquals(256, decoded.height)
        // Corner pixel is the neutral card background #F2F5F7, center pixel is the dark logo
        assertEquals(Color.parseColor("#F2F5F7"), decoded.getPixel(2, 2))
        assertEquals(Color.BLACK, decoded.getPixel(128, 128))

        // Wide 128x64 icon stays centered at 184x92 inside the 256x256 card
        val wideRendered = ArtworkImageProcessor.decodeAndRenderFaviconCard(encodeSolidPng(128, 64, Color.BLACK))
        assertNotNull(wideRendered)
        val wideDecoded = BitmapFactory.decodeByteArray(wideRendered!!, 0, wideRendered.size)
        assertEquals(Color.parseColor("#F2F5F7"), wideDecoded.getPixel(128, 50))
        assertEquals(Color.BLACK, wideDecoded.getPixel(128, 128))
    }

    @Test
    fun faviconProcessorRejectsCorruptAndDecompressionBombBytes() {
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard(byteArrayOf()))
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard("not-an-image".toByteArray()))
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard(syntheticPngHeader(5000, 5000)))
        assertNull(ArtworkImageProcessor.decodeAndRenderFaviconCard(encodeSolidPng(4097, 32, Color.RED)))
    }

    @Test
    fun trackProcessorRejectsDecompressionBombBoundsAndDownscalesLargeCoversTo512() {
        val largePng = encodeSolidPng(1024, 1024, Color.BLUE)
        val resized = ArtworkImageProcessor.decodeAndResizeTrackArtwork(largePng)
        assertNotNull(resized)
        val decoded = BitmapFactory.decodeByteArray(resized!!, 0, resized.size)
        assertTrue(decoded.width <= 512 && decoded.height <= 512)
        assertTrue(decoded.width >= 256)

        // Synthetic 5000x5000 PNG IHDR header and real >4096px wide PNG both fail bounds check
        assertNull(ArtworkImageProcessor.decodeAndResizeTrackArtwork(syntheticPngHeader(5000, 5000)))
        assertNull(ArtworkImageProcessor.decodeAndResizeTrackArtwork(encodeSolidPng(4097, 32, Color.RED)))
    }

    @Test
    fun trackProcessorPreservesAspectRatioForNonSquareImages() {
        val widePng = encodeSolidPng(1000, 500, Color.RED)
        val resized = ArtworkImageProcessor.decodeAndResizeTrackArtwork(widePng)
        assertNotNull(resized)
        val decoded = BitmapFactory.decodeByteArray(resized!!, 0, resized.size)
        assertEquals(512, decoded.width)
        assertEquals(256, decoded.height)
    }

    @Test
    fun writeAtomicallyWritesAndOverwritesWithoutLeavingTempFiles() {
        val dir = Files.createTempDirectory("artwork_atomic").toFile()
        try {
            val target = File(dir, "cover.jpg")
            ArtworkImageProcessor.writeAtomically(target, byteArrayOf(1, 2, 3))
            assertTrue(target.exists())
            assertArrayEquals(byteArrayOf(1, 2, 3), target.readBytes())

            ArtworkImageProcessor.writeAtomically(target, byteArrayOf(4, 5, 6, 7))
            assertArrayEquals(byteArrayOf(4, 5, 6, 7), target.readBytes())

            val files = dir.listFiles()?.map { it.name }.orEmpty()
            assertEquals(listOf("cover.jpg"), files)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diskLruEvictsExpiredAndOldestFilesAboveCap() {
        val dir = Files.createTempDirectory("artwork_lru").toFile()
        try {
            val expired = File(dir, "a.png").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
            val oldest = File(dir, "b.png").apply { writeBytes(ByteArray(600)); setLastModified(9_000L) }
            val newest = File(dir, "c.png").apply { writeBytes(ByteArray(600)); setLastModified(10_000L) }
            val temp = File(dir, "d.png.1.tmp").apply { writeBytes(ByteArray(2000)); setLastModified(1_000L) }

            ArtworkImageProcessor.enforceDiskLru(dir, maxBytes = 700L, maxAgeMs = 5_000L, nowMs = 11_000L)

            assertFalse(expired.exists())
            assertFalse(oldest.exists())
            assertTrue(newest.exists())
            assertTrue(temp.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hostRegistryOnlyExposesRegisteredCatalogHosts() {
        val registry = FaviconHostRegistry()
        val station = Station("id1", "1.FM", "", "https://s.1.fm/a", "https://www.1.fm/chill", "ambient")
        val invalidStation = Station("id2", "Bad", "", "https://s.bad/a", "http://localhost/bad", "ambient")
        registry.registerStations(listOf(station, invalidStation))

        val expectedHash = FaviconHostNormalizer.hashForHost("www.1.fm")
        assertEquals("www.1.fm", registry.hostForHash(expectedHash))
        assertEquals(expectedHash, registry.normalizedHostFor("www.1.fm")?.hash)
        assertNull(registry.hostForHash(FaviconHostNormalizer.hashForHost("evil.example.com")))
        assertNull(registry.hostForHash("not-a-valid-hash"))
    }

    private fun encodeSolidPng(width: Int, height: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    private fun syntheticPngHeader(width: Int, height: Int): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        (width shr 24).toByte(), (width shr 16).toByte(), (width shr 8).toByte(), width.toByte(),
        (height shr 24).toByte(), (height shr 16).toByte(), (height shr 8).toByte(), height.toByte(),
        8, 6, 0, 0, 0, 0, 0, 0, 0
    )
}
