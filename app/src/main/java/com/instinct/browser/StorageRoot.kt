package com.instinct.browser

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Where the agent keeps everything. He wants a real folder he can see on the phone, not the app's
 * private sandbox. On Android 10 (his J6) legacy shared storage still works, so the folder is
 * /sdcard/Download/AI agent: visible in any file manager and in the system Downloads app.
 * Android 11+ ignores that switch, so there it falls back to the app's external files dir, and only
 * if even that is unwritable to the old private folder.
 */
object StorageRoot {
    const val FOLDER = "AI agent"

    fun shared(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)

    fun external(ctx: Context): File? = ctx.getExternalFilesDir(null)?.let { File(it, FOLDER) }

    fun privateDir(ctx: Context): File = File(ctx.filesDir, "workspace")

    /** The best folder we can actually write to right now. */
    fun pick(ctx: Context): File {
        for (dir in listOfNotNull(shared(), external(ctx), privateDir(ctx))) {
            if (canWrite(dir)) return dir
        }
        return privateDir(ctx)
    }

    fun canWrite(dir: File): Boolean {
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) false
            else {
                val probe = File(dir, ".write-test")
                probe.writeText("ok")
                probe.delete()
                true
            }
        } catch (_: Exception) { false }
    }

    /** True when the folder is the shared one the user can browse. */
    fun isShared(dir: File): Boolean = try { dir.canonicalPath == shared().canonicalPath } catch (_: Exception) { false }

    /** One-time move of the old private workspace into the new folder, so nothing he made is lost. */
    fun migrate(ctx: Context, to: File) {
        val old = privateDir(ctx)
        try {
            if (!old.isDirectory || old.canonicalPath == to.canonicalPath) return
            old.copyRecursively(to, overwrite = false)
            File(to, "logs").deleteRecursively()
            File(to, ".migrated-from-private").writeText("ok")
        } catch (_: Exception) { }
    }

    /** Creates the folders the agent works in, so he sees the structure instead of one flat dump. */
    fun ensureFolders(root: File) {
        // The folder is visible to every app and file manager: no logs or secrets belong here.
        try { File(root, "logs").deleteRecursively() } catch (_: Exception) { }
        listOf("downloads", "files", "code", "notes", "data", "tools").forEach {
            try { File(root, it).mkdirs() } catch (_: Exception) { }
        }
        try {
            val readme = File(root, "README.txt")
            if (!readme.exists()) readme.writeText(
                "AI agent works here.\n" +
                "downloads/  what the agent downloaded from the web\n" +
                "files/      documents and anything it made for you\n" +
                "code/       scripts it writes and runs\n" +
                "notes/      its own notes and copied text\n" +
                "data/       databases and saved state\n" +
                "tools/      helper files it uses\n"
            )
        } catch (_: Exception) { }
    }

    /** Opens the folder in a file manager, if the phone has one that accepts the folder URI. */
    fun openIntent(ctx: Context, dir: File): android.content.Intent? {
        val path = dir.absolutePath
        val candidates = mutableListOf<android.content.Intent>()
        if (Build.VERSION.SDK_INT >= 29) {
            val docId = "primary:" + path.removePrefix(Environment.getExternalStorageDirectory().absolutePath + "/")
            candidates.add(
                android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(android.net.Uri.parse("content://com.android.externalstorage.documents/document/" + android.net.Uri.encode(docId)), "vnd.android.document/directory")
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
        candidates.add(
            android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(android.net.Uri.parse("file://" + path), "resource/folder")
        )
        for (i in candidates) {
            try { if (i.resolveActivity(ctx.packageManager) != null) return i } catch (_: Exception) { }
        }
        return null
    }
}
