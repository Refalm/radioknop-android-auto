package nl.radioknop.auto.playback

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.Util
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
        val callLog = mutableListOf<String>()
        var icyTrackTitle: String? = null
        var includeStopCommand: Boolean = true
        var timedMetadata: Metadata = Metadata(0L)
        var currentPlaylistMetadata: MediaMetadata = MediaMetadata.EMPTY
        var currentError: PlaybackException? = null
        var playWhenReadyChangeReason: Int = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

        fun emitSourceError(errorCode: Int = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) {
            currentError = PlaybackException("Source error", null, errorCode)
            currentState = STATE_IDLE
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun emitCleanEofEnded() {
            currentState = STATE_ENDED
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun setPlayingReady() {
            currentError = null
            playWhenReadyFlag = true
            playWhenReadyChangeReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            currentState = STATE_READY
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun emitPauseAtEndOfMediaItem() {
            playWhenReadyFlag = false
            playWhenReadyChangeReason = PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun emitSystemPause(reason: Int = PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
            playWhenReadyFlag = false
            playWhenReadyChangeReason = reason
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun emitRawMetadata(metadata: Metadata) {
            timedMetadata = metadata
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        var currentItem: MediaItem? = MediaItem.Builder()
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
            val activeItem = currentItem
            val playlist = if (activeItem != null) {
                val liveMeta = if (icyTrackTitle != null) {
                    MediaMetadata.Builder().setTitle(icyTrackTitle).build()
                } else {
                    activeItem.mediaMetadata
                }
                listOf(
                    MediaItemData.Builder(activeItem.mediaId)
                        .setMediaItem(activeItem)
                        .setMediaMetadata(liveMeta)
                        .build()
                )
            } else {
                emptyList()
            }
            return State.Builder()
                .setAvailableCommands(
                    Player.Commands.Builder()
                        .addAll(
                            COMMAND_PLAY_PAUSE,
                            COMMAND_PREPARE,
                            COMMAND_SET_MEDIA_ITEM,
                            COMMAND_CHANGE_MEDIA_ITEMS,
                            COMMAND_GET_CURRENT_MEDIA_ITEM,
                            COMMAND_GET_TIMELINE,
                            COMMAND_GET_METADATA
                        )
                        .apply { if (includeStopCommand) add(COMMAND_STOP) }
                        .build()
                )
                .setPlaylist(playlist)
                .setPlaylistMetadata(currentPlaylistMetadata)
                .setCurrentMediaItemIndex(if (activeItem != null) 0 else C.INDEX_UNSET)
                .setPlaybackState(currentState)
                .setPlayerError(currentError)
                .setPlayWhenReady(playWhenReadyFlag, playWhenReadyChangeReason)
                .setTimedMetadata(timedMetadata)
                .build()
        }

        override fun handleSetMediaItems(
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<*> {
            callLog.add("setMediaItems(${mediaItems.size})")
            currentItem = if (mediaItems.isEmpty()) {
                currentState = STATE_IDLE
                null
            } else {
                mediaItems.getOrNull(startIndex.coerceAtLeast(0))
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
            callLog.add("removeMediaItems($fromIndex,$toIndex)")
            if (fromIndex <= 0 && toIndex >= 1) {
                currentItem = null
                currentState = STATE_IDLE
            }
            return Futures.immediateVoidFuture()
        }

        fun updateIcyTitle(title: String) {
            icyTrackTitle = title
            invalidateState()
        }

        fun updatePlaylistTitle(title: String) {
            currentPlaylistMetadata = MediaMetadata.Builder().setTitle(title).build()
            invalidateState()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        fun toggleStopCommand() {
            includeStopCommand = !includeStopCommand
            invalidateState()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            callLog.add("setPlayWhenReady($playWhenReady)")
            playWhenReadyFlag = playWhenReady
            playWhenReadyChangeReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
            if (playWhenReady) playSetCount++
            return Futures.immediateVoidFuture()
        }

        override fun handlePrepare(): ListenableFuture<*> {
            callLog.add("prepare")
            prepareCount++
            // Matches real ExoPlayerImpl.prepare(): clears playbackError and enters STATE_BUFFERING.
            currentError = null
            currentState = STATE_BUFFERING
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            callLog.add("stop")
            stopCount++
            // Matches real ExoPlayerImpl.stop(): transitions playbackState to STATE_IDLE
            // WITHOUT clearing playWhenReady or playbackError.
            currentState = STATE_IDLE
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
        val observedPlayWhenReady = mutableListOf<Boolean>()
        forwarding.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                observedStates.add(playbackState)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                observedPlayWhenReady.add(playWhenReady)
            }
        })

        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Backing ExoPlayer stopped to release live network buffer (after clearing playWhenReady)...
        assertEquals(listOf("setPlayWhenReady(false)", "stop"), backing.callLog)
        assertEquals(1, backing.stopCount)
        assertEquals(Player.STATE_IDLE, backing.currentState)
        // ...while Media3/Android Auto sees STATE_READY + playWhenReady=false (= STATE_PAUSED, Play button shown)
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(false, forwarding.playWhenReady)
        assertTrue("Media3/Android Auto must show Play button after pause", Util.shouldShowPlayButton(forwarding))
        assertTrue("Listener must observe playWhenReady=false on pause", observedPlayWhenReady.contains(false))
        assertTrue("Listener must not receive STATE_IDLE on user pause", !observedStates.contains(Player.STATE_IDLE))

        // Resuming calls prepare() on the stopped backing player and starts live again
        forwarding.play()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, backing.prepareCount)
        assertEquals(1, backing.playSetCount)
        assertEquals(true, forwarding.playWhenReady)
    }

    @Test
    fun setPlayWhenReadyFalseClearsPlayWhenReadyBeforeStoppingAndShowsPlayButton() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        forwarding.setPlayWhenReady(false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("setPlayWhenReady(false)", "stop"), backing.callLog)
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(false, forwarding.playWhenReady)
        assertTrue("Media3/Android Auto must show Play button after setPlayWhenReady(false)", Util.shouldShowPlayButton(forwarding))
    }

    @Test
    fun switchingStationWhilePausedNeverExposesIdleStateToMediaSession() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(backing) {}

        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val observedStatesDuringSwitch = mutableListOf<Int>()
        forwarding.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                observedStatesDuringSwitch.add(forwarding.playbackState)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                observedStatesDuringSwitch.add(forwarding.playbackState)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                observedStatesDuringSwitch.add(playbackState)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                observedStatesDuringSwitch.add(player.playbackState)
            }
        })

        val nextStation = MediaItem.Builder()
            .setMediaId("station:test2")
            .setUri(Uri.parse("https://stream.example.nl/radio2"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 2")
                    .setSubtitle("Muziek.")
                    .build()
            )
            .build()

        // Mirrors skipStation() when paused: setMediaItem -> prepare -> play
        forwarding.setMediaItem(nextStation)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            "setMediaItem while paused must keep STATE_READY until prepare() so Android Auto does not dismiss Now Playing",
            Player.STATE_READY,
            forwarding.playbackState
        )

        forwarding.prepare()
        forwarding.play()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "Switching stations while paused must never emit STATE_IDLE (which maps to PlaybackStateCompat.STATE_NONE): $observedStatesDuringSwitch",
            observedStatesDuringSwitch.isNotEmpty() && !observedStatesDuringSwitch.contains(Player.STATE_IDLE)
        )
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertEquals(true, forwarding.playWhenReady)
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

    @Test
    fun selectingQueueItemInvokesCallbackAndPlaylistMetadataUpdatesForward() {
        val backing = RecordingBasePlayer()
        val selectedIndices = mutableListOf<Int>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            onSkipStation = {},
            onSelectQueueItem = { index -> selectedIndices.add(index) }
        )

        var observedPlaylistTitle: CharSequence? = null
        forwarding.addListener(object : Player.Listener {
            override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
                observedPlaylistTitle = mediaMetadata.title
            }
        })
        // Initialize SimpleBasePlayer baseline state before mutating playlist metadata
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        backing.updatePlaylistTitle("Recent")
        assertEquals("Recent", observedPlaylistTitle)

        forwarding.seekToDefaultPosition(2)
        forwarding.seekTo(1, 0L)
        assertEquals(listOf(2, 1), selectedIndices)
    }

    @Test
    fun sourceErrorShowsBufferingWithControlsIntactAndCleanlyPausesOrSwitches() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onSkipStation = {}
        )

        val observedErrors = mutableListOf<PlaybackException>()
        val observedStates = mutableListOf<Int>()
        forwarding.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                observedErrors.add(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                observedStates.add(playbackState)
            }
        })
        // Initialize baseline
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // Stream fails with "Source error" while playing
        backing.emitSourceError()

        assertNull("Raw Source error must be masked so Android Auto does not hide controls", forwarding.playerError)
        assertTrue("Listener must not receive fatal Source error", observedErrors.isEmpty())
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertEquals(true, forwarding.playWhenReady)
        assertEquals("Verbinden…", forwarding.mediaMetadata.subtitle)
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(forwarding.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))

        // Pressing Pause while stuck connecting cleanly pauses without flashing Source error
        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull("Pause after stream error must still mask backing ExoPlayer error", forwarding.playerError)
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(false, forwarding.playWhenReady)
        assertTrue(Util.shouldShowPlayButton(forwarding))
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)
    }

    @Test
    fun switchingStationDuringErrorBufferingNeverEmitsIdle() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        backing.emitSourceError()
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)

        val statesDuringSwitch = mutableListOf<Int>()
        forwarding.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                statesDuringSwitch.add(forwarding.playbackState)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                statesDuringSwitch.add(playbackState)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                statesDuringSwitch.add(player.playbackState)
            }
        })

        val nextStation = MediaItem.Builder()
            .setMediaId("station:test2")
            .setUri(Uri.parse("https://stream.example.nl/radio2"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 2")
                    .setSubtitle("Muziek.")
                    .build()
            )
            .build()

        forwarding.setMediaItem(nextStation)
        forwarding.prepare()
        forwarding.play()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "Must never expose STATE_IDLE during station switch after error: $statesDuringSwitch",
            statesDuringSwitch.isNotEmpty() && !statesDuringSwitch.contains(Player.STATE_IDLE)
        )
        assertNull(forwarding.playerError)
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertEquals("Muziek.", forwarding.mediaMetadata.subtitle)
    }

    @Test
    fun reconnectBackoffRepeatsFinalDelayForLongOutagesAndResets() {
        val backoff = ReconnectBackoff(
            delaysMs = listOf(1_500L, 3_000L, 6_000L, 15_000L),
            repeatLastDelay = true
        )

        assertEquals(1_500L, backoff.nextDelayOrNull())
        assertEquals(3_000L, backoff.nextDelayOrNull())
        assertEquals(6_000L, backoff.nextDelayOrNull())
        assertEquals(15_000L, backoff.nextDelayOrNull())
        assertEquals(15_000L, backoff.nextDelayOrNull())
        assertEquals(15_000L, backoff.nextDelayOrNull())

        backoff.reset()
        assertEquals(1_500L, backoff.nextDelayOrNull())
    }

    @Test
    fun reconnectControllerReconnectsImmediatelyWhenNetworkReturnsWhilePending() =
        kotlinx.coroutines.test.runTest {
            var reconnectCalls = 0
            val controller = ReconnectController(
                scope = this,
                backoff = ReconnectBackoff(listOf(15_000L), repeatLastDelay = true),
                onReconnect = { reconnectCalls++ }
            )

            // When nothing is pending, network callback must be a no-op
            controller.reconnectNowIfPending()
            assertEquals(0, reconnectCalls)

            // Schedule long backoff, then simulate driving out of a tunnel
            controller.scheduleReconnect()
            controller.reconnectNowIfPending()
            assertEquals(1, reconnectCalls)

            // Original 15s timer was cancelled so no duplicate reconnect fires
            testScheduler.advanceTimeBy(20_000L)
            testScheduler.runCurrent()
            assertEquals(1, reconnectCalls)
        }

    @Test
    fun unexpectedStreamEofShowsBufferingAndCleanlyPausesOnUserRequest() {
        val backing = RecordingBasePlayer()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // Multi-item queue EOF (ExoPlayer pauseAtEndOfMediaItems pauses with END_OF_MEDIA_ITEM reason)
        backing.emitPauseAtEndOfMediaItem()
        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertEquals(true, forwarding.playWhenReady)
        assertEquals("Verbinden…", forwarding.mediaMetadata.subtitle)

        // User pauses while reconnecting after EOF: must cleanly switch to Paused (Play button shown)
        val observedPlayWhenReady = mutableListOf<Boolean>()
        forwarding.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                observedPlayWhenReady.add(playWhenReady)
            }
        })
        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(false, forwarding.playWhenReady)
        assertTrue(Util.shouldShowPlayButton(forwarding))
        assertTrue(observedPlayWhenReady.contains(false))
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)

        // Single-item queue clean EOF (STATE_ENDED while playWhenReady=true) also shows buffering
        backing.setPlayingReady()
        backing.emitCleanEofEnded()

        assertEquals(Player.STATE_BUFFERING, forwarding.playbackState)
        assertEquals(true, forwarding.playWhenReady)
        assertEquals("Verbinden…", forwarding.mediaMetadata.subtitle)
    }

    @Test
    fun activeTrackArtworkOverridesStationFaviconAndClearsOnStopPauseConnectingOrStationChange() {
        val faviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}")
        val nextFaviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"b".repeat(32)}")
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"c".repeat(32)}")

        val backing = RecordingBasePlayer()
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(faviconUri)
                    .build()
            )
            .build()

        val trackNotifications = mutableListOf<Triple<String?, String?, String?>>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                trackNotifications.add(Triple(stationId, stationName, rawTitle))
            },
            onSkipStation = {}
        )

        val observedMetadata = mutableListOf<MediaMetadata>()
        forwarding.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                observedMetadata.add(mediaMetadata)
            }
        })
        assertEquals(Player.STATE_READY, forwarding.playbackState)
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)

        // Setting active track artwork overrides station favicon and notifies listeners
        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "Queen - Radio Ga Ga", null)))
        assertEquals(Triple("station:test1", "NPO Radio 1", "Queen - Radio Ga Ga"), trackNotifications.last())
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)
        assertEquals(trackUri, observedMetadata.last().artworkUri)

        // pause() clears active track artwork back to station favicon and notifies null
        forwarding.pause()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // Resume, restore track artwork, then stop() clears it
        forwarding.play()
        backing.setPlayingReady()
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)
        forwarding.stop()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // Resume, restore track artwork, then emitSourceError() (connecting state) clears it
        forwarding.play()
        backing.setPlayingReady()
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)
        backing.emitSourceError()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // Recover, restore track artwork, then StreamMetadataResult.Cleared clears it
        backing.setPlayingReady()
        backing.emitRawMetadata(Metadata(2L, IcyInfo(ByteArray(0), "ABBA - Waterloo", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)
        backing.emitRawMetadata(Metadata(3L, IcyInfo(ByteArray(0), " - ", null)))
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // Restore track artwork, then setMediaItem(...) clears it to the new station's favicon
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)
        val nextStation = MediaItem.Builder()
            .setMediaId("station:test2")
            .setUri(Uri.parse("https://stream.example.nl/radio2"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 2")
                    .setSubtitle("Muziek.")
                    .setArtworkUri(nextFaviconUri)
                    .build()
            )
            .build()
        forwarding.setMediaItem(nextStation)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(nextFaviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)
    }

    @Test
    fun mediaMetadataFallbackTitleNotifiesOnLiveTrackChangedWithoutStationNameNoise() {
        val backing = RecordingBasePlayer()
        val trackNotifications = mutableListOf<Triple<String?, String?, String?>>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                trackNotifications.add(Triple(stationId, stationName, rawTitle))
            },
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // Station name alone in MediaMetadata must sanitize to null (no artwork lookup)
        backing.updateIcyTitle("NPO Radio 1")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull(trackNotifications.lastOrNull()?.third)

        // Track title via MediaMetadata (no IcyInfo) must notify onLiveTrackChanged
        backing.updateIcyTitle("Coldplay - Yellow")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Triple("station:test1", "NPO Radio 1", "Coldplay - Yellow"), trackNotifications.last())
    }

    @Test
    fun fallbackMediaMetadataFollowedBySameTitleIcyPreservesArtworkAndConsecutiveFallbackClearsIt() {
        val faviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}")
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"b".repeat(32)}")

        val backing = RecordingBasePlayer()
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(faviconUri)
                    .build()
            )
            .build()

        val trackNotifications = mutableListOf<Triple<String?, String?, String?>>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                trackNotifications.add(Triple(stationId, stationName, rawTitle))
            },
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // Fallback MediaMetadata arrives first and resolves artwork
        backing.updateIcyTitle("Coldplay - Yellow")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Triple("station:test1", "NPO Radio 1", "Coldplay - Yellow"), trackNotifications.last())
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)

        // Subsequent IcyInfo with the exact same title must preserve activeTrackArtworkUri
        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "Coldplay - Yellow", null)))
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)

        // Switch back to fallback-only mode and test consecutive fallback A -> fallback B clears stale artwork
        backing.emitRawMetadata(Metadata(2L, IcyInfo(ByteArray(0), " - ", null)))
        backing.updateIcyTitle("Queen - Don't Stop Me Now")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)

        backing.updateIcyTitle("ABBA - Waterloo")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertEquals(Triple("station:test1", "NPO Radio 1", "ABBA - Waterloo"), trackNotifications.last())
    }

    @Test
    fun systemInitiatedPauseAndMetadataDuringPausedOrConnectingStatesHandleArtworkSafely() {
        val faviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}")
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"c".repeat(32)}")

        val backing = RecordingBasePlayer()
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(faviconUri)
                    .build()
            )
            .build()

        val trackNotifications = mutableListOf<Triple<String?, String?, String?>>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                trackNotifications.add(Triple(stationId, stationName, rawTitle))
            },
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // AUDIO_FOCUS_LOSS clears title, track artwork, and notifies null
        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "Queen - Radio Ga Ga", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        backing.emitSystemPause(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)
        assertNull(trackNotifications.last().third)

        // onMetadata while paused must be ignored
        val countWhilePaused = trackNotifications.size
        backing.emitRawMetadata(Metadata(2L, IcyInfo(ByteArray(0), "Paused Song", null)))
        assertEquals("Nieuws en sport.", forwarding.mediaMetadata.subtitle)
        assertEquals(countWhilePaused, trackNotifications.size)

        // AUDIO_BECOMING_NOISY also clears track artwork and notifies null
        backing.setPlayingReady()
        backing.emitRawMetadata(Metadata(3L, IcyInfo(ByteArray(0), "ABBA - Waterloo", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        backing.emitSystemPause(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // onMetadata while connectingAfterError must be ignored
        backing.setPlayingReady()
        backing.emitSourceError()
        val countWhileConnecting = trackNotifications.size
        backing.emitRawMetadata(Metadata(4L, IcyInfo(ByteArray(0), "Error Song", null)))
        assertEquals("Verbinden…", forwarding.mediaMetadata.subtitle)
        assertEquals(countWhileConnecting, trackNotifications.size)
    }

    @Test
    fun eofAndClearMediaItemsClearTrackArtworkAndNotifyNull() {
        val faviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}")
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"d".repeat(32)}")

        val backing = RecordingBasePlayer()
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(faviconUri)
                    .build()
            )
            .build()

        val trackNotifications = mutableListOf<Triple<String?, String?, String?>>()
        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            connectingSubtitle = "Verbinden…",
            onLiveTrackChanged = { stationId, stationName, rawTitle ->
                trackNotifications.add(Triple(stationId, stationName, rawTitle))
            },
            onSkipStation = {}
        )
        assertEquals(Player.STATE_READY, forwarding.playbackState)

        // Clean EOF clears active track artwork and notifies null
        backing.emitRawMetadata(Metadata(1L, IcyInfo(ByteArray(0), "Queen - Radio Ga Ga", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        backing.emitCleanEofEnded()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // Pause at end of media item clears active track artwork and notifies null
        backing.setPlayingReady()
        backing.emitRawMetadata(Metadata(2L, IcyInfo(ByteArray(0), "ABBA - Waterloo", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        backing.emitPauseAtEndOfMediaItem()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
        assertNull(trackNotifications.last().third)

        // clearMediaItems() clears active track artwork and notifies null
        backing.setPlayingReady()
        backing.emitRawMetadata(Metadata(3L, IcyInfo(ByteArray(0), "Coldplay - Clocks", null)))
        forwarding.setActiveTrackArtworkUri(trackUri)
        forwarding.clearMediaItems()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNull(forwarding.currentMediaItem)
        assertNull(trackNotifications.last().third)
    }

    @Test
    fun masksArtworkUriToFallbackLogoWhenArtworkFetchDisabledAndRefreshesMetadata() {
        val faviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"a".repeat(32)}")
        val trackUri = Uri.parse("content://nl.radioknop.auto.artwork/track/${"b".repeat(32)}")
        val logoUri = Uri.parse("content://nl.radioknop.auto.artwork/logo")
        var artworkEnabled = true

        val backing = RecordingBasePlayer()
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(faviconUri)
                    .build()
            )
            .build()

        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            isArtworkFetchEnabled = { artworkEnabled },
            fallbackArtworkUri = logoUri,
            onSkipStation = {}
        )
        val observedMetadata = mutableListOf<MediaMetadata>()
        forwarding.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                observedMetadata.add(mediaMetadata)
            }
        })

        forwarding.setActiveTrackArtworkUri(trackUri)
        assertEquals(trackUri, forwarding.mediaMetadata.artworkUri)

        // Disabling artwork fetch masks both track and favicon URIs to fallbackLogoUri on refreshMetadata()
        artworkEnabled = false
        forwarding.refreshMetadata()
        assertEquals(logoUri, forwarding.mediaMetadata.artworkUri)
        assertEquals(logoUri, observedMetadata.last().artworkUri)

        // Re-enabling restores artwork URI on refreshMetadata()
        artworkEnabled = true
        forwarding.setActiveTrackArtworkUri(null)
        forwarding.refreshMetadata()
        assertEquals(faviconUri, forwarding.mediaMetadata.artworkUri)
    }

    @Test
    fun restoresFaviconUriWhenArtworkFetchReEnabledAfterStartingDisabled() {
        val logoUri = Uri.parse("content://nl.radioknop.auto.artwork/logo")
        val resolvedFaviconUri = Uri.parse("content://nl.radioknop.auto.artwork/favicon/${"e".repeat(32)}")
        var artworkEnabled = false

        val backing = RecordingBasePlayer()
        // Playback started while fetchArtwork == false, so MediaItem has KEY_LOGO baked in
        backing.currentItem = MediaItem.Builder()
            .setMediaId("station:test1")
            .setUri(Uri.parse("https://stream.example.nl/radio1"))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("NPO Radio 1")
                    .setSubtitle("Nieuws en sport.")
                    .setArtworkUri(logoUri)
                    .setExtras(
                        android.os.Bundle().apply {
                            putString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE, "https://nporadio1.nl")
                        }
                    )
                    .build()
            )
            .build()

        val forwarding = StopOnPauseForwardingPlayer(
            player = backing,
            isArtworkFetchEnabled = { artworkEnabled },
            fallbackArtworkUri = logoUri,
            resolveEnabledStationArtworkUri = { meta ->
                if (meta.extras?.getString(BrowseTreeBuilder.EXTRA_STATION_WEBSITE) == "https://nporadio1.nl") {
                    resolvedFaviconUri
                } else {
                    meta.artworkUri
                }
            },
            onSkipStation = {}
        )

        assertEquals(logoUri, forwarding.mediaMetadata.artworkUri)

        // Enabling artwork fetch later must resolve the station's favicon URI instead of staying stuck on logo
        artworkEnabled = true
        forwarding.refreshMetadata()
        assertEquals(resolvedFaviconUri, forwarding.mediaMetadata.artworkUri)
    }
}
