package nl.radioknop.auto.ui

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nl.radioknop.auto.R
import nl.radioknop.auto.data.AppSettings
import nl.radioknop.auto.data.AppSettingsStore
import nl.radioknop.auto.data.CatalogState
import nl.radioknop.auto.data.RecentStationsState
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.domain.StationSearchEngine
import nl.radioknop.auto.domain.stationIdFromUrl
import nl.radioknop.auto.playback.BrowseIds
import nl.radioknop.auto.playback.BrowseTreeBuilder
import nl.radioknop.auto.playback.RadioknopMediaLibraryService

data class PlaybackUiState(
    val activeStation: Station? = null,
    val liveTrackTitle: String? = null,
    val isPlaying: Boolean = false,
    val isConnecting: Boolean = false,
    val errorMessage: String? = null,
    val artworkUri: Uri? = null
)

interface PlaybackGateway {
    val playbackState: StateFlow<PlaybackUiState>
    fun playStation(station: Station, context: PlaybackContext)
    fun togglePlayStop()
    fun stop()
    fun skipNext()
    fun skipPrevious()
}

data class MainUiState(
    val catalogState: CatalogState = CatalogState.Loading,
    val recentStations: List<Station> = emptyList(),
    val showAllRecent: Boolean = false,
    val selectedGenreId: String? = null,
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<Station> = emptyList(),
    val isStationInfoOpen: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val isAboutOpen: Boolean = false,
    val autoPlayOnOpen: Boolean = true,
    val fetchArtwork: Boolean = true,
    val playback: PlaybackUiState = PlaybackUiState()
)

private data class CombinedMainData(
    val catalogState: CatalogState,
    val recentState: RecentStationsState,
    val playback: PlaybackUiState,
    val settings: AppSettings
)

