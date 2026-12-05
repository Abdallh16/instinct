package com.instinct.browser

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/** Runs agent Python in its own process (":py") so a timeout or Stop can kill it without touching the app. */
class PythonService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("py").also { it.start() }
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    MSG_HELLO -> reply(msg, Message.obtain(null, MSG_HELLO, android.os.Process.myPid(), 0))
                    MSG_RUN -> {
                        val code = msg.data.getString("code").orEmpty()
                        val out = try {
                            if (!Python.isStarted()) Python.start(AndroidPlatform(this@PythonService))
                            val root = msg.data.getString("root").orEmpty().ifBlank { File(filesDir, "workspace").absolutePath }
                            Python.getInstance().getModule("sandbox").callAttr("run", code, root).toString()
                        } catch (e: Throwable) { """{"ok":false,"stdout":"","stderr":${org.json.JSONObject.quote("Python failed to start: " + e.javaClass.simpleName + ": " + e.message)}}""" }
                        reply(msg, Message.obtain(null, MSG_RESULT).apply { data = Bundle().apply { putString("json", out) } })
                    }
                }
            }
        })
    }

    private fun reply(to: Message, m: Message) { try { to.replyTo?.send(m) } catch (_: Exception) { } }
    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { thread.quitSafely(); super.onDestroy() }

    companion object { const val MSG_HELLO = 1; const val MSG_RUN = 2; const val MSG_RESULT = 3 }
}
