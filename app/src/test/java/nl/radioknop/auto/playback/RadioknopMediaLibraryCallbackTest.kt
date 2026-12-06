package nl.radioknop.auto.playback

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import nl.radioknop.auto.artwork.FaviconHostRegistry
import nl.radioknop.auto.data.CatalogCacheStore
import nl.radioknop.auto.data.RadioknopApi
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalogParser
import nl.radioknop.auto.domain.StationSearchEngine
import nl.radioknop.auto.domain.stationIdFromUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadioknopMediaLibraryCallbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeSession: MediaLibraryService.MediaLibrarySession? = null

    class StubMediaLibraryService : MediaLibraryService() {
        override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = null
    }

    private class MinimalPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaybackState(STATE_IDLE)
            .build()

        override fun handleSetMediaItems(
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    @After
    fun tearDown() {
        activeSession?.release()
        testScope.cancel()
    }

    private val sampleApiJson = """
        {
          "jazz": [
            {
              "name": "Jazz FM",
              "description": "Klassieke jazz.",
              "url": "https://stream.example.nl/jazz-fm",
              "website": "https://jazz.example.nl"
            }
          ],
          "rock": [
            {
              "name": "Arrow Classic Rock",
              "description": "Rock hits.",
              "url": "https://stream.example.nl/arrow",
              "website": "https://arrow.nl"
            }
          ]
        }
    """.trimIndent()

    private fun createFixture(
        faviconHostRegistry: FaviconHostRegistry = FaviconHostRegistry()
    ): Triple<RadioknopLibraryCallback, MediaLibraryService.MediaLibrarySession, RecentStationsStore> {
        val repo = StationRepository(
            api = object : RadioknopApi {
                override suspend fun fetchCatalogJson(): String = sampleApiJson
            },
            cacheStore = CatalogCacheStore(tempFolder.newFolder()),
            parser = StationCatalogParser()
        )
        runBlocking { repo.loadInitial() }

        val dsFile = File(tempFolder.newFolder(), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = testScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val browseTreeBuilder = BrowseTreeBuilder(
            artworkAuthority = "nl.radioknop.auto.artwork",
            recentTabTitle = "Recent",
            genresTabTitle = "Genres"
        )
        val callback = RadioknopLibraryCallback(
            repository = repo,
            recentStore = recentStore,
            searchEngine = StationSearchEngine(),
            browseTreeBuilder = browseTreeBuilder,
            scope = testScope,
            faviconHostRegistry = faviconHostRegistry
        )
        val service = Robolectric.setupService(StubMediaLibraryService::class.java)
        val session = MediaLibraryService.MediaLibrarySession.Builder(service, MinimalPlayer(), callback)
            .setId("test-session-${System.nanoTime()}")
            .build()
        activeSession = session
        return Triple(callback, session, recentStore)
    }

    private fun testBrowser(): MediaSession.ControllerInfo =
        MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.google.android.projection.gearhead",
            1,
            1,
            0,
            0,
            false,
            Bundle.EMPTY
        )

    @Test
    fun onGetItemResolvesBrowsableBrowseTreeNodesAndRejectsUnknownIds() {
        val (callback, session, _) = createFixture()
        val browser = testBrowser()

        val browsableIds = listOf(
            BrowseIds.ROOT,
            BrowseIds.RECENT_ROOT,
            BrowseIds.TAB_RECENT,
            BrowseIds.TAB_GENRES,
            BrowseIds.genreId("jazz")
        )
        for (id in browsableIds) {
            val result = callback.onGetItem(session, browser, id).get()
            assertEquals("Expected RESULT_SUCCESS for $id", LibraryResult.RESULT_SUCCESS, result.resultCode)
            assertEquals(id, result.value?.mediaId)
            assertEquals(true, result.value?.mediaMetadata?.isBrowsable)
            assertEquals(false, result.value?.mediaMetadata?.isPlayable)
        }

        val unknownGenre = callback.onGetItem(session, browser, BrowseIds.genreId("does-not-exist")).get()
        assertEquals(SessionError.ERROR_BAD_VALUE, unknownGenre.resultCode)

        val unknownId = callback.onGetItem(session, browser, "unknown:item").get()
        assertEquals(SessionError.ERROR_BAD_VALUE, unknownId.resultCode)
    }

    @Test
    fun onSubscribeSucceedsForBrowsableNodesAndRejectsPlayableOrUnknownIds() {
        val (callback, session, _) = createFixture()
        val browser = testBrowser()

        for (parentId in listOf(
            BrowseIds.ROOT,
            BrowseIds.RECENT_ROOT,
            BrowseIds.TAB_RECENT,
            BrowseIds.TAB_GENRES,
            BrowseIds.genreId("jazz")
        )) {
            val result = callback.onSubscribe(session, browser, parentId, null).get()
            assertEquals("Expected subscribe success for $parentId", LibraryResult.RESULT_SUCCESS, result.resultCode)
        }

        val stationId = BrowseIds.stationId(stationIdFromUrl("https://stream.example.nl/jazz-fm"))
        val playableSub = callback.onSubscribe(session, browser, stationId, null).get()
        assertEquals(SessionError.ERROR_BAD_VALUE, playableSub.resultCode)

        val unknownSub = callback.onSubscribe(session, browser, "unknown:node", null).get()
        assertEquals(SessionError.ERROR_BAD_VALUE, unknownSub.resultCode)
    }

    @Test
    fun onGetLibraryRootWithIsRecentReturnsRecentRoot() {
        val (callback, session, _) = createFixture()
        val params = MediaLibraryService.LibraryParams.Builder().setRecent(true).build()

        val result = callback.onGetLibraryRoot(session, testBrowser(), params).get()

        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        assertEquals(BrowseIds.RECENT_ROOT, result.value?.mediaId)
        assertTrue(result.params?.isRecent == true)
        assertTrue(result.params?.extras?.getBoolean(BrowseTreeBuilder.EXTRA_SEARCH_SUPPORTED) == true)
        assertTrue(result.params?.extras?.getBoolean(BrowseTreeBuilder.EXTRA_CONTENT_STYLE_SUPPORTED) == true)
    }

    @Test
    fun onGetChildrenHandlesLegacyUnboundedPageSizeWithoutIntegerOverflow() {
        val (callback, session, _) = createFixture()

        val firstPage = callback.onGetChildren(session, testBrowser(), BrowseIds.TAB_GENRES, 0, Int.MAX_VALUE, null).get()
        assertEquals(LibraryResult.RESULT_SUCCESS, firstPage.resultCode)
        assertEquals(2, firstPage.value?.size)

        val outOfRangePage = callback.onGetChildren(session, testBrowser(), BrowseIds.TAB_GENRES, 2, Int.MAX_VALUE, null).get()
        assertEquals(LibraryResult.RESULT_SUCCESS, outOfRangePage.resultCode)
        assertTrue(outOfRangePage.value.orEmpty().isEmpty())
    }

    @Test
    fun mediaLibraryServiceBindsForBothAndroidAutoLegacyBrowserAndMedia3Intents() {
        val controller = Robolectric.buildService(RadioknopMediaLibraryService::class.java).create()
        val service = controller.get()
        try {
            val legacyBinder = service.onBind(Intent("android.media.browse.MediaBrowserService"))
            val media3Binder = service.onBind(Intent(MediaLibraryService.SERVICE_INTERFACE))
            assertTrue("Expected binder for legacy MediaBrowserService (Android Auto)", legacyBinder != null)
            assertTrue("Expected binder for Media3 MediaLibraryService", media3Binder != null)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun onTaskRemovedStopsServiceWhenNotPlayingToSaveBattery() {
        val controller = Robolectric.buildService(RadioknopMediaLibraryService::class.java).create()
        val service = controller.get()
        try {
            service.onTaskRemoved(Intent())
            assertTrue(
                "Expected idle service to stop itself when app task is swiped away",
                org.robolectric.Shadows.shadowOf(service).isStoppedBySelf
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun onPlaybackResumptionReturnsSavedLastStationEvenIfRemovedFromCatalog() {
        val (callback, session, recentStore) = createFixture()
        val removedStation = Station(
            id = stationIdFromUrl("https://stream.example.nl/old-removed"),
            name = "Old Removed Radio",
            description = "Niet meer in api.php",
            streamUrl = "https://stream.example.nl/old-removed",
            website = "",
            genreId = "nostalgisch"
        )
        runBlocking { recentStore.recordPlayed(removedStation, PlaybackContext.Recent) }

        val resumed = callback.onPlaybackResumption(session, testBrowser()).get()

        assertEquals(1, resumed.mediaItems.size)
        assertEquals("Old Removed Radio", resumed.mediaItems.first().mediaMetadata.title)
        assertEquals(
            "https://stream.example.nl/old-removed",
            resumed.mediaItems.first().localConfiguration?.uri.toString()
        )
    }

    @Test
    fun onSearchAndOnGetSearchResultReturnRankedMatchesAndHandleNoMatch() {
        val (callback, session, _) = createFixture()
        val browser = testBrowser()

        val searchResult = callback.onSearch(session, browser, "jazz", null).get()
        assertEquals(LibraryResult.RESULT_SUCCESS, searchResult.resultCode)

        val matches = callback.onGetSearchResult(session, browser, "jazz", 0, 20, null).get()
        assertEquals(LibraryResult.RESULT_SUCCESS, matches.resultCode)
        assertEquals(listOf("Jazz FM"), matches.value?.map { it.mediaMetadata.title.toString() })

        val noMatches = callback.onGetSearchResult(session, browser, "unknown-xyz", 0, 20, null).get()
        assertEquals(LibraryResult.RESULT_SUCCESS, noMatches.resultCode)
        assertTrue(noMatches.value.orEmpty().isEmpty())
    }

    @Test
    fun onSetMediaItemsWithSearchQueryResolvesVoiceCommandForGenreAndStation() {
        val (callback, session, _) = createFixture()
        val voiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("jazz")
                    .build()
            )
            .build()

        val resolved = callback.onSetMediaItems(
            session,
            testBrowser(),
            mutableListOf(voiceItem),
            0,
            0L
        ).get()

        assertEquals(1, resolved.mediaItems.size)
        assertEquals("Jazz FM", resolved.mediaItems.first().mediaMetadata.title)
        assertEquals(
            "https://stream.example.nl/jazz-fm",
            resolved.mediaItems.first().localConfiguration?.uri.toString()
        )
    }

    @Test
    fun onAddMediaItemsHydratesStreamUriAndRecordsRecentHistory() {
        val (callback, session, recentStore) = createFixture()
        val arrowId = stationIdFromUrl("https://stream.example.nl/arrow")
        val stubItem = MediaItem.Builder()
            .setMediaId(BrowseIds.stationId(arrowId))
            .build()

        val hydrated = callback.onAddMediaItems(session, testBrowser(), mutableListOf(stubItem)).get()

        assertEquals(1, hydrated.size)
        assertEquals("Arrow Classic Rock", hydrated.first().mediaMetadata.title)
        assertEquals(
            "https://stream.example.nl/arrow",
            hydrated.first().localConfiguration?.uri.toString()
        )
        val recentState = runBlocking { recentStore.currentState() }
        assertEquals("Arrow Classic Rock", recentState.lastPlayed?.name)
    }

    @Test
    fun emptyVoiceSearchQueryResumesLastPlayedOrFirstStation() {
        val (callback, session, recentStore) = createFixture()
        val arrow = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Rock hits.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "",
            genreId = "rock"
        )
        runBlocking { recentStore.recordPlayed(arrow, PlaybackContext.Recent) }

        val blankVoiceItem = MediaItem.Builder()
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery("").build())
            .build()

        val resolved = callback.onSetMediaItems(
            session,
            testBrowser(),
            mutableListOf(blankVoiceItem),
            0,
            0L
        ).get()

        assertEquals(1, resolved.mediaItems.size)
        assertEquals("Arrow Classic Rock", resolved.mediaItems.first().mediaMetadata.title)
    }

    @Test
    fun unmatchedVoiceSearchFailsFutureInsteadOfClearingActivePlayback() {
        val (callback, session, _) = createFixture()
        val unknownVoiceItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder().setSearchQuery("completely-unknown-xyz").build()
            )
            .build()

        val future = callback.onSetMediaItems(
            session,
            testBrowser(),
            mutableListOf(unknownVoiceItem),
            0,
            0L
        )
        try {
            future.get()
            org.junit.Assert.fail("Expected failed future for unmatched voice query so active playback is not cleared")
        } catch (_: java.util.concurrent.ExecutionException) {
            // expected
        }
    }

    @Test
    fun onSetMediaItemsPopulatesQueueWithRecentStationsAndActiveStationFirst() {
        val (callback, session, recentStore) = createFixture()
        val jazz = Station(
            id = stationIdFromUrl("https://stream.example.nl/jazz-fm"),
            name = "Jazz FM",
            description = "Klassieke jazz.",
            streamUrl = "https://stream.example.nl/jazz-fm",
            website = "https://jazz.example.nl",
            genreId = "jazz"
        )
        val arrow = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Rock hits.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://arrow.nl",
            genreId = "rock"
        )
        runBlocking {
            recentStore.recordPlayed(jazz, PlaybackContext.Recent)
            recentStore.recordPlayed(arrow, PlaybackContext.Recent)
        }

        // Now select Jazz FM again: queue should contain [Jazz FM, Arrow Classic Rock] starting at index 0
        val selectedItem = MediaItem.Builder()
            .setMediaId(BrowseIds.stationId(jazz.id))
            .build()
        val resolved = callback.onSetMediaItems(
            session,
            testBrowser(),
            mutableListOf(selectedItem),
            0,
            0L
        ).get()

        assertEquals(0, resolved.startIndex)
        assertEquals(
            listOf("Jazz FM", "Arrow Classic Rock"),
            resolved.mediaItems.map { it.mediaMetadata.title.toString() }
        )
    }

    @Test
    fun onPlaybackResumptionPopulatesQueueWithAllRecentStations() {
        val (callback, session, recentStore) = createFixture()
        val jazz = Station(
            id = stationIdFromUrl("https://stream.example.nl/jazz-fm"),
            name = "Jazz FM",
            description = "Klassieke jazz.",
            streamUrl = "https://stream.example.nl/jazz-fm",
            website = "https://jazz.example.nl",
            genreId = "jazz"
        )
        val arrow = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Rock hits.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://arrow.nl",
            genreId = "rock"
        )
        runBlocking {
            recentStore.recordPlayed(jazz, PlaybackContext.Recent)
            recentStore.recordPlayed(arrow, PlaybackContext.GenreContext("rock"))
        }

        val resumed = callback.onPlaybackResumption(session, testBrowser()).get()

        assertEquals(0, resumed.startIndex)
        assertEquals(
            listOf("Arrow Classic Rock", "Jazz FM"),
            resumed.mediaItems.map { it.mediaMetadata.title.toString() }
        )
        assertEquals(
            "rock",
            resumed.mediaItems.first().mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_CONTEXT_GENRE_ID)
        )
    }

    @Test
    fun extractStationFromItemPreservesWebsiteAndRegistersFaviconHost() {
        val registry = FaviconHostRegistry()
        val (callback, session, _) = createFixture(faviconHostRegistry = registry)
        val extras = Bundle().apply {
            putString(BrowseTreeBuilder.EXTRA_STATION_URL, "https://stream.example.nl/custom")
            putString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE, "https://www.custom-radio.nl/home")
            putString(BrowseTreeBuilder.EXTRA_STATION_GENRE_ID, "jazz")
        }
        val customItem = MediaItem.Builder()
            .setMediaId("station:custom-id")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle("Custom Radio")
                    .setSubtitle("Custom stream.")
                    .setExtras(extras)
                    .build()
            )
            .build()

        val resolved = callback.onAddMediaItems(session, testBrowser(), mutableListOf(customItem)).get()
        assertEquals(1, resolved.size)
        val resultExtras = resolved.first().mediaMetadata.extras
        assertEquals(
            "https://www.custom-radio.nl/home",
            resultExtras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE)
        )
        val expectedHost = checkNotNull(FaviconHostNormalizer.normalize("https://www.custom-radio.nl/home"))
        assertEquals(
            ArtworkContentProvider.uriForFavicon("nl.radioknop.auto.artwork", expectedHost.hash),
            resolved.first().mediaMetadata.artworkUri
        )
        assertEquals("www.custom-radio.nl", registry.hostForHash(expectedHost.hash))
    }

    @Test
    fun onPlaybackResumptionAndRecentChildrenRegisterStationsInFaviconHostRegistry() {
        val registryForResumption = FaviconHostRegistry()
        val (callback1, session1, recentStore1) = createFixture(faviconHostRegistry = registryForResumption)
        val recentOnlyStation = Station(
            id = stationIdFromUrl("https://stream.example.nl/recent-only"),
            name = "Recent Only FM",
            description = "Saved in recent.",
            streamUrl = "https://stream.example.nl/recent-only",
            website = "https://recent-only.example.nl",
            genreId = "rock"
        )
        runBlocking { recentStore1.recordPlayed(recentOnlyStation, PlaybackContext.Recent) }

        val resumed = callback1.onPlaybackResumption(session1, testBrowser()).get()
        assertEquals(1, resumed.mediaItems.size)
        val expectedHost1 = checkNotNull(FaviconHostNormalizer.normalize(recentOnlyStation.website))
        assertEquals("recent-only.example.nl", registryForResumption.hostForHash(expectedHost1.hash))

        val registryForRecentTab = FaviconHostRegistry()
        val (callback2, session2, recentStore2) = createFixture(faviconHostRegistry = registryForRecentTab)
        val tabRecentStation = Station(
            id = stationIdFromUrl("https://stream.example.nl/tab-recent"),
            name = "Tab Recent FM",
            description = "Shown in recent tab.",
            streamUrl = "https://stream.example.nl/tab-recent",
            website = "https://tab-recent.example.nl",
            genreId = "jazz"
        )
        runBlocking { recentStore2.recordPlayed(tabRecentStation, PlaybackContext.Recent) }

        val children = callback2.onGetChildren(session2, testBrowser(), BrowseIds.TAB_RECENT, 0, 20, null).get()
        assertEquals(1, children.value?.size)
        val expectedHost2 = checkNotNull(FaviconHostNormalizer.normalize(tabRecentStation.website))
        assertEquals("tab-recent.example.nl", registryForRecentTab.hostForHash(expectedHost2.hash))
    }

    @Test
    fun onSetMediaItemsRegistersQueuedRecentStationsInFaviconHostRegistry() {
        val registry = FaviconHostRegistry()
        val (callback, session, recentStore) = createFixture(faviconHostRegistry = registry)
        val queuedRecentStation = Station(
            id = stationIdFromUrl("https://stream.example.nl/queued-recent"),
            name = "Queued Recent FM",
            description = "Queued recent station.",
            streamUrl = "https://stream.example.nl/queued-recent",
            website = "https://queued-recent.example.nl/player",
            genreId = "rock"
        )
        runBlocking { recentStore.recordPlayed(queuedRecentStation, PlaybackContext.Recent) }

        val jazzId = stationIdFromUrl("https://stream.example.nl/jazz-fm")
        val selectedItem = MediaItem.Builder()
            .setMediaId(BrowseIds.stationId(jazzId))
            .build()

        val resolved = callback.onSetMediaItems(
            session,
            testBrowser(),
            mutableListOf(selectedItem),
            0,
            0L
        ).get()

        assertEquals(
            listOf("Jazz FM", "Queued Recent FM"),
            resolved.mediaItems.map { it.mediaMetadata.title.toString() }
        )
        val expectedQueuedHost = checkNotNull(FaviconHostNormalizer.normalize(queuedRecentStation.website))
        assertEquals("queued-recent.example.nl", registry.hostForHash(expectedQueuedHost.hash))
        val expectedJazzHost = checkNotNull(FaviconHostNormalizer.normalize("https://jazz.example.nl"))
        assertEquals("jazz.example.nl", registry.hostForHash(expectedJazzHost.hash))
    }
}
