package nl.radioknop.auto.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import nl.radioknop.auto.R

/**
 * Media3 notification provider backed by an explicitly silent playback channel and per-notification
 * [NotificationCompat.Builder.setSilent] so live track and album-art updates never vibrate the phone.
 */
@OptIn(UnstableApi::class)
class SilentMediaNotificationProvider(
    context: Context
) : DefaultMediaNotificationProvider(
    context.applicationContext,
    NotificationIdProvider { DEFAULT_NOTIFICATION_ID },
    PLAYBACK_CHANNEL_ID,
    R.string.notification_channel_playback
) {
    init {
        ensureSilentPlaybackChannel(context.applicationContext)
        setSmallIcon(R.drawable.ic_notification_small)
    }

    override fun addNotificationActions(
        mediaSession: MediaSession,
        mediaButtons: ImmutableList<CommandButton>,
        builder: NotificationCompat.Builder,
        actionFactory: MediaNotification.ActionFactory
    ): IntArray {
        builder.setSilent(true)
        return super.addNotificationActions(mediaSession, mediaButtons, builder, actionFactory)
    }

    companion object {
        const val PLAYBACK_CHANNEL_ID = "radioknop_playback"

        fun ensureSilentPlaybackChannel(context: Context) {
            val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
            if (notificationManager.getNotificationChannel(DEFAULT_CHANNEL_ID) != null) {
                notificationManager.deleteNotificationChannel(DEFAULT_CHANNEL_ID)
            }
            val channel = NotificationChannel(
                PLAYBACK_CHANNEL_ID,
                context.getString(R.string.notification_channel_playback),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                enableVibration(false)
                vibrationPattern = null
                setSound(null, null)
                enableLights(false)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }
}
