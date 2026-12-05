package com.instinct.browser

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** An app-private folder agents can use. Every path is resolved inside [root]; nothing outside it is reachable. */
class Workspace(val root: File, private val maxFileBytes: Long = 25L * 1024 * 1024, private val maxTotalBytes: Long = 300L * 1024 * 1024) {
    init { root.mkdirs() }
    private val canonicalRoot = root.canonicalFile

    /** Returns the file for a relative path, or null if it would leave the folder. */
    fun resolve(path: String): File? {
        val clean = path.trim().trimStart('/').ifEmpty { "." }
        val f = File(canonicalRoot, clean).canonicalFile
        return if (f == canonicalRoot || f.path.startsWith(canonicalRoot.path + File.separator)) f else null
    }
    fun rel(f: File) = f.canonicalFile.relativeTo(canonicalRoot).path.ifEmpty { "." }

    fun usedBytes(): Long = canonicalRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun list(path: String): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.exists()) return "Not found: $path"
        if (f.isFile) return "${rel(f)} (${f.length()} bytes)"
        val items = f.listFiles()?.sortedBy { it.name } ?: emptyList()
        if (items.isEmpty()) return "(empty folder)"
        return items.take(200).joinToString("\n") { (if (it.isDirectory) "[dir] " else "") + it.name + (if (it.isFile) " (${it.length()} bytes)" else "") }
    }

    fun read(path: String, maxChars: Int = 20000): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.isFile) return "Not a file: $path"
        if (f.length() > 2_000_000) return "File is too large to read as text (${f.length()} bytes)."
        val t = f.readText()
        return if (t.length > maxChars) t.take(maxChars) + "\n...[cut, ${t.length} chars total]" else t
    }

    /** Size, line count and a short hash, so the agent can see what it has without reading it. */
    fun info(path: String): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.exists()) return "Not found: $path"
        if (f.isDirectory) return "${rel(f)} is a folder. " + (f.listFiles()?.size ?: 0) + " items."
        val bytes = f.length()
        if (bytes > 4_000_000) return "${rel(f)}: $bytes bytes (too large to analyse here)"
        val t = f.readText()
        val lines = if (t.isEmpty()) 0 else t.count { it == '\n' } + (if (t.endsWith("\n")) 0 else 1)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
        return "${rel(f)}: $bytes bytes, $lines lines, ${t.length} chars, sha256:$sha\nfirst: ${t.lineSequence().firstOrNull()?.take(120).orEmpty()}"
    }

    /** Reads a slice by line, so a large file can be inspected without blowing up the model's context. */
    fun readLines(path: String, fromLine: Int, lines: Int, maxChars: Int = 20000): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.isFile) return "Not a file: $path"
        if (f.length() > 4_000_000) return "File is too large to read as text (${f.length()} bytes). Use execute_python or file_read with a slice of a smaller file."
        val all = f.readText().split('\n')
        val total = all.size
        val start = (fromLine - 1).coerceIn(0, maxOf(total - 1, 0))
        val count = if (lines <= 0) total - start else lines.coerceIn(1, 2000)
        val slice = all.subList(start, minOf(total, start + count)).joinToString("\n")
        val body = if (slice.length > maxChars) slice.take(maxChars) + "\n...[slice cut at $maxChars chars]" else slice
        return "[${rel(f)} lines ${start + 1}-${minOf(total, start + count)} of $total]\n$body"
    }

    /** Exact-text replacement: the agent's way to edit code it already wrote without rewriting the file. */
    fun edit(path: String, old: String, new: String, replaceAll: Boolean): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (!f.isFile) return "Not a file: $path"
        if (f.length() > 4_000_000) return "File is too large to edit this way (${f.length()} bytes)."
        if (old.isEmpty()) return "Refused: 'old' is empty. Use file_write with append=true to add text."
        val text = f.readText()
        var index = text.indexOf(old)
        if (index < 0) return "Not found in ${rel(f)}: ${old.take(80)}${if (old.length > 80) "..." else ""}. Read the file again and copy the exact text."
        var count = 0
        var at = index
        while (at >= 0 && count < 1000) { count++; at = text.indexOf(old, at + old.length) }
        if (count > 1 && !replaceAll) return "That text appears $count times in ${rel(f)}. Use a longer unique snippet, or pass all=true to replace every one."
        val line = text.take(index).count { it == '\n' } + 1
        val updated = if (replaceAll) text.replace(old, new) else text.replaceFirst(old, new)
        f.writeText(updated)
        return "Edited ${rel(f)}: replaced ${if (replaceAll) count else 1} occurrence(s) starting at line $line. File is now ${updated.length} chars."
    }

    fun write(path: String, content: String, append: Boolean): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (f == canonicalRoot || f.isDirectory) return "That path is a folder."
        if (content.length > maxFileBytes) return "Refused: content too large."
        if (usedBytes() + content.length > maxTotalBytes) return "Refused: app folder is full."
        f.parentFile?.mkdirs()
        if (append) f.appendText(content) else f.writeText(content)
        return "Wrote ${rel(f)} (${f.length()} bytes)"
    }

    fun mkdir(path: String): String { val f = resolve(path) ?: return "Refused: path is outside the app folder."; f.mkdirs(); return "Folder ready: ${rel(f)}" }

    fun delete(path: String): String {
        val f = resolve(path) ?: return "Refused: path is outside the app folder."
        if (f == canonicalRoot) return "Refused: cannot delete the app folder itself."
        if (!f.exists()) return "Not found: $path"
        return if (f.deleteRecursively()) "Deleted ${path}" else "Could not delete."
    }

    fun uniqueTarget(dir: String, name: String): File? {
        val safeName = name.substringAfterLast('/').replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").ifBlank { "download" }.take(120)
        val d = resolve(dir) ?: return null
        d.mkdirs()
        var f = File(d, safeName); var n = 1
        while (f.exists()) { f = File(d, safeName.substringBeforeLast('.', safeName) + "-$n" + (if (safeName.contains('.')) "." + safeName.substringAfterLast('.') else "")); n++ }
        return f
    }

    /** Saves a download stream into the folder with a size cap. */
    fun save(dir: String, name: String, input: java.io.InputStream): String {
        val target = uniqueTarget(dir, name) ?: return "Refused: bad folder."
        var total = 0L
        try {
            target.outputStream().use { out ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    total += n
                    if (total > maxFileBytes) { throw java.io.IOException("file is larger than ${maxFileBytes / 1024 / 1024}MB limit") }
                    out.write(buf, 0, n)
                }
            }
        } catch (e: Exception) { target.delete(); return "Download failed: ${e.message}" }
        return "Saved ${rel(target)} ($total bytes)"
    }
}

