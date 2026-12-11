package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.Station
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
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StationFaviconRepositoryTest {

    @Test
    fun fallsBackFromGoogle16x16GlobeToDuckDuckGoAndCachesFor180Days() = runTest {
        val dir = Files.createTempDirectory("fav_repo_1").toFile()
        try {
            var now = 1_000_000L
            val calls = mutableListOf<String>()
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    calls.add(url)
                    return when {
                        url.contains("google.com") -> encodePng(16, 16, Color.GRAY)
                        url.contains("duckduckgo.com") -> encodePng(64, 64, Color.RED)
                        else -> null
                    }
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://www.1.fm", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, clockMillis = { now })
            val hash = FaviconHostNormalizer.hashForHost("www.1.fm")

            val file1 = repo.resolveFaviconFile(hash)
            assertNotNull(file1)
            assertTrue(file1!!.exists())
            assertEquals(2, calls.size)

            // 179 days later: served directly from cache with zero new network calls
            now += 179L * 24 * 60 * 60 * 1000
            val file2 = repo.resolveFaviconFile(hash)
            assertEquals(file1.absolutePath, file2?.absolutePath)
            assertEquals(2, calls.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun negativeCacheSuppressesRetriesFor24HoursAndExpiredCacheSurvivesOffline() = runTest {
        val dir = Files.createTempDirectory("fav_repo_2").toFile()
        try {
            var now = 10_000_000L
            var online = true
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    if (!online) return null
                    return if (url.contains("good.nl")) encodePng(64, 64, Color.BLUE) else encodePng(16, 16, Color.GRAY)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(
                    listOf(
                        Station("1", "Bad", "", "https://s/1", "https://bad.nl", "g"),
                        Station("2", "Good", "", "https://s/2", "https://good.nl", "g")
                    )
                )
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, clockMillis = { now })
            val badHash = FaviconHostNormalizer.hashForHost("bad.nl")
            val goodHash = FaviconHostNormalizer.hashForHost("good.nl")

            assertNull(repo.resolveFaviconFile(badHash))
            val afterFirstFail = fetchCount.get()
            assertEquals(2, afterFirstFail)

            // 12h later: negative cache prevents retry
            now += 12L * 60 * 60 * 1000
            assertNull(repo.resolveFaviconFile(badHash))
            assertEquals(afterFirstFail, fetchCount.get())

            // Cache good.nl, then advance 181 days offline -> still returns existing cached file
            assertNotNull(repo.resolveFaviconFile(goodHash))
            online = false
            now += 181L * 24 * 60 * 60 * 1000
            val staleOffline = repo.resolveFaviconFile(goodHash)
            assertNotNull("Expected stale cached file to remain usable offline", staleOffline)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deduplicatesConcurrentRequestsForSameSharedHost() = runTest {
        val dir = Files.createTempDirectory("fav_repo_3").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    fetchCount.incrementAndGet()
                    delay(100)
                    return encodePng(64, 64, Color.GREEN)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "1.FM", "", "https://s/1", "https://www.1.fm", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, ioDispatcher = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher)
            val hash = FaviconHostNormalizer.hashForHost("www.1.fm")

            val results = (1..20).map { async { repo.resolveFaviconFile(hash) } }.awaitAll()
            assertTrue(results.all { it != null && it.exists() })
            assertEquals("Expected single HTTP fetch across 20 concurrent requests", 1, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rejectsInvalidAndUnregisteredHashesWithoutNetworkCalls() = runTest {
        val dir = Files.createTempDirectory("fav_repo_4").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return encodePng(64, 64, Color.CYAN)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://known.nl", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher)
            val unknownHash = FaviconHostNormalizer.hashForHost("unknown.nl")

            assertNull(repo.resolveFaviconFile("not-a-valid-hash"))
            assertNull(repo.resolveFaviconFile("../etc/passwd"))
            assertNull(repo.resolveFaviconFile(unknownHash))
            assertNull(repo.cachedFileIfFreshOrUsable(unknownHash))
            assertNull(repo.getMemoryBitmap(unknownHash))
            assertNull(repo.loadFaviconBitmap("https://unknown.nl"))
            assertNull(repo.resolveFaviconFileBlocking(unknownHash))
            assertEquals(0, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun loadsAndCachesMemoryBitmapAndRetriesAfterNegativeTtlExpires() = runTest {
        val dir = Files.createTempDirectory("fav_repo_5").toFile()
        try {
            var now = 50_000_000L
            var succeed = false
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return if (succeed && url.contains("google.com")) encodePng(64, 64, Color.MAGENTA) else null
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://radio.nl", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher, clockMillis = { now })
            val hash = FaviconHostNormalizer.hashForHost("radio.nl")

            assertNull(repo.loadFaviconBitmap("https://radio.nl"))
            assertNull(repo.getMemoryBitmap(hash))
            assertNull(repo.cachedFileIfFreshOrUsable(hash))

            // After 24h + 1ms negative cache expires and succeeds on Google without calling DuckDuckGo
            now += 24L * 60 * 60 * 1000 + 1L
            succeed = true
            val beforeRetryCalls = fetchCount.get()
            val bitmap = repo.loadFaviconBitmap("https://radio.nl")
            assertNotNull(bitmap)
            assertEquals(ArtworkImageProcessor.FAVICON_CARD_SIZE_PX, bitmap!!.width)
            assertEquals(ArtworkImageProcessor.FAVICON_CARD_SIZE_PX, bitmap.height)
            assertEquals(beforeRetryCalls + 1, fetchCount.get())
            assertNotNull(repo.getMemoryBitmap(hash))
            assertNotNull(repo.cachedFileIfFreshOrUsable(hash))

            // Second load comes from memory cache with zero HTTP calls
            val cachedBitmap = repo.loadFaviconBitmap("https://radio.nl")
            assertNotNull(cachedBitmap)
            assertEquals(beforeRetryCalls + 1, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingOneWaiterDoesNotFailSiblingDeduplicatedCaller() = runTest {
        val dir = Files.createTempDirectory("fav_repo_6").toFile()
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray {
                    fetchCount.incrementAndGet()
                    delay(100)
                    return encodePng(64, 64, Color.YELLOW)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://shared.nl", "g")))
            }
            val repo = StationFaviconRepository(
                dir,
                registry,
                fetcher,
                ioDispatcher = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher
            )
            val hash = FaviconHostNormalizer.hashForHost("shared.nl")

            val cancelledJob = async { repo.resolveFaviconFile(hash) }
            val survivingJob = async { repo.resolveFaviconFile(hash) }
            delay(20)
            cancelledJob.cancel()

            val file = survivingJob.await()
            assertNotNull(file)
            assertTrue(file!!.exists())
            assertEquals(1, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun blockingResolveReturnsCachedOrFetchedFile() {
        val dir = Files.createTempDirectory("fav_repo_7").toFile()
        try {
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? =
                    if (url.contains("google.com")) encodePng(64, 64, Color.BLUE) else null
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://blocking.nl", "g")))
            }
            val repo = StationFaviconRepository(dir, registry, fetcher)
            val hash = FaviconHostNormalizer.hashForHost("blocking.nl")

            val file = repo.resolveFaviconFileBlocking(hash)
            assertNotNull(file)
            assertTrue(file!!.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun disabledFetchNeverCallsNetworkAndHidesCachedFiles() = runTest {
        val dir = Files.createTempDirectory("fav_repo_privacy_1").toFile()
        try {
            val fetchEnabled = AtomicBoolean(true)
            val fetchCount = AtomicInteger(0)
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    fetchCount.incrementAndGet()
                    return if (url.contains("google.com")) encodePng(64, 64, Color.BLUE) else null
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://privacy.nl", "g")))
            }
            val repo = StationFaviconRepository(
                cacheDir = dir,
                registry = registry,
                fetcher = fetcher,
                isFetchEnabled = { fetchEnabled.get() }
            )
            val hash = FaviconHostNormalizer.hashForHost("privacy.nl")

            assertNotNull(repo.loadFaviconBitmap("https://privacy.nl"))
            assertEquals(1, fetchCount.get())

            // Disable fetch -> must hide disk & memory cache and make zero network calls
            fetchEnabled.set(false)
            assertNull(repo.cachedFileIfFreshOrUsable(hash))
            assertNull(repo.getMemoryBitmap(hash))
            assertNull(repo.resolveFaviconFile(hash))
            assertNull(repo.loadFaviconBitmap("https://privacy.nl"))
            assertNull(repo.resolveFaviconFileBlocking(hash))
            assertEquals(1, fetchCount.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearCacheDeletesDiskAndMemoryCacheAndDropsInFlightWrites() = runTest {
        val dir = Files.createTempDirectory("fav_repo_privacy_2").toFile()
        try {
            val fetchEnabled = AtomicBoolean(true)
            val gate = CompletableDeferred<Unit>()
            val fetchStarted = CompletableDeferred<Unit>()
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    if (url.contains("inflight.nl")) {
                        fetchStarted.complete(Unit)
                        gate.await()
                    }
                    return if (url.contains("google.com")) encodePng(64, 64, Color.RED) else null
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(
                    listOf(
                        Station("1", "Cached", "", "https://s/1", "https://cached.nl", "g"),
                        Station("2", "InFlight", "", "https://s/2", "https://inflight.nl", "g")
                    )
                )
            }
            val repo = StationFaviconRepository(
                cacheDir = dir,
                registry = registry,
                fetcher = fetcher,
                ioDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                isFetchEnabled = { fetchEnabled.get() }
            )
            val cachedHash = FaviconHostNormalizer.hashForHost("cached.nl")
            val inflightHash = FaviconHostNormalizer.hashForHost("inflight.nl")

            val cachedFile = repo.resolveFaviconFile(cachedHash)
            assertNotNull(cachedFile)
            assertTrue(cachedFile!!.exists())
            assertNotNull(repo.loadFaviconBitmap("https://cached.nl"))
            assertNotNull(repo.getMemoryBitmap(cachedHash))

            // Start an in-flight request, then disable and clear cache before it finishes
            val inflightJob = async { repo.resolveFaviconFile(inflightHash) }
            fetchStarted.await()
            fetchEnabled.set(false)
            repo.clearCache()
            gate.complete(Unit)

            assertNull(inflightJob.await())
            assertFalse("Expected cached favicon file deleted", cachedFile.exists())
            fetchEnabled.set(true)
            assertNull(repo.getMemoryBitmap(cachedHash))
            assertNull(repo.cachedFileIfFreshOrUsable(cachedHash))
            assertNull(repo.cachedFileIfFreshOrUsable(inflightHash))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun disablingMidFlightPreventsDuckDuckGoFallbackRequest() = runTest {
        val dir = Files.createTempDirectory("fav_repo_privacy_3").toFile()
        try {
            val fetchEnabled = AtomicBoolean(true)
            val googleStarted = CompletableDeferred<Unit>()
            val allowGoogleFinish = CompletableDeferred<Unit>()
            val requestedUrls = java.util.Collections.synchronizedList(mutableListOf<String>())
            val fetcher = object : ArtworkHttpFetcher {
                override suspend fun fetchBytes(url: String, maxBytes: Int, callTimeoutMs: Long): ByteArray? {
                    requestedUrls.add(url)
                    if (url.contains("google.com")) {
                        googleStarted.complete(Unit)
                        allowGoogleFinish.await()
                        // Simulate Google failing / returning null after user disabled artwork fetching
                        return null
                    }
                    return encodePng(64, 64, Color.GREEN)
                }
            }
            val registry = FaviconHostRegistry().apply {
                registerStations(listOf(Station("1", "Test", "", "https://s/1", "https://fallback-test.nl", "g")))
            }
            val repo = StationFaviconRepository(
                cacheDir = dir,
                registry = registry,
                fetcher = fetcher,
                ioDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                isFetchEnabled = { fetchEnabled.get() }
            )
            val hash = FaviconHostNormalizer.hashForHost("fallback-test.nl")

            val job = async { repo.resolveFaviconFile(hash) }
            googleStarted.await()
            fetchEnabled.set(false)
            allowGoogleFinish.complete(Unit)

            assertNull(job.await())
            assertTrue(
                "DuckDuckGo must NOT be requested after fetchArtwork was disabled mid-flight: $requestedUrls",
                requestedUrls.none { it.contains("duckduckgo.com") }
            )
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
