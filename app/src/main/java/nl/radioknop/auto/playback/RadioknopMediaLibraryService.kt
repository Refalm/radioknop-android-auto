package nl.radioknop.auto.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import nl.radioknop.auto.RadioknopApplication
import nl.radioknop.auto.R
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.RecentHistory
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.domain.StationSearchEngine

@OptIn(UnstableApi::class)
class RadioknopLibraryCallback(
    private val repository: StationRepository,
    private val recentStore: RecentStationsStore,
    private val searchEngine: StationSearchEngine,
    private val browseTreeBuilder: BrowseTreeBuilder,
    private val scope: CoroutineScope
) : MediaLibraryService.MediaLibrarySession.Callback {

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): MediaSession.ConnectionResult {
        val defaultResult = super.onConnect(session, controller)
        val sessionCommands = defaultResult.availableSessionCommands
            .buildUpon()
            .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_SEARCH))
            .add(SessionCommand(SessionCommand.COMMAND_CODE_LIBRARY_GET_SEARCH_RESULT))
            .build()
        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommands)
            .setAvailablePlayerCommands(defaultResult.availablePlayerCommands)
            .build()
    }

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val isRecent = params?.isRecent == true
        val rootItem = browseTreeBuilder.buildRootItem(isRecentRequest = isRecent)
        val libraryParams = MediaLibraryService.LibraryParams.Builder()
            .setExtras(browseTreeBuilder.buildRootHintsExtras())
            .build()
        return Futures.immediateFuture(LibraryResult.ofItem(rootItem, libraryParams))
    }

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val items: List<MediaItem> = when (parentId) {
            BrowseIds.ROOT -> {
                val hasRecent = recentStore.currentState().recentStations.isNotEmpty()
                browseTreeBuilder.buildRootChildren(hasRecent = hasRecent)
            }
            BrowseIds.RECENT_ROOT -> {
                val last = recentStore.currentState().lastPlayed
                if (last != null) {
                    listOf(browseTreeBuilder.buildPlayableStationItem(last))
                } else {
                    emptyList()
                }
            }
            BrowseIds.TAB_RECENT -> {
                val recent = recentStore.currentState().recentStations
                browseTreeBuilder.buildRecentChildren(recent)
            }
            BrowseIds.TAB_GENRES -> {
                val catalog = ensureCatalogLoaded()
                browseTreeBuilder.buildGenreListChildren(catalog)
            }
            else -> {
                val genreId = BrowseIds.parseGenreId(parentId)
                if (genreId != null) {
                    val catalog = ensureCatalogLoaded()
                    val genre = catalog.genreById(genreId)
                    if (genre != null) {
                        browseTreeBuilder.buildGenreStationChildren(genre)
                    } else {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
            }
        }
        LibraryResult.ofItemList(paginate(items, page, pageSize), params)
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String
    ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
        val stationId = BrowseIds.parseStationId(mediaId)
            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        val station = resolveStationById(stationId)
            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        LibraryResult.ofItem(browseTreeBuilder.buildPlayableStationItem(station), null)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>
    ): ListenableFuture<MutableList<MediaItem>> = scope.future {
        resolveAndRecordItems(mediaItems).toMutableList()
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val resolved = resolveAndRecordItems(mediaItems)
        val safeStartIndex = if (resolved.isEmpty()) 0 else startIndex.coerceIn(0, resolved.lastIndex)
        MediaSession.MediaItemsWithStartPosition(resolved, safeStartIndex, startPositionMs)
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val state = recentStore.currentState()
        val last = state.lastPlayed
            ?: return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L)
        val contextGenreId = (state.lastContext as? PlaybackContext.GenreContext)?.genreId
        val item = browseTreeBuilder.buildPlayableStationItem(last, contextGenreId = contextGenreId)
        MediaSession.MediaItemsWithStartPosition(listOf(item), 0, 0L)
    }

    override fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<Void>> = scope.future {
        val catalog = ensureCatalogLoaded()
        val matches = searchEngine.search(catalog, query)
        session.notifySearchResultChanged(browser, query, matches.size, params)
        LibraryResult.ofVoid(params)
    }

    override fun onGetSearchResult(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
        val catalog = ensureCatalogLoaded()
        val matches = searchEngine.search(catalog, query)
            .map { browseTreeBuilder.buildPlayableStationItem(it) }
        LibraryResult.ofItemList(paginate(matches, page, pageSize), params)
    }

    private suspend fun resolveAndRecordItems(items: List<MediaItem>): List<MediaItem> {
        val resolved = mutableListOf<MediaItem>()
        for (item in items) {
            val searchQuery = item.requestMetadata.searchQuery?.trim()
            if (!searchQuery.isNullOrEmpty()) {
                val catalog = ensureCatalogLoaded()
                val matched = searchEngine.resolveVoiceQuery(catalog, searchQuery)
                if (matched != null) {
                    recentStore.recordPlayed(matched, PlaybackContext.Recent)
                    resolved.add(browseTreeBuilder.buildPlayableStationItem(matched))
                }
                continue
            }

            val contextGenreId = item.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_CONTEXT_GENRE_ID)
            val context = if (contextGenreId != null) {
                PlaybackContext.GenreContext(contextGenreId)
            } else {
                PlaybackContext.Recent
            }

            val stationId = BrowseIds.parseStationId(item.mediaId)
                ?: item.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_ID)
            val station = stationId?.let { resolveStationById(it) } ?: extractStationFromItem(item)

            if (station != null) {
                recentStore.recordPlayed(station, context)
                resolved.add(browseTreeBuilder.buildPlayableStationItem(station, contextGenreId = contextGenreId))
            } else if (item.localConfiguration != null) {
                resolved.add(item)
            }
        }
        return resolved
    }

    private suspend fun resolveStationById(stationId: String): Station? {
        repository.currentCatalogOrNull()?.stationsById?.get(stationId)?.let { return it }
        recentStore.currentState().recentStations.firstOrNull { it.id == stationId }?.let { return it }
        val loaded = ensureCatalogLoaded()
        return loaded.stationsById[stationId]
    }

    private fun extractStationFromItem(item: MediaItem): Station? {
        val extras = item.mediaMetadata.extras
        val url = item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
            ?: extras?.getString(BrowseTreeBuilder.EXTRA_STATION_URL)
            ?: return null
        val name = item.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val id = extras?.getString(BrowseTreeBuilder.EXTRA_STATION_ID)
            ?: BrowseIds.parseStationId(item.mediaId)
            ?: nl.radioknop.auto.domain.stationIdFromUrl(url)
        val genreId = extras?.getString(BrowseTreeBuilder.EXTRA_STATION_GENRE_ID).orEmpty()
        val description = item.mediaMetadata.subtitle?.toString().orEmpty()
        return Station(
            id = id,
            name = name,
            description = description,
            streamUrl = url,
            website = "",
            genreId = genreId
        )
    }

    private suspend fun ensureCatalogLoaded(): StationCatalog {
        repository.currentCatalogOrNull()?.let { return it }
        repository.loadInitial()
        return repository.currentCatalogOrNull() ?: StationCatalog.EMPTY
    }

    private fun paginate(items: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        if (page < 0 || pageSize <= 0 || items.isEmpty()) return ImmutableList.of()
        val fromIndex = page * pageSize
        if (fromIndex >= items.size) return ImmutableList.of()
        val toIndex = minOf(fromIndex + pageSize, items.size)
        return ImmutableList.copyOf(items.subList(fromIndex, toIndex))
    }
}

