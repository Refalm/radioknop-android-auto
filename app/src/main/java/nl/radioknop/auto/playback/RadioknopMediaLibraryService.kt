package nl.radioknop.auto.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import nl.radioknop.auto.MainActivity
import nl.radioknop.auto.RadioknopApplication
import nl.radioknop.auto.R
import nl.radioknop.auto.artwork.FaviconHostRegistry
import nl.radioknop.auto.data.CatalogState
import nl.radioknop.auto.data.RecentStationsStore
import nl.radioknop.auto.data.StationRepository
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.RecentHistory
import nl.radioknop.auto.domain.RecentSkipStepper
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import nl.radioknop.auto.domain.StationSearchEngine

@OptIn(UnstableApi::class)
class RadioknopLibraryCallback(
    private val repository: StationRepository,
    private val recentStore: RecentStationsStore,
    private val searchEngine: StationSearchEngine,
    private val browseTreeBuilder: BrowseTreeBuilder,
    private val scope: CoroutineScope,
    private val faviconHostRegistry: FaviconHostRegistry = FaviconHostRegistry(),
    private val onManualSelection: () -> Unit = {}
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
            .setRecent(isRecent)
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
                    faviconHostRegistry.registerStations(listOf(last))
                    listOf(browseTreeBuilder.buildPlayableStationItem(last))
                } else {
                    emptyList()
                }
            }
            BrowseIds.TAB_RECENT -> {
                val recent = recentStore.currentState().recentStations
                faviconHostRegistry.registerStations(recent)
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
        val item: MediaItem? = when (mediaId) {
            BrowseIds.ROOT -> browseTreeBuilder.buildRootItem(isRecentRequest = false)
            BrowseIds.RECENT_ROOT -> browseTreeBuilder.buildRootItem(isRecentRequest = true)
            BrowseIds.TAB_RECENT -> browseTreeBuilder.buildRecentTabItem()
            BrowseIds.TAB_GENRES -> browseTreeBuilder.buildGenresTabItem()
            else -> {
                val genreId = BrowseIds.parseGenreId(mediaId)
                if (genreId != null) {
                    ensureCatalogLoaded().genreById(genreId)?.let { browseTreeBuilder.buildGenreItem(it) }
                } else {
                    BrowseIds.parseStationId(mediaId)
                        ?.let { resolveStationById(it) }
                        ?.let { browseTreeBuilder.buildPlayableStationItem(it) }
                }
            }
        }
        if (item != null) {
            LibraryResult.ofItem(item, null)
        } else {
            LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }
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
        if (resolved.isEmpty()) {
            return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, startPositionMs)
        }
        val safeStartIndex = startIndex.coerceIn(0, resolved.lastIndex)
        if (resolved.size == 1) {
            val recentStations = recentStore.currentState().recentStations
            faviconHostRegistry.registerStations(recentStations)
            val queueItems = buildRecentQueueItems(
                activeItem = resolved[0],
                recentStations = recentStations,
                browseTreeBuilder = browseTreeBuilder
            )
            return@future MediaSession.MediaItemsWithStartPosition(queueItems, 0, startPositionMs)
        }
        MediaSession.MediaItemsWithStartPosition(resolved, safeStartIndex, startPositionMs)
    }

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
        val state = recentStore.currentState()
        val last = state.lastPlayed
            ?: return@future MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L)
        faviconHostRegistry.registerStations(listOf(last))
        faviconHostRegistry.registerStations(state.recentStations)
        val contextGenreId = (state.lastContext as? PlaybackContext.GenreContext)?.genreId
        val activeItem = browseTreeBuilder.buildPlayableStationItem(last, contextGenreId = contextGenreId)
        val queueItems = buildRecentQueueItems(
            activeItem = activeItem,
            recentStations = state.recentStations,
            browseTreeBuilder = browseTreeBuilder
        )
        MediaSession.MediaItemsWithStartPosition(queueItems, 0, 0L)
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
            val rawSearchQuery = item.requestMetadata.searchQuery
            if (rawSearchQuery != null) {
                val query = rawSearchQuery.trim()
                val matched = if (query.isEmpty()) {
                    // Generic "Play music on RADIOKNOP": resume last played or fall back to first station
                    recentStore.currentState().lastPlayed
                        ?: ensureCatalogLoaded().uniqueStations.firstOrNull()
                } else {
                    searchEngine.resolveVoiceQuery(ensureCatalogLoaded(), query)
                }
                if (matched == null) {
                    throw IllegalArgumentException("No station found for voice query: $query")
                }
                onManualSelection()
                faviconHostRegistry.registerStations(listOf(matched))
                recentStore.recordPlayed(matched, PlaybackContext.Recent)
                resolved.add(browseTreeBuilder.buildPlayableStationItem(matched))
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
                onManualSelection()
                faviconHostRegistry.registerStations(listOf(station))
                recentStore.recordPlayed(station, context)
                resolved.add(browseTreeBuilder.buildPlayableStationItem(station, contextGenreId = contextGenreId))
            } else if (item.localConfiguration != null) {
                onManualSelection()
                resolved.add(item)
            }
        }
        return resolved
    }

    private suspend fun resolveStationById(stationId: String): Station? {
        repository.currentCatalogOrNull()?.stationsById?.get(stationId)?.let { station ->
            faviconHostRegistry.registerStations(listOf(station))
            return station
        }
        recentStore.currentState().recentStations.firstOrNull { it.id == stationId }?.let { station ->
            faviconHostRegistry.registerStations(listOf(station))
            return station
        }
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

    private suspend fun ensureCatalogLoaded(): StationCatalog {
        repository.currentCatalogOrNull()?.let {
            faviconHostRegistry.registerCatalog(it)
            return it
        }
        repository.loadInitial()
        return (repository.currentCatalogOrNull() ?: StationCatalog.EMPTY).also {
            faviconHostRegistry.registerCatalog(it)
        }
    }

    private fun paginate(items: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        if (page < 0 || pageSize <= 0 || items.isEmpty()) return ImmutableList.of()
        val fromIndexLong = page.toLong() * pageSize.toLong()
        if (fromIndexLong >= items.size) return ImmutableList.of()
        val fromIndex = fromIndexLong.toInt()
        val toIndex = minOf(fromIndexLong + pageSize.toLong(), items.size.toLong()).toInt()
        return ImmutableList.copyOf(items.subList(fromIndex, toIndex))
    }
}

