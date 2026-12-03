package nl.radioknop.auto.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.StationCatalogParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StationRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val cachedJson = """
        {
          "ambient": [
            {"name": "Cached FM", "description": "Van cache", "url": "https://example.nl/cached", "website": ""}
          ]
        }
    """.trimIndent()

    private val freshJson = """
        {
          "rock": [
            {"name": "Fresh Rock", "description": "Van netwerk", "url": "https://example.nl/fresh", "website": ""}
          ]
        }
    """.trimIndent()

    private class FakeApi(
        var responseProvider: suspend () -> String
    ) : RadioknopApi {
        var callCount = 0
        override suspend fun fetchCatalogJson(): String {
            callCount++
            return responseProvider()
        }
    }

    @Test
    fun emitsFreshCacheImmediatelyWithoutNetworkCall() = runTest {
        val cacheDir = tempFolder.newFolder("fresh_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        val now = 1_700_000_000_000L
        cacheStore.write(cachedJson, nowMillis = now - 60_000L)

        val api = FakeApi { freshJson }
        val repo = StationRepository(api, cacheStore, StationCatalogParser(), clockMillis = { now })

        repo.loadInitial()

        val state = repo.state.value
        assertTrue(state is CatalogState.Ready)
        assertEquals("Cached FM", (state as CatalogState.Ready).catalog.uniqueStations.first().name)
        assertEquals(0, api.callCount)
    }

    @Test
    fun emitsStaleCacheImmediatelyAndRefreshesInBackground() = runTest {
        val cacheDir = tempFolder.newFolder("stale_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        val now = 1_700_000_000_000L
        val twoDaysAgo = now - 48L * 60 * 60 * 1000L
        cacheStore.write(cachedJson, nowMillis = twoDaysAgo)

        val seenFirstStation = mutableListOf<String>()
        lateinit var repo: StationRepository
        val api = FakeApi {
            // Capture state before network finishes: stale cache must already be Ready
            val current = repo.state.value
            if (current is CatalogState.Ready) {
                seenFirstStation.add(current.catalog.uniqueStations.first().name)
            }
            freshJson
        }
        repo = StationRepository(api, cacheStore, StationCatalogParser(), clockMillis = { now })

        repo.loadInitial()

        assertEquals(listOf("Cached FM"), seenFirstStation)
        val finalState = repo.state.value as CatalogState.Ready
        assertEquals("Fresh Rock", finalState.catalog.uniqueStations.first().name)
        assertEquals(1, api.callCount)
        assertEquals(freshJson, cacheStore.read()?.rawJson)
    }

    @Test
    fun keepsStaleCacheWhenBackgroundRefreshFails() = runTest {
        val cacheDir = tempFolder.newFolder("offline_stale_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        val now = 1_700_000_000_000L
        cacheStore.write(cachedJson, nowMillis = now - 48L * 60 * 60 * 1000L)

        val api = FakeApi { throw IOException("No network") }
        val repo = StationRepository(api, cacheStore, StationCatalogParser(), clockMillis = { now })

        repo.loadInitial()

        val state = repo.state.value
        assertTrue(state is CatalogState.Ready)
        assertEquals("Cached FM", (state as CatalogState.Ready).catalog.uniqueStations.first().name)
    }

    @Test
    fun recoversFromCorruptedCacheByFetchingFromNetwork() = runTest {
        val cacheDir = tempFolder.newFolder("corrupt_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        File(cacheDir, CatalogCacheStore.CACHE_FILE_NAME).writeText("NOT JSON AT ALL")

        val api = FakeApi { freshJson }
        val repo = StationRepository(api, cacheStore, StationCatalogParser())

        repo.loadInitial()

        val state = repo.state.value as CatalogState.Ready
        assertEquals("Fresh Rock", state.catalog.uniqueStations.first().name)
        assertEquals(1, api.callCount)
    }

    @Test
    fun emitsErrorOnFirstStartWithoutNetworkAndRecoversOnRetry() = runTest {
        val cacheDir = tempFolder.newFolder("retry_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        var fail = true
        val api = FakeApi {
            if (fail) throw IOException("Offline") else freshJson
        }
        val repo = StationRepository(api, cacheStore, StationCatalogParser())

        repo.loadInitial()
        assertTrue(repo.state.value is CatalogState.Error)

        fail = false
        val result = repo.refresh()
        assertTrue(result.isSuccess)
        val ready = repo.state.value as CatalogState.Ready
        assertEquals("Fresh Rock", ready.catalog.uniqueStations.first().name)
    }

    @Test
    fun concurrentLoadInitialCallsFetchApiOnlyOnce() = runTest {
        val cacheDir = tempFolder.newFolder("concurrent_repo")
        val cacheStore = CatalogCacheStore(cacheDir)
        val api = FakeApi {
            delay(50)
            freshJson
        }
        val repo = StationRepository(api, cacheStore, StationCatalogParser())

        listOf(
            async { repo.loadInitial() },
            async { repo.loadInitial() }
        ).awaitAll()

        assertEquals(1, api.callCount)
        val ready = repo.state.value as CatalogState.Ready
        assertEquals("Fresh Rock", ready.catalog.uniqueStations.first().name)
    }
}
