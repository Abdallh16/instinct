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
