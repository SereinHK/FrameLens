package com.framelens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * The persistent notification that keeps the overlay's process alive.
 *
 * This is not cosmetic. The overlay window lives in the app's process, and
 * without a foreground service the system is free to reclaim that process as soon
 * as the app goes to the background - which is the entire time the overlay is in
 * use. The symptom was an overlay that worked for a while and then simply was not
 * there any more, with the process gone and no crash recorded; tapping where its
 * button used to be did nothing at all.
 *
 * The notification doubles as the way out: tapping it opens the app, so the
 * overlay can always be dismissed even if its panel is hidden behind a game.
 */
object OverlayNotification {

    const val CHANNEL_ID = "overlay"
    const val NOTIFICATION_ID = 1

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = context.getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "悬浮窗",
                    // LOW: the notification is a process-lifetime anchor, not an
                    // event. It must not buzz or peek over the game.
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    fun build(context: Context): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        return builder
            .setContentTitle("FrameLens 悬浮窗已开启")
            .setContentText("帧率读数正在显示；点此回到应用")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}
