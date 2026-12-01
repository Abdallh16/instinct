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
        t("file_list", "List files and folders in the app's private folder (path relative to it; empty = top).", Schema.obj(emptyList(), "path" to Schema.str())) { a -> ws.list(a.optString("path")) }
        t("file_read", "Read a text file from the app's private folder.", Schema.obj(listOf("path"), "path" to Schema.str())) { a -> ws.read(a.optString("path")) }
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
