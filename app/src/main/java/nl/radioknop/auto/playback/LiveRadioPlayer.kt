package nl.radioknop.auto.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nl.radioknop.auto.BuildConfig
import okhttp3.OkHttpClient
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object LiveRadioPlayerFactory {

    fun createLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 2_500,
            /* maxBufferMs = */ 15_000,
            /* bufferForPlaybackMs = */ 1_000,
            /* bufferForPlaybackAfterRebufferMs = */ 1_500
        )
        .build()

    fun createStreamHttpClient(baseClient: OkHttpClient = OkHttpClient()): OkHttpClient =
        baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

    fun createExoPlayer(
        context: Context,
        baseHttpClient: OkHttpClient = OkHttpClient()
    ): ExoPlayer {
        val streamHttpClient = createStreamHttpClient(baseHttpClient)

        val dataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent("RADIOKNOP_AndroidAuto/${BuildConfig.VERSION_NAME}")

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setLoadControl(createLoadControl())
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setPauseAtEndOfMediaItems(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }
}

class ReconnectBackoff(
    private val delaysMs: List<Long> = listOf(1_500L, 3_000L, 6_000L),
    private val repeatLastDelay: Boolean = false
) {
    private var attemptIndex = 0

    fun nextDelayOrNull(): Long? {
        if (delaysMs.isEmpty()) return null
        if (attemptIndex >= delaysMs.size) {
            return if (repeatLastDelay) delaysMs.last() else null
        }
        return delaysMs[attemptIndex++]
    }

    fun reset() {
        attemptIndex = 0
    }
}

class ReconnectController(
    private val scope: CoroutineScope,
    private val backoff: ReconnectBackoff = ReconnectBackoff(),
    private val onReconnect: () -> Unit
) {
    private var pendingJob: Job? = null

    fun scheduleReconnect() {
        val delayMs = backoff.nextDelayOrNull() ?: return
        pendingJob?.cancel()
        pendingJob = scope.launch {
            delay(delayMs)
            pendingJob = null
            onReconnect()
        }
    }

    fun reconnectNowIfPending() {
        val active = pendingJob?.isActive == true
        if (!active) return
        pendingJob?.cancel()
        pendingJob = null
        backoff.reset()
        onReconnect()
    }

    fun cancelAndReset() {
        pendingJob?.cancel()
        pendingJob = null
        backoff.reset()
    }
}

