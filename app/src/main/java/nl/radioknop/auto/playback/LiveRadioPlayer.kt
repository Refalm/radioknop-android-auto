package nl.radioknop.auto.playback

import android.content.Context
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
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }
}

class ReconnectBackoff(
    private val delaysMs: List<Long> = listOf(1_500L, 3_000L, 6_000L)
) {
    private var attemptIndex = 0

    fun nextDelayOrNull(): Long? {
        if (attemptIndex >= delaysMs.size) return null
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
            onReconnect()
        }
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
    private val onUserPauseOrStop: () -> Unit = {},
    private val onSkipStation: (offset: Int) -> Unit
) : ForwardingPlayer(player) {

    private var pausedFromLive = false
    private var liveStreamTitle: String? = null
    private val wrappedListeners = IdentityHashMap<Player.Listener, Player.Listener>()

    private val streamMetadataListener = object : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            when (val result = StreamMetadataExtractor.extract(metadata, currentStationName())) {
                is StreamMetadataResult.Title -> updateLiveStreamTitle(result.text)
                StreamMetadataResult.Cleared -> updateLiveStreamTitle(null)
                StreamMetadataResult.NoChange -> Unit
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            liveStreamTitle = null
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

            override fun onMetadata(metadata: Metadata) {
                listener.onMetadata(metadata)
            }

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                listener.onAvailableCommandsChanged(augmentCommands(availableCommands))
            }

            override fun onPlayerError(error: PlaybackException) {
                pausedFromLive = false
                listener.onPlayerError(error)
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                if (error != null) {
                    pausedFromLive = false
                }
                listener.onPlayerErrorChanged(error)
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

    override fun pause() {
        stopLiveToPaused()
    }

    override fun stop() {
        pausedFromLive = false
        clearLiveStreamTitle(notify = true)
        onUserPauseOrStop()
        super.stop()
    }

    override fun release() {
        super.removeListener(streamMetadataListener)
        super.release()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady) {
            stopLiveToPaused()
        } else {
            pausedFromLive = false
            if (super.getPlaybackState() == STATE_IDLE) {
                super.prepare()
            }
            super.setPlayWhenReady(true)
        }
    }

    override fun play() {
        pausedFromLive = false
        if (super.getPlaybackState() == STATE_IDLE) {
            super.prepare()
        }
        super.play()
    }

    override fun prepare() {
        pausedFromLive = false
        super.prepare()
    }

    override fun setMediaItem(mediaItem: MediaItem) {
        pausedFromLive = false
        liveStreamTitle = null
        super.setMediaItem(mediaItem)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        pausedFromLive = false
        liveStreamTitle = null
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun clearMediaItems() {
        pausedFromLive = false
        liveStreamTitle = null
        super.clearMediaItems()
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

    override fun getMediaMetadata(): MediaMetadata =
        transformMediaMetadata(super.getMediaMetadata())

    private fun stopLiveToPaused() {
        onUserPauseOrStop()
        pausedFromLive = currentMediaItem != null
        clearLiveStreamTitle(notify = true)
        // Stop backing ExoPlayer to drop the live stream buffer while presenting STATE_READY + playWhenReady=false
        // so Android Auto keeps the playback card and Play button active (PlaybackStateCompat.STATE_PAUSED).
        super.stop()
    }

    private fun currentStationName(): String? =
        currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }

    private fun clearLiveStreamTitle(notify: Boolean) {
        if (liveStreamTitle == null) return
        liveStreamTitle = null
        if (notify) {
            notifyListenersMetadataChanged()
        }
    }

    private fun updateLiveStreamTitle(newTitle: String?) {
        if (liveStreamTitle == newTitle) return
        liveStreamTitle = newTitle
        notifyListenersMetadataChanged()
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

    private fun mapPlaybackState(rawState: Int): Int =
        if (rawState == STATE_IDLE && pausedFromLive && currentMediaItem != null && playerError == null) {
            STATE_READY
        } else {
            rawState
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
        val dynamicTitle = liveStreamTitle
            ?: StreamMetadataExtractor.sanitizeStreamTitle(rawMetadata.title?.toString(), stationName)
        val fallbackSubtitle = stationMeta.subtitle?.toString()?.takeIf { it.isNotBlank() }
        val displaySubtitle = dynamicTitle ?: fallbackSubtitle

        return rawMetadata.buildUpon()
            .setTitle(stationName)
            .setStation(stationName)
            .setSubtitle(displaySubtitle)
            .setArtist(displaySubtitle)
            .setArtworkUri(stationMeta.artworkUri ?: rawMetadata.artworkUri)
            .build()
    }
}
