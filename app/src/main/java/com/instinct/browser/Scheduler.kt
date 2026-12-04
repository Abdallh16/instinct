package com.instinct.browser

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class Sched(val id: Int, val atMs: Long, val title: String, val mode: String, val task: String, val session: String)

/** Tasks the chat scheduled for later. Kept in a small JSON blob (the caller persists it). */
class ScheduleStore(private var raw: String, private val save: (String) -> Unit) {
    private val items = mutableListOf<Sched>()
    init {
        try { val a = JSONArray(raw.ifBlank { "[]" }); for (i in 0 until a.length()) a.getJSONObject(i).let {
            items.add(Sched(it.getInt("id"), it.getLong("at"), it.optString("title"), it.optString("mode", "general"), it.getString("task"), it.optString("session"))) } } catch (_: Exception) { }
    }
    @Synchronized private fun persist() = save(JSONArray(items.map { JSONObject().put("id", it.id).put("at", it.atMs).put("title", it.title).put("mode", it.mode).put("task", it.task).put("session", it.session) }).toString())
    @Synchronized fun all(): List<Sched> = items.sortedBy { it.atMs }
    @Synchronized fun add(atMs: Long, title: String, mode: String, task: String, session: String): Sched {
        val s = Sched((items.maxOfOrNull { it.id } ?: 0) + 1, atMs, title, mode, task, session); items.add(s); persist(); return s
    }
    @Synchronized fun remove(id: Int): Boolean { val r = items.removeAll { it.id == id }; if (r) persist(); return r }
    @Synchronized fun due(now: Long): List<Sched> = items.filter { it.atMs <= now }.sortedBy { it.atMs }

    companion object {
        /** minutes from now, or a local "yyyy-MM-dd HH:mm" string. Returns epoch ms or null. */
        fun parseWhen(inMinutes: Int, at: String, now: Long, tz: TimeZone = TimeZone.getDefault()): Long? {
            if (inMinutes > 0) return now + inMinutes * 60_000L
            if (at.isBlank()) return null
            return try { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = tz; isLenient = false }.parse(at.trim())?.time } catch (_: Exception) { null }
        }
    }
}

object ScheduleTools {
    fun register(registry: ToolRegistry, store: ScheduleStore, arm: () -> Unit, now: () -> Long = { System.currentTimeMillis() }, session: () -> String) {
        val fmt = { ms: Long -> SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(ms) }
        registry.register(FunctionTool("schedule_task",
            "Schedule a task to run later in the background by a sub-agent. Give in_minutes (from now) OR at as local time 'yyyy-MM-dd HH:mm'. The task must be complete and self-contained. The alarm is restored after a reboot or an app update. If the phone killed the app, the task starts when the alarm fires (a notification brings you in) or when the app is opened.",
            Schema.obj(listOf("task"), "task" to Schema.str(), "title" to Schema.str(), "mode" to Schema.enum("browser", "general"),
                "in_minutes" to Schema.int(), "at" to Schema.str("local time yyyy-MM-dd HH:mm"))) { a ->
            val whenMs = ScheduleStore.parseWhen(a.optInt("in_minutes", 0), a.optString("at"), now())
            if (a.optString("task").isBlank()) ToolResult("task is required.")
            else if (whenMs == null || whenMs < now() - 60_000) ToolResult("Give a future time: in_minutes or at='yyyy-MM-dd HH:mm' (local).")
            else { val s = store.add(whenMs, a.optString("title").ifBlank { a.optString("task").take(30) }, a.optString("mode", "general"), a.optString("task"), session()); arm(); ToolResult("Scheduled #${s.id} for ${fmt(s.atMs)}.") }
        })
        registry.register(FunctionTool("list_schedules", "List scheduled tasks.", Schema.obj()) { _ ->
            ToolResult(store.all().ifEmpty { return@FunctionTool ToolResult("Nothing scheduled.") }.joinToString("\n") { "#${it.id} ${fmt(it.atMs)} [${it.mode}] ${it.title}" })
        })
        registry.register(FunctionTool("cancel_schedule", "Cancel a scheduled task.", Schema.obj(listOf("id"), "id" to Schema.int())) { a ->
            val r = store.remove(a.optInt("id", -1)); arm(); ToolResult(if (r) "Cancelled." else "No such schedule.")
        })
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = MainActivity.instance
        if (app != null) { app.runOnUiThread { app.runDue() }; return }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sched", "مهام مجدولة", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(77, Notification.Builder(ctx, "sched").setContentTitle("AI agent").setContentText("في مهمة مجدولة جاهزة. اضغط لتشغيلها.")
            .setSmallIcon(android.R.drawable.ic_popup_sync).setContentIntent(open).setAutoCancel(true).build())
    }
}