@OptIn(UnstableApi::class)
class StopOnPauseForwardingPlayer(
    player: Player,
    private val connectingSubtitle: String? = null,
    private val onUserPauseOrStop: () -> Unit = {},
    private val onSelectQueueItem: ((mediaItemIndex: Int) -> Unit)? = null,
    private val onLiveTrackChanged: (stationId: String?, stationName: String?, rawTitle: String?) -> Unit = { _, _, _ -> },
    private val isArtworkFetchEnabled: () -> Boolean = { true },
    private val fallbackArtworkUri: Uri? = null,
    private val resolveEnabledStationArtworkUri: (MediaMetadata) -> Uri? = { it.artworkUri },
    private val onSkipStation: (offset: Int) -> Unit
) : ForwardingPlayer(player) {

    private var pausedFromLive = false
    private var connectingAfterError = false
    private var liveStreamTitle: String? = null
    private var fallbackStreamTitle: String? = null
    private var activeTrackArtworkUri: Uri? = null
    private val wrappedListeners = IdentityHashMap<Player.Listener, Player.Listener>()

    private val streamMetadataListener = object : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            when (val result = StreamMetadataExtractor.extract(metadata, currentStationName())) {
                is StreamMetadataResult.Title -> {
                    if (connectingAfterError || !player.playWhenReady) return
                    updateLiveStreamTitle(result.text)
                }
                StreamMetadataResult.Cleared -> updateLiveStreamTitle(null)
                StreamMetadataResult.NoChange -> Unit
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            if (liveStreamTitle == null && !connectingAfterError && player.playWhenReady) {
                val fallbackTitle = StreamMetadataExtractor.sanitizeStreamTitle(
                    mediaMetadata.title?.toString(),
                    currentStationName()
                )
                val titleChanged = fallbackStreamTitle != fallbackTitle
                val clearedTrackArtwork = fallbackTitle == null && activeTrackArtworkUri != null
                if (titleChanged || clearedTrackArtwork) {
                    val hadTrackArtwork = activeTrackArtworkUri != null
                    fallbackStreamTitle = fallbackTitle
                    if (hadTrackArtwork) {
                        activeTrackArtworkUri = null
                        notifyListenersMetadataChanged()
                    }
                    onLiveTrackChanged(currentStationId(), currentStationName(), fallbackTitle)
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if ((playbackState == STATE_IDLE && player.playerError != null && player.playWhenReady) ||
                (playbackState == STATE_ENDED && player.playWhenReady)
            ) {
                enterConnectingState(force = true)
            } else if (playbackState == STATE_BUFFERING || (playbackState == STATE_READY && player.playWhenReady)) {
                pausedFromLive = false
                if (connectingAfterError && player.playerError == null) {
                    connectingAfterError = false
                    notifyListenersMetadataChanged()
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) {
                if (reason == PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    enterConnectingState(force = true)
                } else if (clearLiveTrackState()) {
                    notifyListenersMetadataChanged()
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            enterConnectingState(force = false)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (clearLiveTrackState()) {
                notifyListenersMetadataChanged()
            }
        }
    }

    init {
        player.addListener(streamMetadataListener)
    }

    override fun addListener(listener: Player.Listener) {
        val wrapper = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                listener.onEvents(this@StopOnPauseForwardingPlayer, events)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                listener.onPlaybackStateChanged(mapPlaybackState(playbackState))
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && currentMediaItem != null) {
                    enterConnectingState(force = true)
                    listener.onPlaybackStateChanged(STATE_BUFFERING)
                    return
                }
                listener.onPlayWhenReadyChanged(playWhenReady, reason)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener.onIsPlayingChanged(isPlaying)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener.onMediaItemTransition(mediaItem, reason)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                listener.onMediaMetadataChanged(transformMediaMetadata(mediaMetadata))
            }

            override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
                listener.onPlaylistMetadataChanged(mediaMetadata)
            }

            override fun onMetadata(metadata: Metadata) {
                listener.onMetadata(metadata)
            }

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                listener.onAvailableCommandsChanged(augmentCommands(availableCommands))
            }

            override fun onPlayerError(error: PlaybackException) {
                // Masked as STATE_BUFFERING so Android Auto keeps controls intact instead of showing "Source error".
                enterConnectingState(force = false)
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                if (error != null) {
                    enterConnectingState(force = false)
                    return
                }
                listener.onPlayerErrorChanged(null)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                listener.onTimelineChanged(timeline, reason)
            }
        }
        synchronized(wrappedListeners) {
            wrappedListeners[listener] = wrapper
        }
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapper = synchronized(wrappedListeners) { wrappedListeners.remove(listener) }
        super.removeListener(wrapper ?: listener)
    }

    override fun getAvailableCommands(): Player.Commands =
        augmentCommands(super.getAvailableCommands())

    override fun isCommandAvailable(command: Int): Boolean =
        when (command) {
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
            else -> super.isCommandAvailable(command)
        }

    override fun getPlaybackState(): Int = mapPlaybackState(super.getPlaybackState())

    override fun getPlayWhenReady(): Boolean =
        if (connectingAfterError) true else super.getPlayWhenReady()

    override fun getPlayerError(): PlaybackException? = null

    override fun pause() {
        stopLiveToPaused()
    }

    override fun stop() {
        val wasConnectingAfterError = connectingAfterError
        val backingPlayWhenReadyWasFalse = !super.getPlayWhenReady()
        connectingAfterError = false
        pausedFromLive = false
        val clearedVisuals = clearLiveTrackState()
        onUserPauseOrStop()
        super.setPlayWhenReady(false)
        super.stop()
        if (wasConnectingAfterError) {
            if (backingPlayWhenReadyWasFalse) {
                notifyListenersPlayWhenReadyFalse()
            }
            notifyListenersPlaybackStateChanged(getPlaybackState())
        }
        if (clearedVisuals || wasConnectingAfterError) {
            notifyListenersMetadataChanged()
        }
    }

    override fun release() {
        super.removeListener(streamMetadataListener)
        super.release()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady) {
            stopLiveToPaused()
        } else {
            if (super.getPlaybackState() == STATE_IDLE) {
                super.prepare()
            }
            clearTransientFlagsIfPrepared()
            super.setPlayWhenReady(true)
        }
    }

    override fun play() {
        if (super.getPlaybackState() == STATE_IDLE) {
            super.prepare()
        }
        clearTransientFlagsIfPrepared()
        super.play()
    }

    override fun prepare() {
        super.prepare()
        clearTransientFlagsIfPrepared()
    }

    override fun setMediaItem(mediaItem: MediaItem) =
        replacePlaylistAndClearLiveTrack { super.setMediaItem(mediaItem) }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
        replacePlaylistAndClearLiveTrack(resetTransientFlags = mediaItems.isEmpty()) {
            super.setMediaItems(mediaItems, resetPosition)
        }

    override fun setMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ) = replacePlaylistAndClearLiveTrack(resetTransientFlags = mediaItems.isEmpty()) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun clearMediaItems() =
        replacePlaylistAndClearLiveTrack(resetTransientFlags = true) {
            super.clearMediaItems()
        }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        val handler = onSelectQueueItem
        if (handler != null) {
            handler(mediaItemIndex)
        } else {
            super.seekToDefaultPosition(mediaItemIndex)
        }
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        val handler = onSelectQueueItem
        if (handler != null) {
            handler(mediaItemIndex)
        } else {
            super.seekTo(mediaItemIndex, positionMs)
        }
    }

    override fun seekToNext() {
        onSkipStation(+1)
    }

    override fun seekToNextMediaItem() {
        onSkipStation(+1)
    }

    override fun seekToPrevious() {
        onSkipStation(-1)
    }

    override fun seekToPreviousMediaItem() {
        onSkipStation(-1)
    }

    fun setActiveTrackArtworkUri(uri: Uri?) {
        if (activeTrackArtworkUri == uri) return
        activeTrackArtworkUri = uri
        notifyListenersMetadataChanged()
    }

    fun refreshMetadata() {
        notifyListenersMetadataChanged()
    }

    override fun getMediaMetadata(): MediaMetadata =
        transformMediaMetadata(super.getMediaMetadata())

    private fun stopLiveToPaused() {
        onUserPauseOrStop()
        val wasConnectingAfterError = connectingAfterError
        val backingPlayWhenReadyWasFalse = !super.getPlayWhenReady()
        connectingAfterError = false
        pausedFromLive = currentMediaItem != null
        val clearedVisuals = clearLiveTrackState()
        // Clear playWhenReady before stopping ExoPlayer: ExoPlayer.stop() transitions to STATE_IDLE
        // without changing playWhenReady, which combined with mapPlaybackState(STATE_IDLE -> STATE_READY)
        // would leave Media3/Android Auto reporting PlaybackStateCompat.STATE_PLAYING (stuck Pause button).
        super.setPlayWhenReady(false)
        super.stop()
        if (wasConnectingAfterError) {
            if (backingPlayWhenReadyWasFalse) {
                notifyListenersPlayWhenReadyFalse()
            }
            notifyListenersPlaybackStateChanged(getPlaybackState())
        }
        if (clearedVisuals || wasConnectingAfterError) {
            notifyListenersMetadataChanged()
        }
    }

    private fun enterConnectingState(force: Boolean) {
        if (currentMediaItem == null) return
        if (!force && !super.getPlayWhenReady()) return
        val wasNotConnecting = !connectingAfterError
        pausedFromLive = false
        connectingAfterError = true
        val clearedVisuals = clearLiveTrackState()
        if (wasNotConnecting || clearedVisuals) {
            notifyListenersMetadataChanged()
        }
    }

    private fun clearTransientFlagsIfPrepared() {
        val rawState = super.getPlaybackState()
        if (rawState == STATE_BUFFERING || (rawState == STATE_READY && super.getPlayWhenReady())) {
            pausedFromLive = false
            if (connectingAfterError && super.getPlayerError() == null) {
                connectingAfterError = false
                notifyListenersMetadataChanged()
            }
        }
    }

    private fun currentStationId(): String? =
        currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }
            ?: currentMediaItem?.mediaMetadata?.extras
                ?.getString(BrowseTreeBuilder.EXTRA_STATION_ID)
                ?.takeIf { it.isNotBlank() }

    private fun currentStationName(): String? =
        currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }

    private fun clearLiveTrackState(): Boolean {
        val hadVisualState = liveStreamTitle != null ||
            fallbackStreamTitle != null ||
            activeTrackArtworkUri != null
        liveStreamTitle = null
        fallbackStreamTitle = null
        activeTrackArtworkUri = null
        onLiveTrackChanged(currentStationId(), currentStationName(), null)
        return hadVisualState
    }

    private inline fun replacePlaylistAndClearLiveTrack(
        resetTransientFlags: Boolean = false,
        applyChange: () -> Unit
    ) {
        if (resetTransientFlags) {
            pausedFromLive = false
            connectingAfterError = false
        }
        val hadTrackArtwork = activeTrackArtworkUri != null
        liveStreamTitle = null
        fallbackStreamTitle = null
        activeTrackArtworkUri = null
        applyChange()
        onLiveTrackChanged(currentStationId(), currentStationName(), null)
        if (hadTrackArtwork) {
            notifyListenersMetadataChanged()
        }
    }

    private fun updateLiveStreamTitle(newTitle: String?) {
        val previousEffectiveTitle = liveStreamTitle ?: fallbackStreamTitle
        val titleChanged = liveStreamTitle != newTitle
        val effectiveTitleChanged = previousEffectiveTitle != newTitle
        val clearedTrackArtwork = newTitle == null && activeTrackArtworkUri != null
        if (!titleChanged && newTitle != null && fallbackStreamTitle == null) return
        liveStreamTitle = newTitle
        fallbackStreamTitle = null
        if (effectiveTitleChanged || newTitle == null) {
            activeTrackArtworkUri = null
        }
        onLiveTrackChanged(currentStationId(), currentStationName(), newTitle)
        if (effectiveTitleChanged || clearedTrackArtwork) {
            notifyListenersMetadataChanged()
        }
    }

    private fun notifyListenersPlayWhenReadyFalse() {
        val events = Player.Events(
            FlagSet.Builder().add(EVENT_PLAY_WHEN_READY_CHANGED).build()
        )
        val targets = synchronized(wrappedListeners) { wrappedListeners.keys.toList() }
        for (target in targets) {
            target.onPlayWhenReadyChanged(false, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            target.onEvents(this, events)
        }
    }

    private fun notifyListenersPlaybackStateChanged(state: Int) {
        val stateEvents = Player.Events(
            FlagSet.Builder().add(EVENT_PLAYBACK_STATE_CHANGED).build()
        )
        val targets = synchronized(wrappedListeners) { wrappedListeners.keys.toList() }
        for (target in targets) {
            target.onPlaybackStateChanged(state)
            target.onEvents(this, stateEvents)
        }
    }

    private fun notifyListenersMetadataChanged() {
        val transformed = getMediaMetadata()
        val metadataEvents = Player.Events(
            FlagSet.Builder().add(EVENT_MEDIA_METADATA_CHANGED).build()
        )
        val targets = synchronized(wrappedListeners) { wrappedListeners.keys.toList() }
        for (target in targets) {
            target.onMediaMetadataChanged(transformed)
            target.onEvents(this, metadataEvents)
        }
    }

    private fun mapPlaybackState(rawState: Int): Int = when {
        connectingAfterError && currentMediaItem != null -> STATE_BUFFERING
        rawState == STATE_IDLE &&
            currentMediaItem != null &&
            super.getPlayerError() != null &&
            super.getPlayWhenReady() -> STATE_BUFFERING
        rawState == STATE_ENDED &&
            currentMediaItem != null &&
            super.getPlayWhenReady() -> STATE_BUFFERING
        rawState == STATE_IDLE && pausedFromLive && currentMediaItem != null -> STATE_READY
        else -> rawState
    }

    private fun augmentCommands(rawCommands: Player.Commands): Player.Commands =
        rawCommands.buildUpon()
            .add(COMMAND_SEEK_TO_NEXT)
            .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(COMMAND_SEEK_TO_PREVIOUS)
            .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .build()

    private fun transformMediaMetadata(rawMetadata: MediaMetadata): MediaMetadata {
        val stationMeta = currentMediaItem?.mediaMetadata ?: return rawMetadata
        val stationName = stationMeta.title?.toString()?.takeIf { it.isNotBlank() } ?: return rawMetadata
        val dynamicTitle = if (connectingAfterError) {
            connectingSubtitle?.takeIf { it.isNotBlank() }
        } else {
            liveStreamTitle
                ?: StreamMetadataExtractor.sanitizeStreamTitle(rawMetadata.title?.toString(), stationName)
        }
        val fallbackSubtitle = stationMeta.subtitle?.toString()?.takeIf { it.isNotBlank() }
        val displaySubtitle = dynamicTitle ?: fallbackSubtitle

        val artworkUri = if (isArtworkFetchEnabled()) {
            activeTrackArtworkUri ?: resolveEnabledStationArtworkUri(stationMeta) ?: rawMetadata.artworkUri
        } else {
            fallbackArtworkUri ?: stationMeta.artworkUri ?: rawMetadata.artworkUri
        }

        return rawMetadata.buildUpon()
            .setTitle(stationName)
            .setStation(stationName)
            .setSubtitle(displaySubtitle)
            .setArtist(displaySubtitle)
            .setArtworkUri(artworkUri)
            .build()
    }
}