@OptIn(UnstableApi::class)
class RadioknopMediaLibraryService : MediaLibraryService() {

    private companion object {
        private const val TAG = "RadioknopMediaService"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recentSkipStepper = RecentSkipStepper()

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private lateinit var reconnectController: ReconnectController
    private lateinit var browseTreeBuilder: BrowseTreeBuilder
    private lateinit var trackArtworkCoordinator: TrackArtworkCoordinator

    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(SilentMediaNotificationProvider(this))
        val container = (application as RadioknopApplication).container
        val artworkAuthority = "${packageName}.artwork"
        container.stationRepository.currentCatalogOrNull()?.let {
            container.faviconHostRegistry.registerCatalog(it)
        }
        browseTreeBuilder = BrowseTreeBuilder(
            artworkAuthority = artworkAuthority,
            recentTabTitle = getString(R.string.tab_recent),
            genresTabTitle = getString(R.string.tab_genres),
            recentTabIconUri = BrowseTreeBuilder.resourceDrawableUri(this, R.drawable.ic_tab_recent),
            genresTabIconUri = BrowseTreeBuilder.resourceDrawableUri(this, R.drawable.ic_tab_genres),
            isArtworkFetchEnabled = container.isArtworkFetchEnabled
        )

        val exoPlayer = LiveRadioPlayerFactory.createExoPlayer(this, container.sharedHttpClient)
        exoPlayer.playlistMetadata = MediaMetadata.Builder()
            .setTitle(getString(R.string.tab_recent))
            .build()
        reconnectController = ReconnectController(
            scope = serviceScope,
            backoff = ReconnectBackoff(
                delaysMs = listOf(1_500L, 3_000L, 6_000L, 15_000L),
                repeatLastDelay = true
            ),
            onReconnect = {
                if (exoPlayer.currentMediaItem != null) {
                    exoPlayer.seekToDefaultPosition(exoPlayer.currentMediaItemIndex)
                    exoPlayer.prepare()
                    exoPlayer.play()
                }
            }
        )
        registerNetworkReconnectCallback()
        val forwardingPlayer = StopOnPauseForwardingPlayer(
            player = exoPlayer,
            connectingSubtitle = getString(R.string.status_connecting),
            onUserPauseOrStop = { reconnectController.cancelAndReset() },
            onSelectQueueItem = { index -> selectQueueItem(index) },
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                if (::trackArtworkCoordinator.isInitialized) {
                    trackArtworkCoordinator.onLiveTrackChanged(stationId, stationName, rawTitle)
                }
            },
            isArtworkFetchEnabled = container.isArtworkFetchEnabled,
            fallbackArtworkUri = ArtworkContentProvider.uriForIcon(artworkAuthority, ArtworkContentProvider.KEY_LOGO),
            resolveEnabledStationArtworkUri = { stationMeta ->
                val website = stationMeta.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE)
                val normalizedHost = website?.let(FaviconHostNormalizer::normalize)
                if (normalizedHost != null) {
                    ArtworkContentProvider.uriForFavicon(artworkAuthority, normalizedHost.hash)
                } else {
                    stationMeta.artworkUri
                }
            },
            onSkipStation = { offset -> skipStation(offset) }
        )
        trackArtworkCoordinator = TrackArtworkCoordinator(
            scope = serviceScope,
            artworkAuthority = artworkAuthority,
            resolveHash = container.trackArtworkRepository::resolveTrackArtworkHash,
            onArtworkChanged = forwardingPlayer::setActiveTrackArtworkUri,
            isFetchEnabled = container.isArtworkFetchEnabled
        )

        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && exoPlayer.playWhenReady) {
                    reconnectController.cancelAndReset()
                } else if (playbackState == Player.STATE_ENDED &&
                    exoPlayer.playWhenReady &&
                    exoPlayer.currentMediaItem != null
                ) {
                    reconnectController.scheduleReconnect()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                reconnectController.cancelAndReset()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady &&
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                    exoPlayer.currentMediaItem != null
                ) {
                    reconnectController.scheduleReconnect()
                } else if (!playWhenReady) {
                    reconnectController.cancelAndReset()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (exoPlayer.playWhenReady && isRecoverableNetworkError(error.errorCode)) {
                    reconnectController.scheduleReconnect()
                }
            }
        })

        val callback = RadioknopLibraryCallback(
            repository = container.stationRepository,
            recentStore = container.recentStationsStore,
            searchEngine = container.searchEngine,
            browseTreeBuilder = browseTreeBuilder,
            scope = serviceScope,
            faviconHostRegistry = container.faviconHostRegistry,
            onManualSelection = {
                recentSkipStepper.reset()
                reconnectController.cancelAndReset()
            }
        )

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaLibrarySession = MediaLibrarySession.Builder(this, forwardingPlayer, callback)
            .setSessionActivity(sessionActivityIntent)
            .build()

        // Warm catalog from disk cache immediately on service startup
        serviceScope.launch {
            container.stationRepository.loadInitial()
            container.stationRepository.currentCatalogOrNull()?.let {
                container.faviconHostRegistry.registerCatalog(it)
            }
        }

        // Keep Android Auto's Genres tab synchronized whenever the station catalog loads or refreshes
        serviceScope.launch {
            var lastGenreIds: List<String>? = null
            container.stationRepository.state
                .mapNotNull { state -> (state as? CatalogState.Ready)?.catalog }
                .collect { catalog ->
                    container.faviconHostRegistry.registerCatalog(catalog)
                    val genreIds = catalog.genres.map { it.id }
                    if (genreIds != lastGenreIds) {
                        lastGenreIds = genreIds
                        mediaLibrarySession?.notifyChildrenChanged(BrowseIds.TAB_GENRES, genreIds.size, null)
                    }
                }
        }

        // Keep Android Auto's ROOT & Recent tabs synchronized using a single DataStore subscription
        serviceScope.launch {
            var lastHasRecent: Boolean? = null
            var lastRecentIds: List<String>? = null
            container.recentStationsStore.state.collect { state ->
                container.faviconHostRegistry.registerStations(state.recentStations)
                state.lastPlayed?.let { container.faviconHostRegistry.registerStations(listOf(it)) }
                val hasRecent = state.recentStations.isNotEmpty()
                if (hasRecent != lastHasRecent) {
                    lastHasRecent = hasRecent
                    mediaLibrarySession?.notifyChildrenChanged(BrowseIds.ROOT, if (hasRecent) 2 else 1, null)
                }
                val ids = state.recentStations.map(Station::id)
                if (ids != lastRecentIds) {
                    lastRecentIds = ids
                    mediaLibrarySession?.notifyChildrenChanged(BrowseIds.TAB_RECENT, ids.size, null)
                }
            }
        }

        // React to artwork privacy setting toggles across Android Auto and media notification
        serviceScope.launch {
            var previousFetchArtwork: Boolean? = null
            container.appSettingsStore.settings
                .map { it.fetchArtwork }
                .distinctUntilChanged()
                .collect { fetchArtwork ->
                    val changed = previousFetchArtwork != null && previousFetchArtwork != fetchArtwork
                    previousFetchArtwork = fetchArtwork
                    if (changed) {
                        trackArtworkCoordinator.onFetchEnabledChanged(fetchArtwork)
                        forwardingPlayer.refreshMetadata()
                        val recentCount = container.recentStationsStore.currentState().recentStations.size
                        mediaLibrarySession?.notifyChildrenChanged(BrowseIds.TAB_RECENT, recentCount, null)
                        container.stationRepository.currentCatalogOrNull()?.genres?.forEach { genre ->
                            mediaLibrarySession?.notifyChildrenChanged(
                                BrowseIds.genreId(genre.id),
                                genre.stations.size,
                                null
                            )
                        }
                    }
                }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession?.player
        if (player == null || !player.playWhenReady || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        unregisterNetworkReconnectCallback()
        if (::reconnectController.isInitialized) {
            reconnectController.cancelAndReset()
        }
        if (::trackArtworkCoordinator.isInitialized) {
            trackArtworkCoordinator.clear()
        }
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
            val nextStation = when (val context = recentState.lastContext) {
                PlaybackContext.Recent -> recentSkipStepper.step(
                    currentStationId = currentId,
                    liveRecent = recentState.recentStations,
                    offset = offset
                )
                is PlaybackContext.GenreContext -> {
                    recentSkipStepper.reset()
                    RecentHistory.adjacentStation(
                        currentStationId = currentId,
                        context = context,
                        recent = recentState.recentStations,
                        catalog = catalog,
                        offset = offset
                    )
                }
            } ?: return@launch

            reconnectController.cancelAndReset()
            val contextGenreId = (recentState.lastContext as? PlaybackContext.GenreContext)?.genreId
            container.faviconHostRegistry.registerStations(listOf(nextStation))
            container.recentStationsStore.recordPlayed(nextStation, recentState.lastContext)
            val updatedRecent = container.recentStationsStore.currentState().recentStations
            val nextItem = browseTreeBuilder.buildPlayableStationItem(nextStation, contextGenreId = contextGenreId)
            val queueItems = buildRecentQueueItems(
                activeItem = nextItem,
                recentStations = updatedRecent,
                browseTreeBuilder = browseTreeBuilder
            )
            session.player.setMediaItems(queueItems, /* startIndex = */ 0, /* startPositionMs = */ 0L)
            session.player.prepare()
            session.player.play()
        }
    }

    private fun selectQueueItem(mediaItemIndex: Int) {
        val session = mediaLibrarySession ?: return
        val player = session.player
        if (mediaItemIndex < 0 || mediaItemIndex >= player.mediaItemCount) return
        if (mediaItemIndex == player.currentMediaItemIndex &&
            player.playWhenReady &&
            player.playbackState != Player.STATE_IDLE
        ) {
            return
        }
        val targetItem = player.getMediaItemAt(mediaItemIndex)
        val targetStationId = BrowseIds.parseStationId(targetItem.mediaId)
            ?: targetItem.mediaMetadata.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_ID)
            ?: return
        val container = (application as RadioknopApplication).container
        serviceScope.launch {
            val recentState = container.recentStationsStore.currentState()
            val station = recentState.recentStations.firstOrNull { it.id == targetStationId }
                ?: container.stationRepository.currentCatalogOrNull()?.stationsById?.get(targetStationId)
                ?: return@launch

            recentSkipStepper.reset()
            reconnectController.cancelAndReset()
            container.faviconHostRegistry.registerStations(listOf(station))
            container.recentStationsStore.recordPlayed(station, PlaybackContext.Recent)
            val updatedRecent = container.recentStationsStore.currentState().recentStations
            val activeItem = browseTreeBuilder.buildPlayableStationItem(station)
            val queueItems = buildRecentQueueItems(
                activeItem = activeItem,
                recentStations = updatedRecent,
                browseTreeBuilder = browseTreeBuilder
            )
            player.setMediaItems(queueItems, /* startIndex = */ 0, /* startPositionMs = */ 0L)
            player.prepare()
            player.play()
        }
    }

    private fun registerNetworkReconnectCallback() {
        val connectivityManager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                serviceScope.launch {
                    reconnectController.reconnectNowIfPending()
                }
            }
        }
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to register network reconnect callback", e)
        }
    }

    private fun unregisterNetworkReconnectCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        val connectivityManager = getSystemService(ConnectivityManager::class.java) ?: return
        try {
            connectivityManager.unregisterNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to unregister network reconnect callback", e)
        }
    }

    private fun isRecoverableNetworkError(errorCode: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
}

internal fun buildRecentQueueItems(
    activeItem: MediaItem,
    recentStations: List<Station>,
    browseTreeBuilder: BrowseTreeBuilder
): List<MediaItem> = buildList(recentStations.size + 1) {
    add(activeItem)
    for (station in recentStations) {
        if (BrowseIds.stationId(station.id) != activeItem.mediaId) {
            add(browseTreeBuilder.buildPlayableStationItem(station))
        }
    }
}