class MainViewModel(
    private val repository: StationRepository,
    private val recentStore: RecentStationsStore,
    private val settingsStore: AppSettingsStore,
    private val searchEngine: StationSearchEngine,
    private val playbackGateway: PlaybackGateway,
    private val onRegisterStations: (Iterable<Station>) -> Unit = {},
    private val onClearArtworkCache: suspend () -> Unit = {}
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var hasAttemptedColdStartResume = false
    private var userStoppedManually = false
    private var lastPlaybackContext: PlaybackContext = PlaybackContext.Recent
    private var lastRegisteredCatalogStations: List<Station> = emptyList()
    private var lastRegisteredRecentStations: List<Station> = emptyList()
    private val settingsMutex = Mutex()
    private var autoPlaySeq = 0L
    private var fetchArtworkSeq = 0L
    private var pendingAutoPlayOnOpen: Boolean? = null
    private var pendingFetchArtwork: Boolean? = null

    init {
        viewModelScope.launch {
            repository.loadInitial()
        }

        viewModelScope.launch {
            combine(
                repository.state,
                recentStore.state,
                playbackGateway.playbackState,
                settingsStore.settings
            ) { catalogState, recentState, playback, settings ->
                CombinedMainData(catalogState, recentState, playback, settings)
            }.collect { (catalogState, recentState, playback, settings) ->
                lastPlaybackContext = recentState.lastContext
                val catalog = (catalogState as? CatalogState.Ready)?.catalog ?: StationCatalog.EMPTY
                if (catalog.uniqueStations.isNotEmpty() &&
                    catalog.uniqueStations != lastRegisteredCatalogStations
                ) {
                    lastRegisteredCatalogStations = catalog.uniqueStations
                    onRegisterStations(catalog.uniqueStations)
                }
                if (recentState.recentStations.isNotEmpty() &&
                    recentState.recentStations != lastRegisteredRecentStations
                ) {
                    lastRegisteredRecentStations = recentState.recentStations
                    onRegisterStations(recentState.recentStations)
                }
                _uiState.update { current ->
                    val effectiveAutoPlay = pendingAutoPlayOnOpen ?: settings.autoPlayOnOpen
                    val effectiveFetchArtwork = pendingFetchArtwork ?: settings.fetchArtwork
                    val results = if (current.isSearchOpen && current.searchQuery.isNotBlank()) {
                        searchEngine.search(catalog, current.searchQuery)
                    } else {
                        emptyList()
                    }
                    val resolvedActive = enrichStation(
                        station = playback.activeStation ?: recentState.lastPlayed,
                        catalog = catalog,
                        recentStations = recentState.recentStations
                    )
                    current.copy(
                        catalogState = catalogState,
                        recentStations = recentState.recentStations,
                        searchResults = results,
                        isStationInfoOpen = current.isStationInfoOpen && resolvedActive != null,
                        autoPlayOnOpen = effectiveAutoPlay,
                        fetchArtwork = effectiveFetchArtwork,
                        playback = playback.copy(
                            activeStation = resolvedActive,
                            artworkUri = if (effectiveFetchArtwork) playback.artworkUri else null
                        )
                    )
                }

                if (!hasAttemptedColdStartResume) {
                    hasAttemptedColdStartResume = true
                    val effectiveAutoPlay = pendingAutoPlayOnOpen ?: settings.autoPlayOnOpen
                    val lastPlayed = recentState.lastPlayed
                    val alreadyActive = playback.isPlaying || playback.isConnecting
                    if (!_uiState.value.isSettingsOpen &&
                        effectiveAutoPlay &&
                        lastPlayed != null &&
                        !alreadyActive &&
                        !userStoppedManually
                    ) {
                        playbackGateway.playStation(lastPlayed, recentState.lastContext)
                    }
                }
            }
        }
    }

    fun onSelectStation(station: Station, context: PlaybackContext) {
        userStoppedManually = false
        hasAttemptedColdStartResume = true
        playbackGateway.playStation(station, context)
    }

    fun onTogglePlayStop() {
        val currentPlayback = _uiState.value.playback
        if (currentPlayback.isPlaying || currentPlayback.isConnecting) {
            userStoppedManually = true
            playbackGateway.stop()
        } else {
            userStoppedManually = false
            val station = currentPlayback.activeStation ?: _uiState.value.recentStations.firstOrNull()
            if (station != null) {
                playbackGateway.togglePlayStop()
                if (!playbackGateway.playbackState.value.isPlaying &&
                    !playbackGateway.playbackState.value.isConnecting
                ) {
                    playbackGateway.playStation(station, lastPlaybackContext)
                }
            }
        }
    }

    fun onSkipNext() {
        userStoppedManually = false
        playbackGateway.skipNext()
    }

    fun onSkipPrevious() {
        userStoppedManually = false
        playbackGateway.skipPrevious()
    }

    fun onSelectGenre(genreId: String) {
        _uiState.update { it.copy(selectedGenreId = genreId) }
    }

    fun onToggleShowAllRecent() {
        _uiState.update { it.copy(showAllRecent = !it.showAllRecent) }
    }

    fun onOpenSearch() {
        _uiState.update { it.copy(isSearchOpen = true) }
    }

    fun onSearchQueryChanged(query: String) {
        val catalog = repository.currentCatalogOrNull() ?: StationCatalog.EMPTY
        val results = if (query.isBlank()) emptyList() else searchEngine.search(catalog, query)
        _uiState.update {
            it.copy(
                searchQuery = query,
                searchResults = results
            )
        }
    }

    fun onClearSearch() {
        _uiState.update { it.copy(searchQuery = "", searchResults = emptyList()) }
    }

    fun onOpenStationInfo() {
        _uiState.update { current ->
            if (current.playback.activeStation != null) {
                current.copy(isStationInfoOpen = true, isAboutOpen = false)
            } else {
                current
            }
        }
    }

    fun onDismissStationInfo() {
        _uiState.update { it.copy(isStationInfoOpen = false) }
    }

    fun onOpenSettings() {
        hasAttemptedColdStartResume = true
        _uiState.update {
            it.copy(
                isSettingsOpen = true,
                isStationInfoOpen = false,
                isAboutOpen = false,
                isSearchOpen = false,
                searchQuery = "",
                searchResults = emptyList()
            )
        }
    }

    fun onCloseSettings() {
        _uiState.update { it.copy(isSettingsOpen = false, isAboutOpen = false) }
    }

    fun onSetAutoPlayOnOpen(enabled: Boolean) {
        val seq = ++autoPlaySeq
        pendingAutoPlayOnOpen = enabled
        _uiState.update { it.copy(autoPlayOnOpen = enabled) }
        viewModelScope.launch {
            settingsMutex.withLock {
                if (autoPlaySeq != seq) return@withLock
                settingsStore.setAutoPlayOnOpen(enabled)
                if (autoPlaySeq == seq) {
                    pendingAutoPlayOnOpen = null
                }
            }
        }
    }

    fun onSetFetchArtwork(enabled: Boolean) {
        val seq = ++fetchArtworkSeq
        pendingFetchArtwork = enabled
        _uiState.update { current ->
            current.copy(
                fetchArtwork = enabled,
                playback = if (enabled) current.playback else current.playback.copy(artworkUri = null)
            )
        }
        viewModelScope.launch {
            settingsMutex.withLock {
                if (fetchArtworkSeq != seq) return@withLock
                settingsStore.setFetchArtwork(enabled)
                if (!enabled && fetchArtworkSeq == seq) {
                    onClearArtworkCache()
                }
                if (fetchArtworkSeq == seq) {
                    pendingFetchArtwork = null
                }
            }
        }
    }

    fun onOpenAbout() {
        _uiState.update { it.copy(isAboutOpen = true, isStationInfoOpen = false) }
    }

    fun onDismissAbout() {
        _uiState.update { it.copy(isAboutOpen = false) }
    }

    fun onNavigateBack(): Boolean {
        val current = _uiState.value
        return when {
            current.isStationInfoOpen -> {
                _uiState.update { it.copy(isStationInfoOpen = false) }
                true
            }
            current.isAboutOpen -> {
                _uiState.update { it.copy(isAboutOpen = false) }
                true
            }
            current.isSettingsOpen -> {
                _uiState.update { it.copy(isSettingsOpen = false) }
                true
            }
            current.isSearchOpen -> {
                _uiState.update {
                    it.copy(isSearchOpen = false, searchQuery = "", searchResults = emptyList())
                }
                true
            }
            current.selectedGenreId != null -> {
                _uiState.update { it.copy(selectedGenreId = null) }
                true
            }
            else -> false
        }
    }

    private fun enrichStation(
        station: Station?,
        catalog: StationCatalog,
        recentStations: List<Station>
    ): Station? {
        if (station == null) return null
        val canonical = catalog.stationsById[station.id]
            ?: recentStations.firstOrNull { it.id == station.id }
            ?: return station
        return station.copy(
            name = canonical.name.ifBlank { station.name },
            description = canonical.description.ifBlank { station.description },
            streamUrl = station.streamUrl.ifBlank { canonical.streamUrl },
            website = canonical.website.ifBlank { station.website },
            genreId = station.genreId.ifBlank { canonical.genreId }
        )
    }

    fun onRetryCatalogLoad() {
        viewModelScope.launch {
            repository.refresh()
        }
    }

    class Factory(
        private val repository: StationRepository,
        private val recentStore: RecentStationsStore,
        private val settingsStore: AppSettingsStore,
        private val searchEngine: StationSearchEngine,
        private val playbackGateway: PlaybackGateway,
        private val onRegisterStations: (Iterable<Station>) -> Unit = {},
        private val onClearArtworkCache: suspend () -> Unit = {}
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(
                repository = repository,
                recentStore = recentStore,
                settingsStore = settingsStore,
                searchEngine = searchEngine,
                playbackGateway = playbackGateway,
                onRegisterStations = onRegisterStations,
                onClearArtworkCache = onClearArtworkCache
            ) as T
    }
}

