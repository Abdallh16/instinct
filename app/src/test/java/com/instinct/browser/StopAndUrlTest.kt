package com.instinct.browser

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class StopAndUrlTest {
    @Test fun plainWordsBecomeGoogleSearch() {
        assertTrue(BrowserUrlPolicy.resolve("قطط لطيفة")!!.startsWith("https://www.google.com/search?q="))
        assertTrue(BrowserUrlPolicy.resolve("cats")!!.contains("search?q=cats"))
    }
    @Test fun urlsStayUrls() {
        assertEquals("https://example.com", BrowserUrlPolicy.resolve("example.com"))
        assertEquals("http://localhost:8080", BrowserUrlPolicy.resolve("http://localhost:8080"))
        assertEquals(null, BrowserUrlPolicy.resolve("javascript:alert(1)").takeIf { it?.startsWith("javascript") == true })
    }
    @Test fun cancelInterruptsHangingRequestQuickly() {
        val server = ServerSocket(0)
        thread(isDaemon = true) { try { server.accept().getInputStream().read(ByteArray(10)); Thread.sleep(60000) } catch (_: Exception) {} }
        val api = ProviderApi()
        var err: Exception? = null
        val t = thread { try { api.postChat("http://127.0.0.1:${server.localPort}/v1/chat/completions", "k", JSONObject()) } catch (e: Exception) { err = e } }
        Thread.sleep(800)
        val start = System.currentTimeMillis()
        api.cancel(); t.join(3000)
        assertTrue("still running", !t.isAlive)
        assertTrue(System.currentTimeMillis() - start < 2500)
        assertTrue(err != null)
        server.close()
    }
}
