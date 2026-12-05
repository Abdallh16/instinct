package com.instinct.browser

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small rolling log (workspace/logs/agent.log) so slow or hung steps can be diagnosed on a real device. */
object DebugLog {
    @Volatile private var file: File? = null
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun init(filesDir: File) {
        try { File(filesDir, "workspace/logs").deleteRecursively() } catch (_: Exception) { }
        val d = File(filesDir, "private-logs"); d.mkdirs()
        file = File(d, "agent.log")
    }

    @Synchronized fun log(msg: String) {
        val f = file ?: return
        try {
            if (f.length() > 400_000) { val t = f.readText().takeLast(150_000); f.writeText(t) }
            f.appendText("${fmt.format(Date())} [${Thread.currentThread().name.take(14)}] $msg\n")
        } catch (_: Exception) { }
    }

    fun tail(chars: Int = 6000): String = try { file?.readText()?.takeLast(chars).orEmpty() } catch (_: Exception) { "" }
}