@OptIn(UnstableApi::class)
class RadioknopMediaLibraryService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reconnectBackoff = ReconnectBackoff()

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var reconnectJob: Job? = null
    private lateinit var browseTreeBuilder: BrowseTreeBuilder

    override fun onCreate() {
        super.onCreate()
        val container = (application as RadioknopApplication).container
        browseTreeBuilder = BrowseTreeBuilder(
            artworkAuthority = "${packageName}.artwork",
            recentTabTitle = getString(R.string.tab_recent),
            genresTabTitle = getString(R.string.tab_genres)
        )

        val exoPlayer = LiveRadioPlayerFactory.createExoPlayer(this)
        val forwardingPlayer = StopOnPauseForwardingPlayer(exoPlayer) { offset ->
            skipStation(offset)
        }

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    reconnectBackoff.reset()
                    reconnectJob?.cancel()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (isRecoverableNetworkError(error.errorCode)) {
                    val delayMs = reconnectBackoff.nextDelayOrNull() ?: return
                    reconnectJob?.cancel()
                    reconnectJob = serviceScope.launch {
                        delay(delayMs)
                        if (exoPlayer.currentMediaItem != null) {
                            exoPlayer.prepare()
                            exoPlayer.play()
                        }
                    }
                }
            }
        })

        val callback = RadioknopLibraryCallback(
            repository = container.stationRepository,
            recentStore = container.recentStationsStore,
            searchEngine = container.searchEngine,
            browseTreeBuilder = browseTreeBuilder,
            scope = serviceScope
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, forwardingPlayer, callback).build()

        // Warm catalog from disk cache immediately on service startup
        serviceScope.launch {
            container.stationRepository.loadInitial()
        }

        // Keep Android Auto's Recent tab synchronized whenever playback history changes
        serviceScope.launch {
            container.recentStationsStore.state
                .map { it.recentStations.size }
                .distinctUntilChanged()
                .collect { count ->
                    mediaLibrarySession?.notifyChildrenChanged(BrowseIds.ROOT, if (count > 0) 2 else 1, null)
                    mediaLibrarySession?.notifyChildrenChanged(BrowseIds.TAB_RECENT, count, null)
                }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onDestroy() {
        reconnectJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun skipStation(offset: Int) {
        val session = mediaLibrarySession ?: return
        val container = (application as RadioknopApplication).container
        serviceScope.launch {
            val recentState = container.recentStationsStore.currentState()
            val currentItem = session.player.currentMediaItem
            val currentId = currentItem?.mediaId?.let { BrowseIds.parseStationId(it) }
                ?: recentState.lastPlayed?.id
                ?: return@launch
            val catalog = container.stationRepository.currentCatalogOrNull() ?: StationCatalog.EMPTY
            val nextStation = RecentHistory.adjacentStation(
                currentStationId = currentId,
                context = recentState.lastContext,
                recent = recentState.recentStations,
                catalog = catalog,
                offset = offset
            ) ?: return@launch

            val contextGenreId = (recentState.lastContext as? PlaybackContext.GenreContext)?.genreId
            container.recentStationsStore.recordPlayed(nextStation, recentState.lastContext)
            val nextItem = browseTreeBuilder.buildPlayableStationItem(nextStation, contextGenreId = contextGenreId)
            session.player.setMediaItem(nextItem)
            session.player.prepare()
            session.player.play()
        }
    }

    private fun isRecoverableNetworkError(errorCode: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
}
