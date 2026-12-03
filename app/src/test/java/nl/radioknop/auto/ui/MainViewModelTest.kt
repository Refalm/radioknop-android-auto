package nl.radioknop.auto.ui

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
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
}
