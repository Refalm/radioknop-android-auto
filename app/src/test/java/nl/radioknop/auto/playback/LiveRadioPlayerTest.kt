package nl.radioknop.auto.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveRadioPlayerTest {

    private class RecordingBasePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var currentState: Int = STATE_READY
        var playWhenReadyFlag: Boolean = true
        var stopCount = 0
        var prepareCount = 0
        var playSetCount = 0
        var icyTrackTitle: String? = null

        private val stationItem: MediaItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .build()
            )
            .build()

        override fun getState(): State {
            val liveMeta = if (icyTrackTitle != null) {
                MediaMetadata.Builder().setTitle(icyTrackTitle).build()
            } else {
                stationItem.mediaMetadata
            }
            val playlist = listOf(
                MediaItemData.Builder("station:test1")
                    .setMediaItem(stationItem)
                    .setMediaMetadata(liveMeta)
                    .build()
            )
            return State.Builder()
                .setAvailableCommands(
                    Player.Commands.Builder()
                        .addAll(
                            COMMAND_PLAY_PAUSE,
                            COMMAND_STOP,
                            COMMAND_PREPARE,
                            COMMAND_GET_CURRENT_MEDIA_ITEM,
                            COMMAND_GET_TIMELINE,
                            COMMAND_GET_METADATA
                        )
                        .build()
                )
                .setPlaylist(playlist)
                .setCurrentMediaItemIndex(0)
                .setPlaybackState(currentState)
                .setPlayWhenReady(playWhenReadyFlag, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()
        }

        fun updateIcyTitle(title: String) {
            icyTrackTitle = title
            invalidateState()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            playWhenReadyFlag = playWhenReady
            if (playWhenReady) playSetCount++
            return Futures.immediateVoidFuture()
        }

        override fun handlePrepare(): ListenableFuture<*> {
            prepareCount++
            currentState = STATE_BUFFERING
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            stopCount++
            currentState = STATE_IDLE
            playWhenReadyFlag = false
            return Futures.immediateVoidFuture()
        }
    }

    @Test
    fun pauseStopsLiveStreamAndPlayPreparesFromIdle() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        forwarding.pause()
        assertEquals(1, backing.stopCount)
        assertEquals(Player.STATE_IDLE, backing.currentState)

        forwarding.play()
        assertEquals(1, backing.prepareCount)
        assertEquals(1, backing.playSetCount)
    }

    @Test
    fun steeringWheelNextAndPreviousInvokeSkipCallback() {
        val backing = RecordingBasePlayer()
        val skips = mutableListOf<Int>()
        val forwarding = StopOnPauseForwardingPlayer(backing) { offset -> skips.add(offset) }

        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertTrue(forwarding.availableCommands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(forwarding.availableCommands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))

        forwarding.seekToNext()
        forwarding.seekToPrevious()
        assertEquals(listOf(+1, -1), skips)
    }

    @Test
    fun icyMetadataAppearsAsSubtitleWhilePreservingStationName() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        backing.updateIcyTitle("Artist - Live Song")
        val metadata = forwarding.mediaMetadata

        assertEquals("NPO Radio 1", metadata.title)
        assertEquals("Artist - Live Song", metadata.subtitle)
        assertEquals("Artist - Live Song", metadata.artist)
    }

    @Test
    fun reconnectBackoffReturnsBoundedDelaysAndResets() {
        val backoff = ReconnectBackoff(listOf(1_500L, 3_000L, 6_000L))

        assertEquals(1_500L, backoff.nextDelayOrNull())
        assertEquals(3_000L, backoff.nextDelayOrNull())
        assertEquals(6_000L, backoff.nextDelayOrNull())
        assertNull(backoff.nextDelayOrNull())

        backoff.reset()
        assertEquals(1_500L, backoff.nextDelayOrNull())
    }
}
