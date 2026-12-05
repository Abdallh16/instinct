package com.instinct.browser

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Client side: runs code in the :py process; on timeout or interrupt the process is killed (it restarts on the next call). */
class PythonRunner(context: Context) {
    /** The agent folder the sandbox works in (shared folder), set by the activity. */
    @Volatile var rootPath: String? = null
    private val ctx = context.applicationContext
    private val lock = Any()
    private var service: Messenger? = null
    private var pid = 0
    private var conn: ServiceConnection? = null
    @Volatile private var pending: CountDownLatch? = null
    @Volatile private var resultJson: String? = null

    private val replyHandler = Handler(Looper.getMainLooper()) { m ->
        when (m.what) {
            PythonService.MSG_HELLO -> { pid = m.arg1; helloLatch?.countDown() }
            PythonService.MSG_RESULT -> { resultJson = m.data.getString("json"); pending?.countDown() }
        }
        true
    }
    private val reply = Messenger(replyHandler)
    @Volatile private var helloLatch: CountDownLatch? = null

    private fun ensureBound(): Boolean {
        if (service != null) return true
        val connected = CountDownLatch(1)
        helloLatch = CountDownLatch(1)
        val c = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) { if (conn === this) { service = Messenger(b); connected.countDown() } }
            override fun onServiceDisconnected(n: ComponentName) { if (conn === this) { service = null; pending?.countDown() } }
        }
        conn = c
        if (!ctx.bindService(Intent(ctx, PythonService::class.java), c, Context.BIND_AUTO_CREATE)) return false
        if (!connected.await(10, TimeUnit.SECONDS)) return false
        service?.send(Message.obtain(null, PythonService.MSG_HELLO).apply { replyTo = reply })
        helloLatch?.await(5, TimeUnit.SECONDS)
        return true
    }

    private fun kill() {
        try { conn?.let { ctx.unbindService(it) } } catch (_: Exception) { }
        conn = null; service = null
        if (pid > 0) try { android.os.Process.killProcess(pid) } catch (_: Exception) { }
        pid = 0
    }

    /** Returns text for the model: stdout, stderr, or a timeout notice. */
    fun run(code: String, timeoutSec: Int): String = synchronized(lock) {
        try {
            val latch = CountDownLatch(1); pending = latch; resultJson = null
            var sent = false
            for (attempt in 1..4) {
                try {
                    if (!ensureBound()) { kill(); Thread.sleep(700); continue }
                    service!!.send(Message.obtain(null, PythonService.MSG_RUN).apply { data = Bundle().apply { putString("code", code); putString("root", rootPath.orEmpty()) }; replyTo = reply })
                    sent = true; break
                } catch (e: android.os.RemoteException) { kill(); Thread.sleep(700) }
            }
            if (!sent) return "Python is not available (service did not start)."
            if (!latch.await(timeoutSec.toLong().coerceIn(1, 120), TimeUnit.SECONDS)) { kill(); return "Timed out after ${timeoutSec}s: the Python process was killed. Make the script faster or smaller." }
            val j = resultJson ?: run { kill(); return "The Python process stopped unexpectedly." }
            val o = JSONObject(j)
            val sb = StringBuilder()
            if (o.optString("stdout").isNotEmpty()) sb.append(o.getString("stdout"))
            if (o.optString("stderr").isNotEmpty()) sb.append(if (sb.isNotEmpty()) "\n" else "").append("[stderr]\n").append(o.getString("stderr"))
            if (sb.isEmpty()) sb.append("(no output; use print() to see results)")
            (if (o.optBoolean("ok")) "" else "Script failed.\n") + sb.toString()
        } catch (e: InterruptedException) { kill(); Thread.currentThread().interrupt(); "Stopped." }
        catch (e: Exception) { kill(); "Python error: ${e.javaClass.simpleName}: ${e.message}" }
    }

    /** Runs a .py file from the app folder as a script, with argv, so code can live in a file instead of a message. */
    fun runFile(ws: Workspace, path: String, args: String, timeoutSec: Int): String {
        val f = ws.resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.isFile) return "Not a file: $path"
        if (f.length() > 1_000_000) return "Script is too large (${f.length()} bytes)."
        val argv = args.split(' ').filter { it.isNotBlank() }.joinToString(", ") { JSONObject.quote(it) }
        val code = "import sys\nsys.argv = [" + JSONObject.quote(ws.rel(f)) + (if (argv.isNotEmpty()) ", " + argv else "") + "]\n" + f.readText()
        return run(code, timeoutSec)
    }

    fun scriptTool(ws: Workspace) = FunctionTool("run_script",
        "Run a Python file from the app folder (standard library only, no network, no subprocess). The working folder is the app folder, so the script can read and write your other files. Use this to keep code in a file and run it, instead of pasting it into execute_python.",
        Schema.obj(listOf("path"), "path" to Schema.str("script file, e.g. code/main.py"), "args" to Schema.str("space separated arguments (optional)"),
            "timeout_sec" to Schema.int("default 30, max 60"))) { a ->
        ToolResult(runFile(ws, a.optString("path"), a.optString("args"), a.optInt("timeout_sec", 30).coerceIn(1, 60)))
    }

    fun tool() = FunctionTool("execute_python",
        "Run a Python 3.11 script (standard library only, no pip, no network, no subprocess). The working folder is the app folder (the visible folder on the phone), so you can read and write files created with file_write. Use print() to return results. Good for calculations, text/CSV/JSON processing and generating files. Max 60s.",
        Schema.obj(listOf("code"), "code" to Schema.str("the script"), "timeout_sec" to Schema.int("default 20, max 60"))) { a ->
        ToolResult(run(a.optString("code"), a.optInt("timeout_sec", 20).coerceIn(1, 60)))
    }
}
