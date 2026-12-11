package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.TrackQueryParser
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrackArtworkRepositoryTest {

    @Test
    fun fallsBackFromItunesMissToDeezerDownloadsCoverAndCachesOnDisk() = runTest {
        val dir = Files.createTempDirectory("track_repo_1").toFile()
        try {
            val urls = mutableListOf<String>()
            val coverBytes = encodePng(600, 600, Color.MAGENTA)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    urls.add(url)
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"resultCount":0,"results":[]}""".toByteArray()
                        url.startsWith("https://api.deezer.com/search") ->
                            """{"data":[{"title":"Get Lucky","artist":{"name":"Daft Punk"},"album":{"cover_big":"https://cdn.deezer.test/cover.jpg"}}]}""".toByteArray()
                        url == "https://cdn.deezer.test/cover.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            val hash1 = repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2")
            assertNotNull(hash1)
            val file = repo.getCachedTrackFile(hash1!!)
            assertNotNull(file)
            assertTrue(file!!.exists())
            assertEquals(3, urls.size)

            // Second lookup hits disk cache with zero network calls
            val hash2 = repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2")
            assertEquals(hash1, hash2)
            assertEquals(3, urls.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun remembersNegativeMatchesInMemoryAndSkipsNoiseWithoutNetworkCalls() = runTest {
        val dir = Files.createTempDirectory("track_repo_2").toFile()
        try {
            var networkCalls = 0
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    networkCalls++
                    return """{"results":[],"data":[]}""".toByteArray()
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            assertNull(repo.resolveTrackArtworkHash("NPO Radio 1 - Nieuws", "NPO Radio 1"))
            assertEquals(0, networkCalls)

            assertNull(repo.resolveTrackArtworkHash("Obscure Artist - Missing Track", "Test"))
            assertEquals(2, networkCalls) // iTunes + Deezer

            // Repeated miss hits in-memory negative LRU
            assertNull(repo.resolveTrackArtworkHash("Obscure Artist - Missing Track", "Test"))
            assertEquals(2, networkCalls)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun usesItunesMatchDirectlyWithoutCallingDeezerAndStoresResizedJpeg() = runTest {
        val dir = Files.createTempDirectory("track_repo_3").toFile()
        try {
            val urls = mutableListOf<String>()
            val coverBytes = encodePng(1024, 1024, Color.BLUE)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    urls.add(url)
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"AC/DC","trackName":"Thunderstruck","artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://is1-ssl.mzstatic.com/image/thumb/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            val hash = repo.resolveTrackArtworkHash("AC/DC - Thunderstruck (Live)", "KINK")
            assertNotNull(hash)
            assertEquals(2, urls.size)
            assertEquals(
                "https://itunes.apple.com/search?term=AC%2FDC+Thunderstruck&media=music&entity=song&limit=5",
                urls[0]
            )
            assertEquals("https://is1-ssl.mzstatic.com/image/thumb/512x512bb.jpg", urls[1])

            val cachedFile = repo.getCachedTrackFile(hash!!)
            assertNotNull(cachedFile)
            assertEquals(File(dir, "artwork/tracks/v1/$hash.jpg").absolutePath, cachedFile!!.absolutePath)
            val decoded = BitmapFactory.decodeFile(cachedFile.absolutePath)
            assertNotNull(decoded)
            assertTrue(decoded.width <= 512 && decoded.height <= 512)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun touchesLastModifiedOnDiskHitAndExpiresAfterSevenDays() = runTest {
        val dir = Files.createTempDirectory("track_repo_4").toFile()
        try {
            var now = 1_000_000_000L
            val fetchCount = AtomicInteger(0)
            val coverBytes = encodePng(400, 400, Color.GREEN)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Artist","trackName":"Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher, clockMillis = { now })

            val hash = repo.resolveTrackArtworkHash("Artist - Song", "Station")
            assertNotNull(hash)
            assertEquals(2, fetchCount.get())

            // 6 days later: disk hit updates lastModified without network calls
            now += 6L * 24 * 60 * 60 * 1000
            val hashHit = repo.resolveTrackArtworkHash("Artist - Song", "Station")
            assertEquals(hash, hashHit)
            assertEquals(2, fetchCount.get())
            assertEquals(now, repo.getCachedTrackFile(hash!!)!!.lastModified())

            // 7 days + 1ms after touch: cache expired, re-fetches from network
            now += 7L * 24 * 60 * 60 * 1000 + 1L
            val hashRefreshed = repo.resolveTrackArtworkHash("Artist - Song", "Station")
            assertEquals(hash, hashRefreshed)
            assertEquals(4, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun evictsOldestEntryFrom200EntryNegativeLruCache() = runTest {
        val dir = Files.createTempDirectory("track_repo_5").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    fetchCount.incrementAndGet()
                    return """{"results":[],"data":[]}""".toByteArray()
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            // Insert 200 distinct negative tracks
            for (i in 1..200) {
                assertNull(repo.resolveTrackArtworkHash("Artist $i - Track $i", "Station"))
            }
            val callsAfterFill = fetchCount.get()
            assertEquals(400, callsAfterFill)

            // Access entry 1 so access-order LRU marks it recently used; entry 2 becomes eldest
            assertNull(repo.resolveTrackArtworkHash("Artist 1 - Track 1", "Station"))
            assertEquals(callsAfterFill, fetchCount.get())

            // Insert 201st entry -> evicts entry 2
            assertNull(repo.resolveTrackArtworkHash("Artist 201 - Track 201", "Station"))
            assertEquals(callsAfterFill + 2, fetchCount.get())

            // Entry 1 is still cached in negative LRU -> 0 calls
            assertNull(repo.resolveTrackArtworkHash("Artist 1 - Track 1", "Station"))
            assertEquals(callsAfterFill + 2, fetchCount.get())

            // Entry 2 was evicted -> triggers network calls again
            assertNull(repo.resolveTrackArtworkHash("Artist 2 - Track 2", "Station"))
            assertEquals(callsAfterFill + 4, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deduplicatesConcurrentRequestsAndIsolatesCancellation() = runTest {
        val dir = Files.createTempDirectory("track_repo_6").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val coverBytes = encodePng(300, 300, Color.CYAN)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    delay(100)
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Shared Artist","trackName":"Shared Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(
                dir,
                fetcher,
                ioDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
            )

            val cancelledJob = async { repo.resolveTrackArtworkHash("Shared Artist - Shared Song", "Station") }
            val waiters = (1..10).map {
                async { repo.resolveTrackArtworkHash("Shared Artist - Shared Song", "Station") }
            }
            delay(20)
            cancelledJob.cancel()

            val results = waiters.awaitAll()
            val expectedHash = TrackQueryParser.parse("Shared Artist - Shared Song")!!.cacheHash
            assertTrue(results.all { it == expectedHash })
            assertEquals(2, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun getCachedTrackFileValidatesHashAndNeverTouchesNetwork() = runTest {
        val dir = Files.createTempDirectory("track_repo_7").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return null
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)
            val validHash = TrackQueryParser.parse("Daft Punk - Get Lucky")!!.cacheHash

            assertNull(repo.getCachedTrackFile("not-a-valid-hash"))
            assertNull(repo.getCachedTrackFile("../etc/passwd"))
            assertNull(repo.getCachedTrackFile(validHash))

            // Empty file on disk is rejected
            val tracksDir = File(dir, "artwork/tracks/v1").apply { mkdirs() }
            val file = File(tracksDir, "$validHash.jpg")
            file.writeBytes(byteArrayOf())
            assertNull(repo.getCachedTrackFile(validHash))

            // Non-empty valid file is returned without touching network
            file.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(file.absolutePath, repo.getCachedTrackFile(validHash)?.absolutePath)
            assertEquals(0, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recordsNegativeCacheWhenImageDownloadOrDecodeFails() = runTest {
        val dir = Files.createTempDirectory("track_repo_8").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Bad Cover","trackName":"Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> "not-an-image".toByteArray()
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(dir, fetcher)

            assertNull(repo.resolveTrackArtworkHash("Bad Cover - Song", "Station"))
            assertEquals(2, fetchCount.get())

            // Cached negatively after decode failure
            assertNull(repo.resolveTrackArtworkHash("Bad Cover - Song", "Station"))
            assertEquals(2, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun evictsExpiredFilesOnNewWriteViaDiskLru() = runTest {
        val dir = Files.createTempDirectory("track_repo_9").toFile()
        try {
            var now = 1_000_000_000L
            val coverBytes = encodePng(300, 300, Color.RED)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? =
                    when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Fresh Artist","trackName":"Fresh Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
            }
            val repo = TrackArtworkRepository(dir, fetcher, clockMillis = { now })

            val staleHash = TrackQueryParser.parse("Stale Artist - Stale Song")!!.cacheHash
            val staleFile = File(dir, "artwork/tracks/v1/$staleHash.jpg").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3))
                setLastModified(now - 7L * 24 * 60 * 60 * 1000 - 1L)
            }
            assertTrue(staleFile.exists())

            val freshHash = repo.resolveTrackArtworkHash("Fresh Artist - Fresh Song", "Station")
            assertNotNull(freshHash)
            assertNull(repo.getCachedTrackFile(staleHash))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun disabledFetchNeverCallsNetworkAndHidesCachedTrackFiles() = runTest {
        val dir = Files.createTempDirectory("track_repo_privacy_1").toFile()
        try {
            val fetchEnabled = AtomicBoolean(true)
            val fetchCount = AtomicInteger(0)
            val coverBytes = encodePng(400, 400, Color.MAGENTA)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return when {
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Daft Punk","trackName":"Get Lucky","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(
                cacheDir = dir,
                fetcher = fetcher,
                isFetchEnabled = { fetchEnabled.get() }
            )

            val hash = repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2")
            assertNotNull(hash)
            assertEquals(2, fetchCount.get())

            fetchEnabled.set(false)
            assertNull(repo.getCachedTrackFile(hash!!))
            assertNull(repo.resolveTrackArtworkHash("Daft Punk - Get Lucky", "NPO Radio 2"))
            assertNull(repo.resolveTrackArtworkHash("Queen - Radio Ga Ga", "NPO Radio 2"))
            assertEquals(2, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearCacheDeletesDiskAndNegativeCacheAndDropsInFlightWrites() = runTest {
        val dir = Files.createTempDirectory("track_repo_privacy_2").toFile()
        try {
            val fetchEnabled = AtomicBoolean(true)
            val fetchCount = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val fetchStarted = CompletableDeferred<Unit>()
            var returnCoverForMissed = false
            val coverBytes = encodePng(400, 400, Color.GREEN)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    if (url.contains("InFlight")) {
                        fetchStarted.complete(Unit)
                        gate.await()
                        return """{"results":[{"artistName":"InFlight Artist","trackName":"InFlight Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                    }
                    return when {
                        url.contains("Missed") && returnCoverForMissed ->
                            """{"results":[{"artistName":"Missed Artist","trackName":"Missed Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url.contains("Missed") ->
                            """{"results":[],"data":[]}""".toByteArray()
                        url.startsWith("https://itunes.apple.com/search") ->
                            """{"results":[{"artistName":"Cached Artist","trackName":"Cached Song","artworkUrl100":"https://cdn.test/100x100bb.jpg"}]}""".toByteArray()
                        url == "https://cdn.test/512x512bb.jpg" -> coverBytes
                        else -> null
                    }
                }
            }
            val repo = TrackArtworkRepository(
                cacheDir = dir,
                fetcher = fetcher,
                ioDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                isFetchEnabled = { fetchEnabled.get() }
            )

            // Populate both positive disk cache and negative memory cache
            val cachedHash = repo.resolveTrackArtworkHash("Cached Artist - Cached Song", "Station")!!
            val cachedFile = repo.getCachedTrackFile(cachedHash)!!
            assertTrue(cachedFile.exists())
            assertNull(repo.resolveTrackArtworkHash("Missed Artist - Missed Song", "Station"))

            // Start in-flight lookup, then disable & clearCache before it completes
            val inflightJob = async { repo.resolveTrackArtworkHash("InFlight Artist - InFlight Song", "Station") }
            fetchStarted.await()
            fetchEnabled.set(false)
            repo.clearCache()
            gate.complete(Unit)

            assertNull(inflightJob.await())
            assertFalse("Expected cached track file deleted", cachedFile.exists())

            // Re-enable: cached file must be gone, in-flight must not have written, negative cache must be cleared
            fetchEnabled.set(true)
            assertNull(repo.getCachedTrackFile(cachedHash))
            val inflightHash = TrackQueryParser.parse("InFlight Artist - InFlight Song")!!.cacheHash
            assertNull(repo.getCachedTrackFile(inflightHash))

            returnCoverForMissed = true
            val retriedHash = repo.resolveTrackArtworkHash("Missed Artist - Missed Song", "Station")
            assertNotNull("Expected negative cache cleared so previously missed track retries", retriedHash)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun encodePng(w: Int, h: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }
}
