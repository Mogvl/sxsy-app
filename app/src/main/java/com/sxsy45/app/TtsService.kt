package com.sxsy45.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * 听书（TTS）后台播放前台服务：只负责显示/更新通知栏通知与「停止朗读」按钮，
 * 真正的朗读在 ReaderActivity 的 TextToSpeech 中执行（Activity 切后台不会停止）。
 */
class TtsService : Service() {

    companion object {
        const val CHANNEL_ID = "sxsy_tts"
        const val ACTION_STOP = "com.sxsy45.app.action.TTS_STOP"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        private const val NOTIFY_ID = 1001

        @Volatile
        var instance: TtsService? = null
            private set

        /** 服务已在运行时直接刷新通知（后台自动续读时不会触发后台启动服务限制） */
        fun update(title: String, text: String) {
            instance?.let { it.showNotification(title, text) }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, TtsService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            try {
                sendBroadcast(Intent(ACTION_STOP).setPackage(packageName))
            } catch (_: Exception) {
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "尚香书院"
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "正在朗读"
        showNotification(title, text)
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = getSystemService(NotificationManager::class.java)
                val ch = NotificationChannel(CHANNEL_ID, "听书朗读", NotificationManager.IMPORTANCE_LOW)
                ch.setShowBadge(false)
                nm?.createNotificationChannel(ch)
            } catch (_: Exception) {
            }
        }
    }

    private fun showNotification(title: String, text: String) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, MainActivity::class.java)
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val piOpen = PendingIntent.getActivity(this, 0, openIntent, flags)
        val piStop = PendingIntent.getService(
            this, 1,
            Intent(this, TtsService::class.java).setAction(ACTION_STOP),
            flags
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_reader_headphones)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(piOpen)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "停止朗读", piStop)
            .build()
        try {
            startForeground(NOTIFY_ID, n)
        } catch (_: Exception) {
            try {
                val nm = getSystemService(NotificationManager::class.java)
                nm?.notify(NOTIFY_ID, n)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }
}
