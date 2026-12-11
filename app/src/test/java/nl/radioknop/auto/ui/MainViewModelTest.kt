package nl.radioknop.auto.ui

import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import nl.radioknop.auto.data.AppSettingsStore
import nl.radioknop.auto.data.CatalogCacheStore
import nl.radioknop.auto.data.RadioknopApi
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalogParser
import nl.radioknop.auto.domain.StationSearchEngine
import nl.radioknop.auto.domain.stationIdFromUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val sampleApiJson = """
        {
          "ambient": [
            {
              "name": "Ambient Space",
              "description": "Rustige klanken.",
              "url": "https://stream.example.nl/ambient",
              "website": ""
            }
          ],
          "rock": [
            {
              "name": "Arrow Classic Rock",
              "description": "Klassieke rock.",
              "url": "https://stream.example.nl/arrow",
              "website": ""
            }
          ]
        }
    """.trimIndent()

    private class FakePlaybackGateway : PlaybackGateway {
        private val _playbackState = MutableStateFlow(PlaybackUiState())
        override val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

        val playedCalls = mutableListOf<Pair<Station, PlaybackContext>>()
        var stopCount = 0
        var skipNextCount = 0
        var skipPrevCount = 0

        override fun playStation(station: Station, context: PlaybackContext) {
            playedCalls.add(station to context)
            _playbackState.value = PlaybackUiState(
                activeStation = station,
                isPlaying = true,
                isConnecting = false
            )
        }

        override fun togglePlayStop() {
            if (_playbackState.value.isPlaying) {
                stop()
            } else {
                val active = _playbackState.value.activeStation
                if (active != null) {
                    _playbackState.value = _playbackState.value.copy(isPlaying = true)
                }
            }
        }

        override fun stop() {
            stopCount++
            _playbackState.value = _playbackState.value.copy(isPlaying = false, isConnecting = false)
        }

        override fun skipNext() {
            skipNextCount++
        }

        override fun skipPrevious() {
            skipPrevCount++
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createRepo(): StationRepository = StationRepository(
        api = object : RadioknopApi {
            override suspend fun fetchCatalogJson(): String = sampleApiJson
        },
        cacheStore = CatalogCacheStore(tempFolder.newFolder()),
        parser = StationCatalogParser(),
        ioDispatcher = testDispatcher
    )

    private fun CoroutineScope.createSettingsStore(fileName: String = "settings.preferences_pb"): AppSettingsStore {
        val dsFile = File(tempFolder.newFolder(), fileName)
        val dataStore = PreferenceDataStoreFactory.create(scope = this) { dsFile }
        return AppSettingsStore(dataStore)
    }

    @Test
    fun coldStartAutoResumesLastPlayedStationWhenIdle() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.GenreContext("rock"))

        val gateway = FakePlaybackGateway()
        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )

        advanceUntilIdle()

        assertEquals(1, gateway.playedCalls.size)
        assertEquals("Arrow Classic Rock", gateway.playedCalls.first().first.name)
        assertEquals(PlaybackContext.GenreContext("rock"), gateway.playedCalls.first().second)
        assertEquals("Arrow Classic Rock", viewModel.uiState.value.playback.activeStation?.name)
    }

    @Test
    fun manualStopDoesNotAutoResumeOnSubsequentStateUpdates() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.Recent)

        val repo = createRepo()
        val gateway = FakePlaybackGateway()
        val viewModel = MainViewModel(
            repository = repo,
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()
        assertEquals(1, gateway.playedCalls.size)

        viewModel.onTogglePlayStop()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.playback.isPlaying)

        // Trigger a subsequent catalog refresh; must NOT auto-restart playback
        repo.refresh()
        advanceUntilIdle()

        assertEquals(1, gateway.playedCalls.size)
        assertFalse(viewModel.uiState.value.playback.isPlaying)
    }

    @Test
    fun firstLaunchWithEmptyHistoryDoesNotAutoPlay() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "empty_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        assertTrue(gateway.playedCalls.isEmpty())
        assertFalse(viewModel.uiState.value.playback.isPlaying)
    }

    @Test
    fun liveSearchFiltersStationsAndOneTapPlaysImmediately() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "search_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        viewModel.onOpenSearch()
        viewModel.onSearchQueryChanged("ambient")
        advanceUntilIdle()

        val results = viewModel.uiState.value.searchResults
        assertEquals(listOf("Ambient Space"), results.map { it.name })

        viewModel.onSelectStation(results.first(), PlaybackContext.Recent)
        advanceUntilIdle()

        assertEquals(1, gateway.playedCalls.size)
        assertEquals("Ambient Space", gateway.playedCalls.first().first.name)
    }

    @Test
    fun genreSelectionAndBackNavigationWorkInMinimalClicks() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "nav_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        viewModel.onSelectGenre("rock")
        assertEquals("rock", viewModel.uiState.value.selectedGenreId)

        assertTrue(viewModel.onNavigateBack())
        assertNull(viewModel.uiState.value.selectedGenreId)

        viewModel.onOpenSearch()
        assertTrue(viewModel.uiState.value.isSearchOpen)
        assertTrue(viewModel.onNavigateBack())
        assertFalse(viewModel.uiState.value.isSearchOpen)

        assertFalse(viewModel.onNavigateBack())
    }

    @Test
    fun togglePlayStopPreservesSavedGenreContextOnResume() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "genre_resume.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.GenreContext("rock"))

        val gateway = object : PlaybackGateway {
            private val _state = MutableStateFlow(PlaybackUiState())
            override val playbackState: StateFlow<PlaybackUiState> = _state.asStateFlow()
            val playedCalls = mutableListOf<Pair<Station, PlaybackContext>>()
            override fun playStation(station: Station, context: PlaybackContext) {
                playedCalls.add(station to context)
                _state.value = PlaybackUiState(activeStation = station, isPlaying = true)
            }
            override fun togglePlayStop() { /* controller not yet connected -> no-op */ }
            override fun stop() { _state.value = _state.value.copy(isPlaying = false) }
            override fun skipNext() {}
            override fun skipPrevious() {}
        }

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()
        viewModel.onTogglePlayStop() // stop
        advanceUntilIdle()
        viewModel.onTogglePlayStop() // resume via fallback playStation
        advanceUntilIdle()

        assertEquals(2, gateway.playedCalls.size)
        assertEquals(PlaybackContext.GenreContext("rock"), gateway.playedCalls.last().second)
    }

    @Test
    fun exposesArtworkUriFromPlaybackGatewayAndPreservesColdStartWebsite() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "artwork_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/1fm"),
            name = "1.FM",
            description = "Hits.",
            streamUrl = "https://stream.example.nl/1fm",
            website = "https://www.1.fm",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.Recent)

        val playbackFlow = MutableStateFlow(PlaybackUiState())
        val gateway = object : PlaybackGateway {
            override val playbackState: StateFlow<PlaybackUiState> = playbackFlow.asStateFlow()
            override fun playStation(station: Station, context: PlaybackContext) {
                // Keep playbackState.activeStation null until MediaController connects
            }
            override fun togglePlayStop() {}
            override fun stop() {}
            override fun skipNext() {}
            override fun skipPrevious() {}
        }

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        // Cold start before playback connects: activeStation comes from recentStore.lastPlayed
        assertEquals("https://www.1.fm", viewModel.uiState.value.playback.activeStation?.website)
        assertNull(viewModel.uiState.value.playback.artworkUri)

        // When PlaybackGateway emits live track artworkUri, MainViewModel exposes it unchanged
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}")
        playbackFlow.value = PlaybackUiState(
            activeStation = saved,
            liveTrackTitle = "Queen - Radio Ga Ga",
            isPlaying = true,
            artworkUri = trackUri
        )
        advanceUntilIdle()

        assertEquals(trackUri, viewModel.uiState.value.playback.artworkUri)
        assertEquals("Queen - Radio Ga Ga", viewModel.uiState.value.playback.liveTrackTitle)
    }

    @Test
    fun registersCatalogAndRecentStationsViaCallback() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "register_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val recentStation = Station(
            id = stationIdFromUrl("https://stream.example.nl/recent-only"),
            name = "Recent Only",
            description = "Uit historie.",
            streamUrl = "https://stream.example.nl/recent-only",
            website = "https://www.recent-only.nl",
            genreId = "pop"
        )
        recentStore.recordPlayed(recentStation, PlaybackContext.Recent)

        val catalogJsonWithWebsite = """
            {
              "rock": [
                {
                  "name": "1.FM",
                  "description": "Rock hits.",
                  "url": "https://stream.example.nl/1fm",
                  "website": "https://www.1.fm"
                }
              ]
            }
        """.trimIndent()
        val repo = StationRepository(
            api = object : RadioknopApi {
                override suspend fun fetchCatalogJson(): String = catalogJsonWithWebsite
            },
            cacheStore = CatalogCacheStore(tempFolder.newFolder()),
            parser = StationCatalogParser(),
            ioDispatcher = testDispatcher
        )

        val registeredWebsites = mutableSetOf<String>()
        MainViewModel(
            repository = repo,
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = FakePlaybackGateway(),
            onRegisterStations = { stations ->
                stations.mapTo(registeredWebsites) { it.website }
            }
        )
        advanceUntilIdle()

        assertTrue(registeredWebsites.contains("https://www.1.fm"))
        assertTrue(registeredWebsites.contains("https://www.recent-only.nl"))
    }

    @Test
    fun stationInfoSheetOpensOnlyWhenActiveStationExistsAndClosesOnDismissOrBack() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "info_sheet.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        // No active station -> must stay closed
        viewModel.onOpenStationInfo()
        assertFalse(viewModel.uiState.value.isStationInfoOpen)

        val station = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://www.arrow.nl",
            genreId = "rock"
        )
        viewModel.onSelectStation(station, PlaybackContext.Recent)
        advanceUntilIdle()

        viewModel.onOpenStationInfo()
        assertTrue(viewModel.uiState.value.isStationInfoOpen)

        viewModel.onDismissStationInfo()
        assertFalse(viewModel.uiState.value.isStationInfoOpen)

        viewModel.onOpenStationInfo()
        assertTrue(viewModel.uiState.value.isStationInfoOpen)
        assertTrue(viewModel.onNavigateBack())
        assertFalse(viewModel.uiState.value.isStationInfoOpen)
    }

    @Test
    fun enrichesActiveStationDescriptionAndWebsiteFromCatalog() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "enrich_catalog.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val catalogJson = """
            {
              "rock": [
                {
                  "name": "Arrow Classic Rock",
                  "description": "Klassieke rock uit alle decennia.",
                  "url": "https://stream.example.nl/arrow",
                  "website": "https://www.arrow.nl"
                }
              ]
            }
        """.trimIndent()
        val repo = StationRepository(
            api = object : RadioknopApi {
                override suspend fun fetchCatalogJson(): String = catalogJson
            },
            cacheStore = CatalogCacheStore(tempFolder.newFolder()),
            parser = StationCatalogParser(),
            ioDispatcher = testDispatcher
        )

        val playbackFlow = MutableStateFlow(PlaybackUiState())
        val gateway = object : PlaybackGateway {
            override val playbackState: StateFlow<PlaybackUiState> = playbackFlow.asStateFlow()
            override fun playStation(station: Station, context: PlaybackContext) {}
            override fun togglePlayStop() {}
            override fun stop() {}
            override fun skipNext() {}
            override fun skipPrevious() {}
        }

        val viewModel = MainViewModel(
            repository = repo,
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        // Simulate MediaController reporting a station with missing website and track-overwritten description
        playbackFlow.value = PlaybackUiState(
            activeStation = Station(
                id = stationIdFromUrl("https://stream.example.nl/arrow"),
                name = "Arrow Classic Rock",
                description = "Queen - Bohemian Rhapsody",
                streamUrl = "https://stream.example.nl/arrow",
                website = "",
                genreId = ""
            ),
            liveTrackTitle = "Queen - Bohemian Rhapsody",
            isPlaying = true
        )
        advanceUntilIdle()

        val active = viewModel.uiState.value.playback.activeStation
        assertEquals("Klassieke rock uit alle decennia.", active?.description)
        assertEquals("https://www.arrow.nl", active?.website)
        assertEquals("rock", active?.genreId)
    }

    @Test
    fun aboutSheetOpensAndClosesOnDismissOrBack() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "about_sheet.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = backgroundScope.createSettingsStore(),
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isAboutOpen)

        viewModel.onOpenAbout()
        assertTrue(viewModel.uiState.value.isAboutOpen)

        viewModel.onDismissAbout()
        assertFalse(viewModel.uiState.value.isAboutOpen)

        viewModel.onOpenAbout()
        assertTrue(viewModel.uiState.value.isAboutOpen)
        assertTrue(viewModel.onNavigateBack())
        assertFalse(viewModel.uiState.value.isAboutOpen)
    }

    @Test
    fun coldStartDoesNotAutoResumeWhenAutoPlaySettingIsDisabled() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "no_autoplay_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val settingsStore = backgroundScope.createSettingsStore("no_autoplay_settings.preferences_pb")
        settingsStore.setAutoPlayOnOpen(false)

        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://www.arrow.nl",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.GenreContext("rock"))

        val gateway = FakePlaybackGateway()
        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = settingsStore,
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )

        advanceUntilIdle()

        assertTrue("Must not auto-play when autoPlayOnOpen is disabled", gateway.playedCalls.isEmpty())
        assertFalse(viewModel.uiState.value.autoPlayOnOpen)
        assertFalse(viewModel.uiState.value.playback.isPlaying)
        assertEquals("Arrow Classic Rock", viewModel.uiState.value.playback.activeStation?.name)

        // Enabling autoplay in Settings while idle must NOT abruptly start playback
        viewModel.onSetAutoPlayOnOpen(true)
        settingsStore.settings.first { it.autoPlayOnOpen }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.autoPlayOnOpen)
        assertTrue("Re-enabling autoplay in Settings must wait until next launch", gateway.playedCalls.isEmpty())
    }

    @Test
    fun disablingFetchArtworkMasksArtworkUriAndClearsCache() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "artwork_toggle_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val settingsStore = backgroundScope.createSettingsStore("artwork_toggle_settings.preferences_pb")

        val station = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://www.arrow.nl",
            genreId = "rock"
        )
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}")
        val playbackFlow = MutableStateFlow(
            PlaybackUiState(
                activeStation = station,
                liveTrackTitle = "Queen - Radio Ga Ga",
                isPlaying = true,
                artworkUri = trackUri
            )
        )
        val gateway = object : PlaybackGateway {
            override val playbackState: StateFlow<PlaybackUiState> = playbackFlow.asStateFlow()
            override fun playStation(station: Station, context: PlaybackContext) {}
            override fun togglePlayStop() {}
            override fun stop() {}
            override fun skipNext() {}
            override fun skipPrevious() {}
        }

        var clearCacheCalls = 0
        val cacheCleared = CompletableDeferred<Unit>()
        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = settingsStore,
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway,
            onClearArtworkCache = {
                clearCacheCalls++
                cacheCleared.complete(Unit)
            }
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.fetchArtwork)
        assertEquals(trackUri, viewModel.uiState.value.playback.artworkUri)

        viewModel.onSetFetchArtwork(false)
        cacheCleared.await()
        settingsStore.settings.first { !it.fetchArtwork }
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.fetchArtwork)
        assertNull(viewModel.uiState.value.playback.artworkUri)
        assertEquals(1, clearCacheCalls)

        viewModel.onSetFetchArtwork(true)
        settingsStore.settings.first { it.fetchArtwork }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.fetchArtwork)
        assertEquals(trackUri, viewModel.uiState.value.playback.artworkUri)
        assertEquals(1, clearCacheCalls)
    }

    @Test
    fun settingsAndAboutBackNavigationReturnsFromAboutToSettingsToHome() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "settings_nav_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val settingsStore = backgroundScope.createSettingsStore("settings_nav_settings.preferences_pb")
        val gateway = FakePlaybackGateway()

        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = settingsStore,
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isSettingsOpen)

        viewModel.onOpenSettings()
        assertTrue(viewModel.uiState.value.isSettingsOpen)
        assertFalse(viewModel.uiState.value.isAboutOpen)

        // Opening About from Settings keeps Settings open underneath
        viewModel.onOpenAbout()
        assertTrue(viewModel.uiState.value.isSettingsOpen)
        assertTrue(viewModel.uiState.value.isAboutOpen)

        // First Back closes About and stays on Settings
        assertTrue(viewModel.onNavigateBack())
        assertFalse(viewModel.uiState.value.isAboutOpen)
        assertTrue(viewModel.uiState.value.isSettingsOpen)

        // Second Back closes Settings and returns Home
        assertTrue(viewModel.onNavigateBack())
        assertFalse(viewModel.uiState.value.isSettingsOpen)

        // Third Back returns false
        assertFalse(viewModel.onNavigateBack())
    }

    @Test
    fun openingSettingsBeforeColdStartSuppressesAutoResume() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "app_prefs_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)
        val settingsStore = backgroundScope.createSettingsStore("app_prefs_settings.preferences_pb")

        val saved = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://www.arrow.nl",
            genreId = "rock"
        )
        recentStore.recordPlayed(saved, PlaybackContext.Recent)

        val gateway = FakePlaybackGateway()
        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = settingsStore,
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway
        )
        // Simulate ACTION_APPLICATION_PREFERENCES launching directly into Settings before first combine emission
        viewModel.onOpenSettings()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSettingsOpen)
        assertTrue(
            "Opening app directly into Settings must not auto-play radio audio",
            gateway.playedCalls.isEmpty()
        )
    }

    @Test
    fun optimisticSwitchToggleSurvivesConcurrentPlaybackEmissionAndRapidToggleSkipsStaleClear() = runTest(testDispatcher) {
        val dsFile = File(tempFolder.newFolder(), "optimistic_recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { dsFile }
        val recentStore = RecentStationsStore(dataStore)

        // Gated DataStore so first edit stays suspended deterministically while playback emits and user toggles back ON
        val firstEditStarted = CompletableDeferred<Unit>()
        val releaseFirstEdit = CompletableDeferred<Unit>()
        val prefsFlow = MutableStateFlow(androidx.datastore.preferences.core.emptyPreferences())
        var editCount = 0
        val gatedDataStore = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> {
            override val data = prefsFlow
            override suspend fun updateData(
                transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences
            ): androidx.datastore.preferences.core.Preferences {
                val callNum = ++editCount
                if (callNum == 1) {
                    firstEditStarted.complete(Unit)
                    releaseFirstEdit.await()
                }
                val updated = transform(prefsFlow.value)
                prefsFlow.value = updated
                return updated
            }
        }
        val settingsStore = AppSettingsStore(gatedDataStore)

        val station = Station(
            id = stationIdFromUrl("https://stream.example.nl/arrow"),
            name = "Arrow Classic Rock",
            description = "Klassieke rock.",
            streamUrl = "https://stream.example.nl/arrow",
            website = "https://www.arrow.nl",
            genreId = "rock"
        )
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"a".repeat(32)}")
        val playbackFlow = MutableStateFlow(
            PlaybackUiState(
                activeStation = station,
                liveTrackTitle = "Queen - Radio Ga Ga",
                isPlaying = true,
                artworkUri = trackUri
            )
        )
        val gateway = object : PlaybackGateway {
            override val playbackState: StateFlow<PlaybackUiState> = playbackFlow.asStateFlow()
            override fun playStation(station: Station, context: PlaybackContext) {}
            override fun togglePlayStop() {}
            override fun stop() {}
            override fun skipNext() {}
            override fun skipPrevious() {}
        }

        var clearCacheCalls = 0
        val viewModel = MainViewModel(
            repository = createRepo(),
            recentStore = recentStore,
            settingsStore = settingsStore,
            searchEngine = StationSearchEngine(),
            playbackGateway = gateway,
            onClearArtworkCache = { clearCacheCalls++ }
        )
        advanceUntilIdle()

        // Toggle fetchArtwork OFF; first DataStore edit suspends on releaseFirstEdit
        viewModel.onSetFetchArtwork(false)
        firstEditStarted.await()

        // Concurrent playback emission while DataStore still holds stale true must NOT revert UI state
        playbackFlow.value = playbackFlow.value.copy(liveTrackTitle = "ABBA - Waterloo")
        advanceUntilIdle()

        assertFalse("Concurrent playback emission must not revert optimistic fetchArtwork=false", viewModel.uiState.value.fetchArtwork)
        assertNull("Concurrent playback emission must not leak artworkUri while fetchArtwork=false", viewModel.uiState.value.playback.artworkUri)

        // Rapidly toggle back ON while the OFF edit is still in flight, then let DataStore finish
        viewModel.onSetFetchArtwork(true)
        releaseFirstEdit.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.fetchArtwork)
        assertEquals(trackUri, viewModel.uiState.value.playback.artworkUri)
        assertEquals("Rapid OFF->ON toggle must skip stale cache clear", 0, clearCacheCalls)
    }
}
