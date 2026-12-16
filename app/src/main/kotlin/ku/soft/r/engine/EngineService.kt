package ku.soft.r.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import ku.soft.r.R
import ku.soft.r.tr
import ku.soft.r.ui.MainActivity

/**
 * Keeps the app, and opencode with it, awake while a model is answering, so
 * leaving the app doesn't freeze a long answer halfway.
 */
class EngineService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        ensureChannels(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(tr("Агент работает", "Agent is working"))
            .setContentText(tr("Ku выполняет задачу в фоне", "Ku is working in the background"))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, n)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "work"
        private const val DONE_CHANNEL = "done"
        private var on = false

        private fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, tr("Работа агента", "Agent work"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(
                NotificationChannel(DONE_CHANNEL, tr("Агент завершил работу", "Agent finished"), NotificationManager.IMPORTANCE_HIGH))
        }

        fun start(context: Context) {
            if (on) return
            ensureChannels(context)
            on = true
            runCatching { context.startForegroundService(Intent(context, EngineService::class.java)) }
        }

        fun stop(context: Context) {
            if (!on) return
            on = false
            context.stopService(Intent(context, EngineService::class.java))
        }

        fun cancelFinished(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            runCatching { nm.cancel(2) }
        }

        fun notifyFinished(context: Context, title: String) {
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val text = if (title.isBlank()) tr("Ответ готов", "The answer is ready")
                else tr("Чат: $title", "Chat: $title")
            val n = Notification.Builder(context, DONE_CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(tr("Агент завершил работу", "Agent finished"))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setDefaults(Notification.DEFAULT_ALL)
                .build()
            runCatching { nm.notify(2, n) }
        }
    }
}
