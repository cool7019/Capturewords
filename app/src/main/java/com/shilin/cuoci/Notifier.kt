package com.shilin.cuoci

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 「出事了要让你看见」的通知（v3.19）。
 *
 * 常驻通知（KeeperService）是 IMORTANCE_MIN 的静音通知，用户平时根本不会点开；
 * 所以「开机后无障碍没恢复」「监听没起来」这类需要人动手的事，单独走一条普通优先级通知。
 * 只在这两种确有必要的时候发，不做任何定时打扰。
 */
object Notifier {

    private const val CH_ALERT = "cuoci_alert"
    private const val ID_ALERT = 1002

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_ALERT) != null) return
        val ch = NotificationChannel(CH_ALERT, "监听异常提醒", NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = "开机后无障碍没恢复、监听没起来时提醒一次"
        ch.setShowBadge(true)
        nm.createNotificationChannel(ch)
    }

    fun alert(ctx: Context, title: String, text: String) {
        try {
            ensureChannel(ctx)
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            val intent = Intent(ctx, MainActivity::class.java)
            intent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            val pi = PendingIntent.getActivity(
                ctx, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                Notification.Builder(ctx, CH_ALERT) else Notification.Builder(ctx)
            nm.notify(
                ID_ALERT,
                b.setContentTitle(title)
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(R.drawable.ic_notify)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
            )
            LogStore.add("NOTI", title + " / " + text)
        } catch (e: Exception) {
            LogStore.add("NOTI", "发通知失败：" + e.message)
        }
    }

    fun clear(ctx: Context) {
        try {
            ctx.getSystemService(NotificationManager::class.java)?.cancel(ID_ALERT)
        } catch (e: Exception) {
            // 取消失败无所谓
        }
    }
}
