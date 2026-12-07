package com.uong.phormi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/**
 * The shade entry for Phormi's VPN state.
 *
 * It publishes what [PhormiVpnStatePolicy] decided and nothing else. That division is the fix:
 * the previous version took a `connected: Boolean` from the caller - which had derived it from a
 * flag written when a request left the app - and then posted a notification and cancelled it
 * again in the same method whenever that flag was false, so the "connecting" entry was never
 * visible and the only thing that ever survived was an unswipeable claim that a tunnel was up.
 *
 * A verdict that asks for no notification removes whatever is there. There is no path that posts
 * and then cancels, and no path that posts an ongoing entry for a tunnel the operating system
 * cannot see.
 */
object PhormiVpnNotification {
    const val CHANNEL_ID = "phormi_vpn_status"
    const val NOTIFICATION_ID = 4201

    /** Publish one verdict, or remove the entry when the verdict asks for none. */
    fun update(context: Context, verdict: PhormiVpnStatePolicy.Verdict) {
        val notice = verdict.notice
        if (notice == null || !PhormiNotificationManager.canPost(context)) {
            clear(context)
            return
        }
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID, Intent(context, VpnActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_phormi_notification)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
            .setContentIntent(open)
            .setOngoing(notice.ongoing)
            .setAutoCancel(!notice.ongoing)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setColor(context.getColor(R.color.phormi_accent))
            .build()
        manager(context).notify(NOTIFICATION_ID, notification)
    }

    fun clear(context: Context) {
        manager(context).cancel(NOTIFICATION_ID)
    }

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /**
     * The channel is also created at process start by [PhormiNotificationManager.ensureChannels];
     * creating it again here keeps the notification working if that order ever changes.
     */
    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        manager(context).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "VPN status", NotificationManager.IMPORTANCE_LOW)
        )
    }
}
