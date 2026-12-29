package dev.huelin.watchguru.push

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.huelin.watchguru.MainActivity
import dev.huelin.watchguru.R

/** The new-episode notifications as Android shows them (#422). */
object EpisodeNotifications {

    private const val CHANNEL = "new-episodes"

    private const val EXTRA_OPENED = "dev.huelin.watchguru.NOTIFICATION"

    /**
     * Whether [intent] is a tap on one of these, for the statistics. The widgets
     * open the same links, and Recents repeats the intent an app was started with.
     */
    fun opened(intent: Intent?): Boolean = intent != null && intent.getBooleanExtra(EXTRA_OPENED, false) &&
        intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    /** One id for all: the tag, one per episode, tells them apart. */
    private const val ID = 1

    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.notifications_new_episodes),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        channel.description = context.getString(R.string.notifications_new_episodes_detail)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** Whether a new episode would be shown: the app may notify, and its one channel is on. */
    fun allowed(context: Context): Boolean {
        val notifications = NotificationManagerCompat.from(context)
        return notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Android's own page for what stands in the way: the channel, or the whole app. */
    fun androidSettings(context: Context): Intent =
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        }.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    // Asked for by areNotificationsEnabled, which lint does not know.
    @SuppressLint("MissingPermission")
    fun show(context: Context, news: EpisodeNews, still: Bitmap?) {
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(
            context,
            0,
            // Explicit, so no other app can answer it. Told apart from the
            // next one by its address.
            Intent(Intent.ACTION_VIEW, Uri.parse(news.deepLink), context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_OPENED, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // No group of its own: Android stacks an app's notifications from the
        // fourth on, and with a few a day nothing more is needed.
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_widget_tv)
            .setContentTitle(news.title)
            .setContentText(news.body)
            .setContentIntent(open)
            .setAutoCancel(true)
            // The same episode sent twice replaces itself in silence.
            .setOnlyAlertOnce(true)
            .setStyle(
                if (still != null) {
                    NotificationCompat.BigPictureStyle().bigPicture(still).bigLargeIcon(null as Bitmap?)
                } else {
                    NotificationCompat.BigTextStyle().bigText(news.body)
                },
            )
            .apply { if (still != null) setLargeIcon(still) }
            .build()
        notifications.notify(news.about, ID, notification)
    }
}

/**
 * What the backend's message says. It carries data alone, so this app writes
 * the notification: see `FcmChannel` in the backend for the other end.
 */
data class EpisodeNews(
    val title: String,
    val body: String,
    val deepLink: String,
    /** The same for every message about one episode. */
    val about: String,
    val imageUrl: String?,
) {
    companion object {
        /** Null for anything this version does not know how to show. */
        fun from(data: Map<String, String>): EpisodeNews? {
            val link = data["deepLink"]?.takeIf { it.startsWith("watchguru://titles/") } ?: return null
            return EpisodeNews(
                title = data["title"]?.takeIf { it.isNotBlank() } ?: return null,
                body = data["body"].orEmpty(),
                deepLink = link,
                about = data["about"] ?: link,
                imageUrl = data["imageUrl"]?.takeIf { it.startsWith("https://") },
            )
        }
    }
}
