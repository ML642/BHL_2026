package app.rubblemesh.node

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Urgent notifications that ask the owner to act: Guard's SOS countdown and the fallbacks used when Android
 * refuses to start the foreground service from the background. Never contains profile data (SPEC §6.2).
 */
object Alerts {
    const val GUARD_COUNTDOWN_ID = 10
    const val TAP_TO_RELAY_ID = 11
    const val TAP_TO_SOS_ID = 12
    private const val CHANNEL_ID = "alerts"

    data class Action(val title: String, val intent: PendingIntent)

    fun show(context: Context, id: Int, title: String, text: String, tap: PendingIntent, actions: List<Action> = emptyList()) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Alerts").build(),
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(tap)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        actions.forEach { builder.addAction(0, it.title, it.intent) }
        runCatching { manager.notify(id, builder.build()) } // SecurityException if the permission was revoked meanwhile
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)
}
