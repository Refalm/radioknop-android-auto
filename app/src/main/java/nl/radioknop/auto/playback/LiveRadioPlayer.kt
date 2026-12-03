package nl.radioknop.auto.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import nl.radioknop.auto.BuildConfig
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object LiveRadioPlayerFactory {

    fun createLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 1_500,
            /* maxBufferMs = */ 15_000,
            /* bufferForPlaybackMs = */ 1_000,
            /* bufferForPlaybackAfterRebufferMs = */ 1_500
        )
        .build()

    fun createExoPlayer(context: Context): ExoPlayer {
        val streamHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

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

@OptIn(UnstableApi::class)
class StopOnPauseForwardingPlayer(
    player: Player,
    private val onSkipStation: (offset: Int) -> Unit
) : ForwardingPlayer(player) {

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands()
            .buildUpon()
            .add(COMMAND_SEEK_TO_NEXT)
            .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(COMMAND_SEEK_TO_PREVIOUS)
            .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .build()

    override fun isCommandAvailable(command: Int): Boolean =
        when (command) {
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
            else -> super.isCommandAvailable(command)
        }

    override fun pause() {
        // Stop live radio on pause so resuming always jumps straight back to live.
        super.stop()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (!playWhenReady) {
            super.stop()
        } else {
            if (playbackState == STATE_IDLE) {
                super.prepare()
            }
            super.setPlayWhenReady(true)
        }
    }

    override fun play() {
        if (playbackState == STATE_IDLE) {
            super.prepare()
        }
        super.play()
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

    override fun getMediaMetadata(): androidx.media3.common.MediaMetadata {
        val current = super.getMediaMetadata()
        val stationMeta = currentMediaItem?.mediaMetadata ?: return current
        val stationName = stationMeta.title?.toString()?.takeIf { it.isNotBlank() } ?: return current
        val icyTitle = current.title?.toString()?.trim()?.takeIf { it.isNotBlank() && it != stationName }
        val fallbackSubtitle = stationMeta.subtitle?.toString()?.takeIf { it.isNotBlank() }
        val displaySubtitle = icyTitle ?: fallbackSubtitle

        return current.buildUpon()
            .setTitle(stationName)
            .setStation(stationName)
            .setSubtitle(displaySubtitle)
            .setArtist(displaySubtitle)
            .setArtworkUri(stationMeta.artworkUri ?: current.artworkUri)
            .build()
    }
}
