package nl.radioknop.auto.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.extractor.metadata.icy.IcyInfo
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
        var includeStopCommand: Boolean = true
        var timedMetadata: Metadata = Metadata(0L)

        fun emitRawMetadata(metadata: Metadata) {
            timedMetadata = metadata
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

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
                            COMMAND_PREPARE,
                            COMMAND_GET_CURRENT_MEDIA_ITEM,
                            COMMAND_GET_TIMELINE,
                            COMMAND_GET_METADATA
                        )
                        .apply { if (includeStopCommand) add(COMMAND_STOP) }
                        .build()
                )
                .setPlaylist(playlist)
                .setCurrentMediaItemIndex(0)
                .setPlaybackState(currentState)
                .setPlayWhenReady(playWhenReadyFlag, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setTimedMetadata(timedMetadata)
                .build()
        }

        fun updateIcyTitle(title: String) {
            icyTrackTitle = title
            invalidateState()
        }

        fun toggleStopCommand() {
            includeStopCommand = !includeStopCommand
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

    @Test
    fun listenerReceivesSkipCommandsAndTransformedIcyMetadata() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        var observedCommands: Player.Commands? = null
        var observedMetadata: MediaMetadata? = null
        val listener = object : Player.Listener {
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                observedCommands = availableCommands
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                observedMetadata = mediaMetadata
            }
        }
        forwarding.addListener(listener)
        // Initialize SimpleBasePlayer baseline state before mutating ICY metadata / commands
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        backing.updateIcyTitle("Queen - Bohemian Rhapsody")
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("NPO Radio 1", observedMetadata?.title)
        assertEquals("Queen - Bohemian Rhapsody", observedMetadata?.subtitle)
        backing.toggleStopCommand()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val commands = checkNotNull(observedCommands)
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
        forwarding.removeListener(listener)
    }

    @Test
    fun pauseExposesReadyNotPlayingStateForAndroidAutoResumeWhileBackingStops() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        val observedStates = mutableListOf<Int>()
        forwarding.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                observedStates.add(playbackState)
            }
        })

        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Backing ExoPlayer stopped to release live network buffer...
        assertEquals(1, backing.stopCount)
        assertEquals(Player.STATE_IDLE, backing.currentState)
        // ...while Media3/Android Auto sees STATE_READY + playWhenReady=false (= STATE_PAUSED)
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(false, forwarding.playWhenReady)
        assertTrue("Listener must not receive STATE_IDLE on user pause", !observedStates.contains(Player.STATE_IDLE))

        // Resuming calls prepare() on the stopped backing player and starts live again
        forwarding.play()
        assertEquals(1, backing.prepareCount)
        assertEquals(1, backing.playSetCount)
    }

    @Test
    fun reconnectControllerCancelsPendingRetryOnUserStop() = kotlinx.coroutines.test.runTest {
        var reconnectCalls = 0
        val controller = ReconnectController(
            scope = this,
            backoff = ReconnectBackoff(listOf(1_000L, 2_000L)),
            onReconnect = { reconnectCalls++ }
        )

        controller.scheduleReconnect()
        controller.cancelAndReset()
        testScheduler.advanceTimeBy(5_000L)
        testScheduler.runCurrent()

        assertEquals(0, reconnectCalls)
    }

    @Test
    fun rawIcyMetadataUpdatesSubtitleAndNotifiesListenersEvenWhenStaticTitleMasksPlayerMetadata() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        var observedMetadata: MediaMetadata? = null
        var sawMetadataEvent = false
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                observedMetadata = mediaMetadata
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)) {
                    sawMetadataEvent = true
                }
            }
        }
        forwarding.addListener(listener)
        // Baseline: backing.mediaMetadata.title stays "NPO Radio 1" (mirrors real ExoPlayer static title override)
        assertEquals("NPO Radio 1", forwarding.mediaMetadata.title)
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)

        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "Coldplay - Clocks", null)))

        assertEquals("NPO Radio 1", forwarding.mediaMetadata.title)
        assertEquals("Coldplay - Clocks", forwarding.mediaMetadata.subtitle)
        assertEquals("Coldplay - Clocks", forwarding.mediaMetadata.artist)
        assertEquals("Coldplay - Clocks", observedMetadata?.subtitle)
        assertTrue("Expected EVENT_MEDIA_METADATA_CHANGED for MediaSession/UI sync", sawMetadataEvent)
        forwarding.removeListener(listener)
    }

    @Test
    fun emptyIcyMetadataAndPauseClearLiveTrackTitleBackToStationFallback() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        // Initialize SimpleBasePlayer baseline state before emitting timed metadata
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)

        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "De middagshow", null)))
        assertEquals("De middagshow", forwarding.mediaMetadata.subtitle)

        // Blank ICY update clears stale title back to station description
        backing.emitRawMetadata(Metadata(2L, IcyInfo(ByteArray(0), " - ", null)))
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)

        // Setting another title then pausing also clears stale track title
        backing.emitRawMetadata(Metadata(3L, IcyInfo(ByteArray(0), "Reclameblok", null)))
        assertEquals("Reclameblok", forwarding.mediaMetadata.subtitle)
        forwarding.pause()
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)
    }

    @Test
    fun streamHttpClientSharesConnectionPoolAndDispatcherWithBaseClient() {
        val baseClient = okhttp3.OkHttpClient()
        val streamClient = LiveRadioPlayerFactory.createStreamHttpClient(baseClient)

        assertTrue(
            "Stream OkHttpClient must share ConnectionPool with base client to avoid duplicate thread/connection pools",
            streamClient.connectionPool === baseClient.connectionPool
        )
        assertTrue(
            "Stream OkHttpClient must share Dispatcher with base client",
            streamClient.dispatcher === baseClient.dispatcher
        )
    }
}
