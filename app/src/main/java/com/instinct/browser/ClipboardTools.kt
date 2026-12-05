package com.instinct.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONObject

/**
 * Bridge between the agent and the Android clipboard. Android 10 only lets the focused app read the
 * clipboard, so a read can legitimately come back empty while another app is in front; the tool says
 * so instead of pretending the clipboard is empty.
 */
object ClipboardTools {
    /**
     * His clipboard is his. When the agent has to use it (a site's Copy button, a paste into a page),
     * this remembers what was there and puts it back exactly as it was.
     */
    class Scope(private val ctx: Context?) : AutoCloseable {
        private val cm = manager(ctx)
        private val previous: ClipData? = try { cm?.primaryClip } catch (_: Exception) { null }
        override fun close() {
            val c = cm ?: return
            val p = previous ?: return
            try { c.setPrimaryClip(p) } catch (_: Exception) { }
        }
    }

    fun manager(ctx: Context?): ClipboardManager? =
        ctx?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /** Puts text on the clipboard. Returns false when there is no clipboard service. */
    fun write(ctx: Context?, text: String): Boolean {
        val cm = manager(ctx) ?: return false
        return try {
            cm.setPrimaryClip(ClipData.newPlainText("AI agent", text))
            true
        } catch (_: Exception) { false }
    }

    /** The clipboard's text, or null when it is empty or the app is not allowed to read it. */
    fun read(ctx: Context?): String? {
        val cm = manager(ctx) ?: return null
        val clip = try { cm.primaryClip } catch (_: Exception) { null } ?: return null
        if (clip.itemCount == 0) return null
        val parts = (0 until clip.itemCount).mapNotNull { i ->
            try { clip.getItemAt(i).coerceToText(ctx)?.toString() } catch (_: Exception) { null }
        }.filter { it.isNotBlank() }
        return if (parts.isEmpty()) null else parts.joinToString("\n")
    }

    fun register(registry: ToolRegistry, ws: Workspace, context: () -> Context?, confirm: (String) -> Boolean = { true }) {
        fun t(name: String, desc: String, params: JSONObject, body: (JSONObject) -> String) =
            registry.register(FunctionTool(name, desc, params) { a -> ToolResult(body(a)) })

        t("clipboard_read",
            "Read the user's own phone clipboard into a file. This is HIS clipboard, not your storage: the app asks him first. Prefer browser_extract, which reads the page directly and never touches his clipboard.",
            Schema.obj(emptyList(), "path" to Schema.str("file to save into (default notes/clip-<time>.txt)"))) { a ->
            if (!confirm("الوكيل عايز يقرأ الحافظة بتاعتك (اللي نسخته من أي تطبيق). توافق؟")) return@t "The user did not allow reading his clipboard. Use browser_extract on the page instead, or ask him to paste the text."
            val text = read(context())
            if (text == null) {
                "The clipboard is empty, or Android is hiding it because another app is in front. Bring AI agent back to the front and try again. If it is still empty, the page's Copy button may not have worked: use browser_extract on the code block instead."
            } else {
                val path = a.optString("path").ifBlank { "clipboard/clip-" + System.currentTimeMillis() + ".txt" }
                val saved = ws.write(path, text, append = false)
                val lines = text.count { it == '\n' } + 1
                "Clipboard: ${text.length} chars, $lines lines. $saved\nFirst lines:\n" + text.take(600) +
                    (if (text.length > 900) "\n...\nLast lines:\n" + text.takeLast(300) else "") +
                    "\nRead it in slices with file_read, or process it with execute_python."
            }
        }

        t("clipboard_write",
            "Put text (or a whole file from the app folder) on the phone's clipboard. This replaces whatever the user had copied, so only use it when he asked for it, or when you must paste into a page that ignores typing (browser_paste already handles that case).",
            Schema.obj(emptyList(), "text" to Schema.str("text to copy"), "path" to Schema.str("or a file to copy instead"))) { a ->
            val fromFile = a.optString("path").ifBlank { "" }
            val text = if (fromFile.isNotEmpty()) {
                val f = ws.resolve(fromFile)
                if (f == null || !f.isFile) return@t "File not found in the app folder: $fromFile"
                if (f.length() > 2_000_000) return@t "File is too large for the clipboard (${f.length()} bytes)."
                f.readText()
            } else a.optString("text")
            if (text.isEmpty()) "Nothing to copy: pass text or path."
            else if (write(context(), text)) "Copied ${text.length} chars to the clipboard." else "Clipboard unavailable."
        }
    }
}
