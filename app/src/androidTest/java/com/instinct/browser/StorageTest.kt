package com.instinct.browser

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun memoryRememberRecallForgetAndRunLog() {
        val m = MemoryStore(ctx, "test_${System.nanoTime()}.db")
        m.remember("Home_City", "Fayoum")
        m.remember("home_city", "Cairo")
        assertEquals(listOf("home_city" to "Cairo"), m.facts())
        assertEquals(1, m.recall("cairo").size)
        assertEquals(0, m.recall("fayoum").size)
        val run = m.startRun("chat-1", "hello")
        m.logStep(run, 1, "browser_navigate", "{}", "ok")
        m.finishRun(run, "done")
        assertEquals(1, m.stepCount(run))
        assertTrue(m.forget("home_city")); assertFalse(m.forget("home_city"))
        m.close()
    }

    /** Grants a permission from the test process, the way adb does. */
    private fun grant(permission: String) {
        try {
            val pfd = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("pm grant ${ctx.packageName} $permission")
            java.io.FileInputStream(pfd.fileDescriptor).readBytes()
            pfd.close()
        } catch (_: Exception) { }
    }

    /**
     * His J6 runs Android 10, where the app can own a real folder under Download. With the storage
     * permission granted the workspace must land there, be writable, and keep its sub folders.
     */
    @Test fun agentFolderIsTheSharedDownloadFolderWhenThePermissionIsGranted() {
        if (android.os.Build.VERSION.SDK_INT > 29) return  // newer Android ignores legacy storage
        grant(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        grant(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        org.junit.Assume.assumeTrue("storage permission not granted in this run", granted)
        val dir = StorageRoot.pick(ctx)
        assertTrue("expected the shared folder, got ${dir.absolutePath}", StorageRoot.isShared(dir))
        assertTrue(dir.absolutePath, dir.absolutePath.endsWith("/Download/AI agent"))
        StorageRoot.ensureFolders(dir)
        for (sub in listOf("downloads", "files", "code", "notes", "data", "tools")) {
            assertTrue("missing $sub in ${dir.absolutePath}", java.io.File(dir, sub).isDirectory)
        }
        val ws = Workspace(dir)
        ws.write("downloads/probe.txt", "hello", append = false)
        assertEquals("hello", ws.read("downloads/probe.txt"))
        ws.delete("downloads/probe.txt")
    }

    @Test fun apiKeyIsEncryptedAtRestAndRoundTrips() {
        val prefs = ctx.getSharedPreferences("test_secret_${System.nanoTime()}", android.content.Context.MODE_PRIVATE)
        val s = SecretStore(prefs, "test_alias_${System.nanoTime()}")
        s.save("api_key", "nvapi-SECRET-123")
        val stored = prefs.getString("enc_api_key", "")!!
        assertTrue(stored.isNotEmpty() && !stored.contains("SECRET"))
        assertEquals("nvapi-SECRET-123", s.load("api_key"))
        s.save("api_key", "")
        assertEquals("", s.load("api_key"))
    }
}
