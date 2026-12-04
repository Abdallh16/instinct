package com.instinct.browser

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Re-arms the next scheduled task after a reboot or an app update, so schedules no longer need the app opened first. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = ctx.getSharedPreferences("instinct", Context.MODE_PRIVATE)
        val store = ScheduleStore(prefs.getString("schedules", "") ?: "") { prefs.edit().putString("schedules", it).apply() }
        val next = store.all().firstOrNull() ?: return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, ScheduleReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(next.atMs, System.currentTimeMillis() + 2000), pi) } catch (_: Exception) { }
    }
}
