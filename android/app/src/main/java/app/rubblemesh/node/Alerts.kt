package app.rubblemesh.node

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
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
        // Android 13+: the runtime permission (lint needs this check in the same function as notify()).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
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
        try {
            manager.notify(id, builder.build())
        } catch (e: SecurityException) {
            // The permission was revoked between the check and the call: nothing to show then.
        }
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)
}