class MediaControllerPlaybackGateway(
    private val appContext: Context,
    private val isArtworkFetchEnabled: () -> Boolean = { true }
) : PlaybackGateway {

    private val browseTreeBuilder = BrowseTreeBuilder(
        artworkAuthority = "${appContext.packageName}.artwork",
        recentTabTitle = appContext.getString(R.string.tab_recent),
        genresTabTitle = appContext.getString(R.string.tab_genres),
        recentTabIconUri = BrowseTreeBuilder.resourceDrawableUri(appContext, R.drawable.ic_tab_recent),
        genresTabIconUri = BrowseTreeBuilder.resourceDrawableUri(appContext, R.drawable.ic_tab_genres),
        isArtworkFetchEnabled = isArtworkFetchEnabled
    )

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    override val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingPlay: Pair<Station, PlaybackContext>? = null

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncFromPlayer(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            _playbackState.update {
                it.copy(
                    isPlaying = false,
                    isConnecting = false,
                    errorMessage = appContext.getString(R.string.error_stream_failed)
                )
            }
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(
            appContext,
            ComponentName(appContext, RadioknopMediaLibraryService::class.java)
        )
        val future = MediaController.Builder(appContext, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching { future.get() }.onSuccess { mediaController ->
                    controller = mediaController
                    mediaController.addListener(playerListener)
                    syncFromPlayer(mediaController)
                    pendingPlay?.let { (station, context) ->
                        pendingPlay = null
                        if (!mediaController.isPlaying && mediaController.playbackState != Player.STATE_BUFFERING) {
                            dispatchPlay(mediaController, station, context)
                        }
                    }
                }
            },
            ContextCompat.getMainExecutor(appContext)
        )
    }

    fun release() {
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    override fun playStation(station: Station, context: PlaybackContext) {
        _playbackState.update {
            it.copy(
                activeStation = station,
                liveTrackTitle = null,
                artworkUri = null,
                isConnecting = true,
                errorMessage = null
            )
        }
        val activeController = controller
        if (activeController != null) {
            dispatchPlay(activeController, station, context)
        } else {
            pendingPlay = station to context
        }
    }

    override fun togglePlayStop() {
        val activeController = controller ?: return
        if (activeController.isPlaying || activeController.playbackState == Player.STATE_BUFFERING) {
            activeController.pause()
        } else if (activeController.currentMediaItem != null) {
            _playbackState.update { it.copy(errorMessage = null, isConnecting = true) }
            activeController.prepare()
            activeController.play()
        }
    }

    override fun stop() {
        pendingPlay = null
        controller?.pause()
        _playbackState.update { it.copy(isPlaying = false, isConnecting = false) }
    }

    override fun skipNext() {
        controller?.seekToNext()
    }

    override fun skipPrevious() {
        controller?.seekToPrevious()
    }

    private fun dispatchPlay(
        mediaController: MediaController,
        station: Station,
        context: PlaybackContext
    ) {
        val contextGenreId = (context as? PlaybackContext.GenreContext)?.genreId
        val item = browseTreeBuilder.buildPlayableStationItem(station, contextGenreId = contextGenreId)
        mediaController.setMediaItem(item)
        mediaController.prepare()
        mediaController.play()
    }

    private fun syncFromPlayer(player: Player) {
        val currentItem = player.currentMediaItem
        val prevStation = _playbackState.value.activeStation
        val parsedStation = currentItem?.let { itemToStation(it) }
        val station = if (parsedStation != null &&
            parsedStation.website.isBlank() &&
            prevStation?.id == parsedStation.id &&
            prevStation.website.isNotBlank()
        ) {
            parsedStation.copy(website = prevStation.website)
        } else {
            parsedStation ?: prevStation
        }
        val meta = player.mediaMetadata
        val subtitle = extractLiveTrackTitle(station, meta)
        val isConnecting = player.playbackState == Player.STATE_BUFFERING && player.playWhenReady
        val isPlaying = player.isPlaying || (player.playbackState == Player.STATE_READY && player.playWhenReady)
        val clearError = isPlaying || isConnecting

        _playbackState.update { prev ->
            prev.copy(
                activeStation = station,
                liveTrackTitle = subtitle,
                artworkUri = meta.artworkUri,
                isPlaying = isPlaying,
                isConnecting = isConnecting,
                errorMessage = if (clearError) null else prev.errorMessage
            )
        }
    }

    private fun extractLiveTrackTitle(station: Station?, meta: MediaMetadata): String? {
        val candidate = meta.subtitle?.toString()?.trim()
            ?: meta.artist?.toString()?.trim()
            ?: return null
        if (candidate.isEmpty()) return null
        if (station != null && (candidate == station.name || candidate == station.description)) {
            return null
        }
        return candidate
    }

    private fun itemToStation(item: MediaItem): Station? {
        val extras = item.mediaMetadata.extras
        val name = item.mediaMetadata.station?.toString()
            ?: item.mediaMetadata.title?.toString()
            ?: return null
        val url = item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
            ?: extras?.getString(BrowseTreeBuilder.EXTRA_STATION_URL)
            ?: return null
        val id = extras?.getString(BrowseTreeBuilder.EXTRA_STATION_ID)
            ?: BrowseIds.parseStationId(item.mediaId)
            ?: stationIdFromUrl(url)
        val genreId = extras?.getString(BrowseTreeBuilder.EXTRA_STATION_GENRE_ID).orEmpty()
        val website = extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE).orEmpty()
        val description = item.mediaMetadata.subtitle?.toString().orEmpty()
        return Station(
            id = id,
            name = name,
            description = description,
            streamUrl = url,
            website = website,
            genreId = genreId
        )
    }
}
