package nl.radioknop.auto.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import nl.radioknop.auto.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SilentMediaNotificationProviderTest {

    private var activeSession: MediaSession? = null

    private class FakePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaybackState(STATE_READY)
            .setPlayWhenReady(true, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaylist(
                listOf(
                    MediaItemData.Builder("station:1")
                        .setMediaItem(
                            MediaItem.Builder()
                                .setMediaId("station:1")
                                .setMediaMetadata(
                                    MediaMetadata.Builder()
                                        .setTitle("NPO Radio 2")
                                        .setArtist("Queen - Bohemian Rhapsody")
                                        .build()
                                )
                                .build()
                        )
                        .build()
                )
            )
            .setCurrentMediaItemIndex(0)
            .build()

        override fun handleSetMediaItems(
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<*> = Futures.immediateVoidFuture()
    }

    private class StubActionFactory(private val context: Context) : MediaNotification.ActionFactory {
        override fun createMediaAction(
            mediaSession: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            command: Int
        ): NotificationCompat.Action = NotificationCompat.Action(
            R.drawable.ic_notification_small,
            title,
            PendingIntent.getBroadcast(
                context,
                command,
                Intent("nl.radioknop.auto.TEST_ACTION"),
                PendingIntent.FLAG_IMMUTABLE
            )
        )

        override fun createCustomAction(
            mediaSession: MediaSession,
            icon: IconCompat,
            title: CharSequence,
            customAction: String,
            extras: Bundle
        ): NotificationCompat.Action = createMediaAction(mediaSession, icon, title, 0)

        override fun createCustomActionFromCustomCommandButton(
            mediaSession: MediaSession,
            customCommandButton: CommandButton
        ): NotificationCompat.Action = createMediaAction(mediaSession, IconCompat.createWithResource(context, R.drawable.ic_notification_small), customCommandButton.displayName, 0)

        override fun createMediaActionPendingIntent(
            mediaSession: MediaSession,
            command: Long
        ): PendingIntent = PendingIntent.getBroadcast(
            context,
            command.toInt(),
            Intent("nl.radioknop.auto.TEST_DELETE"),
            PendingIntent.FLAG_IMMUTABLE
        )
    }

    @After
    fun tearDown() {
        activeSession?.release()
        activeSession = null
    }

    @Test
    fun createsSilentLowImportancePlaybackChannelAndDeletesLegacyDefaultChannel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                "Legacy",
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )

        SilentMediaNotificationProvider(context)

        assertNull(
            "Expected legacy default channel to be removed",
            notificationManager.getNotificationChannel(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
        )
        val channel = notificationManager.getNotificationChannel(SilentMediaNotificationProvider.PLAYBACK_CHANNEL_ID)
        assertNotNull("Expected silent playback channel to be created", channel)
        requireNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertFalse("Expected vibration disabled on playback channel", channel.shouldVibrate())
        assertNull("Expected no vibration pattern on playback channel", channel.vibrationPattern)
        assertNull("Expected no sound on playback channel", channel.sound)
        assertFalse("Expected lights disabled on playback channel", channel.shouldShowLights())
        assertFalse("Expected badge disabled on playback channel", channel.canShowBadge())
    }

    @Test
    fun createsSilentNotificationWithRadioknopSmallIcon() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = SilentMediaNotificationProvider(context)
        val session = MediaSession.Builder(context, FakePlayer())
            .setId("silent-notification-test-${System.nanoTime()}")
            .build()
        activeSession = session

        val mediaNotification = provider.createNotification(
            session,
            ImmutableList.of<CommandButton>(),
            StubActionFactory(context)
        ) {}

        val notification = mediaNotification.notification
        assertEquals(SilentMediaNotificationProvider.PLAYBACK_CHANNEL_ID, notification.channelId)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notification.groupAlertBehavior)
        @Suppress("DEPRECATION")
        val alertDefaults = notification.defaults and (Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE)
        assertEquals(0, alertDefaults)
        assertEquals(R.drawable.ic_notification_small, notification.smallIcon.resId)
    }

    @Test
    fun mediaLibraryServiceRegistersSilentPlaybackChannelOnCreate() {
        val controller = Robolectric.buildService(RadioknopMediaLibraryService::class.java).create()
        val service = controller.get()
        try {
            val notificationManager = service.getSystemService(NotificationManager::class.java)
            val channel = notificationManager.getNotificationChannel(SilentMediaNotificationProvider.PLAYBACK_CHANNEL_ID)
            assertNotNull("Expected RadioknopMediaLibraryService to register silent playback channel", channel)
            requireNotNull(channel)
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            assertFalse(channel.shouldVibrate())
            assertNull(channel.sound)
        } finally {
            controller.destroy()
        }
    }
}
