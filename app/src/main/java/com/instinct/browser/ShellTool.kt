package com.instinct.browser

import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * A small bounded shell for the agent, working inside the app folder as the app user (no root).
 * It cannot reach other apps or phone-wide settings; Python already had the same file power.
 */
object ShellTool {
    private val denied = Regex("(^|[;&|\\s])(su|sudo|reboot|shutdown|pm|am|settings|svc|monkey|input)(\\s|$)")

    fun tool(ws: Workspace): Tool = FunctionTool(
        "run_shell",
        "Run a shell command inside the app folder: sh with the phone's toybox tools (ls, cat, head, tail, grep, sed, awk, wc, find, cp, mv, rm, mkdir, unzip). Use it for quick file work; use execute_python for logic. Runs as the app user, no root, no network. Max 30s, output cut at 20k chars.",
        Schema.obj(listOf("command"), "command" to Schema.str("the command line, e.g. grep -n TODO code/main.py"),
            "timeout_sec" to Schema.int("default 20, max 30"))) { a ->
        ToolResult(run(ws, a.optString("command"), a.optInt("timeout_sec", 20)))
    }

    fun run(ws: Workspace, command: String, timeoutSec: Int): String {
        val cmd = command.trim()
        if (cmd.isEmpty()) return "Error: command is empty."
        if (denied.containsMatchIn(" $cmd ")) return "Refused: that command touches the phone or other apps. Only the app folder is allowed."
        val dir = ws.resolve(".") ?: return "Workspace unavailable."
        return try {
            val pb = ProcessBuilder("/system/bin/sh", "-c", cmd)
            pb.directory(dir)
            pb.redirectErrorStream(true)
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = dir.absolutePath
            val p = pb.start()
            val out = StringBuilder()
            val cap = 20000
            var truncated = false
            val reader = Thread {
                try {
                    p.inputStream.bufferedReader().use { r ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = r.read(buf)
                            if (n < 0) break
                            if (out.length < cap) out.append(buf, 0, minOf(n, cap - out.length)) else truncated = true
                        }
                    }
                } catch (_: Exception) { }
            }
            reader.isDaemon = true
            reader.start()
            val done = p.waitFor(timeoutSec.toLong().coerceIn(1, 30), TimeUnit.SECONDS)
            if (!done) {
                p.destroyForcibly()
                return "Timed out after ${timeoutSec}s and was killed. Output so far:\n" + out.toString().take(cap)
            }
            reader.join(1500)
            val text = out.toString()
            "exit ${p.exitValue()}\n" + (if (text.isBlank()) "(no output)" else text) +
                (if (truncated) "\n...[output cut at $cap chars]" else "")
        } catch (e: Exception) { "Shell failed: ${e.javaClass.simpleName}: ${e.message}" }
    }
}