object FileTools {
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    fun register(registry: ToolRegistry, ws: Workspace, browser: (() -> BrowserController?)? = null) {
        fun t(name: String, desc: String, params: JSONObject, body: (JSONObject) -> String) =
            registry.register(FunctionTool(name, desc, params) { a -> ToolResult(body(a)) })
        t("download_file", "Download a file from an http(s) URL straight into the app folder (downloads/ by default). Use this instead of clicking download buttons when you have the link. Returns the saved path and size.",
            Schema.obj(listOf("url"), "url" to Schema.str("http or https link"), "name" to Schema.str("file name (optional)"), "folder" to Schema.str("folder, default downloads"))) { a ->
            val url = a.optString("url")
            val err = HttpPolicy.checkUrl(url)
            if (err != null) "Refused: $err" else try {
                http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 10)").build()).execute().use { r ->
                    if (!r.isSuccessful) "Download failed: HTTP ${r.code}" else {
                        val name = a.optString("name").ifBlank { android.webkit.URLUtil.guessFileName(url, r.header("Content-Disposition"), r.header("Content-Type")) }
                        ws.save(a.optString("folder").ifBlank { "downloads" }, name, r.body!!.byteStream())
                    }
                }
            } catch (e: Exception) { "Download failed: ${e.message?.take(120)}" }
        }
        t("file_list", "List files and folders in the app's private folder (path relative to it; empty = top).", Schema.obj(emptyList(), "path" to Schema.str())) { a -> ws.list(a.optString("path")) }
        t("file_read", "Read a text file from the app's private folder. For long files pass offset_line (1-based) and limit_lines to read a slice.",
            Schema.obj(listOf("path"), "path" to Schema.str(), "offset_line" to Schema.int("first line, 1-based"),
                "limit_lines" to Schema.int("how many lines (default all)"))) { a ->
            val off = a.optInt("offset_line", 1)
            if (off <= 1 && !a.has("limit_lines")) ws.read(a.optString("path")) else ws.readLines(a.optString("path"), off, a.optInt("limit_lines", 0)) }
        t("file_info", "Size, line count and hash of a file (or a folder listing), without reading the whole thing.",
            Schema.obj(listOf("path"), "path" to Schema.str())) { a -> ws.info(a.optString("path")) }
        t("file_edit", "Edit a file by exact text replacement (old -> new). Use for code changes instead of rewriting the whole file. Fails if 'old' is missing or not unique unless all=true.",
            Schema.obj(listOf("path", "old", "new"), "path" to Schema.str(), "old" to Schema.str("exact text to replace"),
                "new" to Schema.str("replacement text"), "all" to JSONObject().put("type", "boolean"))) { a ->
            ws.edit(a.optString("path"), a.optString("old"), a.optString("new"), a.optBoolean("all", false)) }
        t("file_write", "Create or overwrite a text file (folders are created). append=true adds to the end. Use for notes, scripts, analysis, drafts.",
            Schema.obj(listOf("path", "content"), "path" to Schema.str(), "content" to Schema.str(), "append" to JSONObject().put("type", "boolean"))) { a ->
            ws.write(a.optString("path"), a.optString("content"), a.optBoolean("append", false)) }
        t("file_mkdir", "Create a folder in the app's private folder.", Schema.obj(listOf("path"), "path" to Schema.str())) { a -> ws.mkdir(a.optString("path")) }
        t("file_delete", "Delete a file or folder from the app's private folder.", Schema.obj(listOf("path"), "path" to Schema.str())) { a -> ws.delete(a.optString("path")) }
        t("file_download", "Download an http(s) URL into the app's private folder (default folder downloads/). Max 25MB.",
            Schema.obj(listOf("url"), "url" to Schema.str(), "folder" to Schema.str(), "name" to Schema.str())) { a ->
            val url = BrowserUrlPolicy.normalize(a.optString("url")) ?: return@t "URL rejected: only http and https."
            try {
                val req = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36").build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) "Download failed: HTTP ${r.code}"
                    else ws.save(a.optString("folder", "downloads").ifBlank { "downloads" }, a.optString("name").ifBlank { url.substringBefore('?').substringAfterLast('/') }, r.body!!.byteStream())
                }
            } catch (e: Exception) { "Download failed: ${e.javaClass.simpleName}: ${e.message}" }
        }
        if (browser != null) t("browser_upload_file", "Prepare a file from the app's private folder for the NEXT file picker on the page. Then click the page's upload button or file input (browser_click) and the file is attached. Uploading publishes data: ask the user to confirm first (ask_human kind=confirm) unless they already told you to upload it.",
            Schema.obj(listOf("path"), "path" to Schema.str())) { a ->
            val f = ws.resolve(a.optString("path"))
            if (f == null || !f.isFile) "File not found in the app folder: ${a.optString("path")}"
            else { browser()?.stagedUpload = f; "Staged ${ws.rel(f)}. Now click the upload button/input on the page." }
        }
    }
}
