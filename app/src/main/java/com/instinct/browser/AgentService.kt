package com.instinct.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager

/** Keeps the process alive while the agent works in the background. Started and stopped by MainActivity. */
class AgentService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRequested = true
            try { stopHook?.invoke() } catch (_: Exception) { }
            return START_NOT_STICKY
        }
        stopRequested = false
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI Dopamine", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("AI Dopamine شغال")
            .setContentText(intent?.getStringExtra("text") ?: "بنفذ مهمتك في المتصفح")
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "إيقاف", stop).build())
            .setOngoing(true).build()
        startForeground(1, n)
        if (wake == null && !intent?.getBooleanExtra("idle", false).let { it == true }) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aidopamine:agent").apply { acquire(30 * 60 * 1000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { wake?.let { if (it.isHeld) it.release() } } catch (_: Exception) { }
        wake = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "agent_run"
        const val ACTION_STOP = "com.instinct.assistant.STOP"
        @Volatile var stopRequested = false
        /** Set by MainActivity: the notification Stop button runs the same stop as the in-app button. */
        @Volatile var stopHook: (() -> Unit)? = null

        fun start(ctx: Context, text: String, idle: Boolean = false) {
            ctx.startForegroundService(Intent(ctx, AgentService::class.java).putExtra("text", text).putExtra("idle", idle))
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, AgentService::class.java)) }
    }
}
