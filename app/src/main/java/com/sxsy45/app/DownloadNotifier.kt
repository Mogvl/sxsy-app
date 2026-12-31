package com.sxsy45.app

import android.content.Context
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

/** 下载进度通知：下载中显示进度条，完成后切「下载完成」，点通知回到 App */
object DownloadNotifier {
    private const val CHANNEL_ID = "sxsy_download"
    private const val NOTIFY_ID = 4101

    private fun mgr(ctx: Context) = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL_ID, "下载进度", NotificationManager.IMPORTANCE_LOW)
            ch.description = "附件下载进度通知"
            mgr(ctx).createNotificationChannel(ch)
        }
    }

    fun progress(ctx: Context, name: String, bytes: Long, total: Long) {
        try {
            ensureChannel(ctx)
            val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("正在下载")
                .setContentText(name)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
            if (total > 0) {
                val pct = ((bytes * 100) / total).toInt().coerceIn(0, 100)
                b.setProgress(100, pct, false)
                b.setContentText("$name  ${bytes / 1024}KB / ${total / 1024}KB")
            } else {
                b.setProgress(0, 0, true)
            }
            mgr(ctx).notify(NOTIFY_ID, b.build())
        } catch (e: Exception) { /* 通知失败不影响下载 */ }
    }

    fun done(ctx: Context, name: String) {
        try {
            ensureChannel(ctx)
            val pi = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val b = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("下载完成")
                .setContentText(name)
                .setAutoCancel(true)
                .setContentIntent(pi)
            mgr(ctx).notify(NOTIFY_ID, b.build())
        } catch (e: Exception) { /* 忽略 */ }
    }

    fun cancel(ctx: Context) {
        try { mgr(ctx).cancel(NOTIFY_ID) } catch (e: Exception) { /* 忽略 */ }
    }
}
