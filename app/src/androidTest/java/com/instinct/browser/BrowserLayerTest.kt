package com.instinct.browser

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** The browser layer: a stale ref must heal after the page re-renders, and action results must stay small. */
@RunWith(AndroidJUnit4::class)
class BrowserLayerTest {
    private lateinit var server: ServerSocket
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var browser: BrowserController

    private fun serve(s: ServerSocket, pages: (String) -> String?) = thread(isDaemon = true) {
        while (!s.isClosed) {
            val c: Socket = try { s.accept() } catch (_: Exception) { return@thread }
            thread(isDaemon = true) {
                try {
                    val line = c.getInputStream().bufferedReader().readLine() ?: return@thread
                    val path = line.split(" ").getOrElse(1) { "/" }
                    val body = pages(path) ?: "not found"
                    val bytes = body.toByteArray()
                    c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + bytes)
                    c.getOutputStream().flush(); c.close()
                } catch (_: Exception) { }
            }
        }
    }

    @Before fun setUp() {
        server = ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        serve(server) { path -> when (path.substringBefore('?')) {
            "/rerender" -> """<html><head><title>start</title><meta name=viewport content="width=device-width"></head><body>
                <h1>Ready</h1>
                <button id="c" onclick="document.title='clicked-ok'">Continue</button>
                <script>
                  window.__swap = function () {
                    var b = document.getElementById('c');
                    var n = b.cloneNode(true);
                    b.parentNode.replaceChild(n, b);
                  };
                </script>
                </body></html>"""
            "/copy" -> """<html><head><meta name=viewport content="width=device-width"></head><body>
                <textarea id="t">exec-code-42</textarea>
                <button id="a" onclick="navigator.clipboard.writeText('api-code-7')">Copy API</button>
                <button id="b" onclick="var t=document.getElementById('t');t.select();document.execCommand('copy')">Copy EXEC</button>
                </body></html>"""
            else -> null
        } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val ready = java.util.concurrent.CountDownLatch(1)
        scenario.onActivity { act ->
            val host = FrameLayout(act)
            val wv = WebView(act)
            host.addView(wv, ViewGroup.LayoutParams(-1, -1))
            act.setContentView(host)
            browser = BrowserController(wv, null) { popup, opened ->
                act.runOnUiThread { if (opened) host.addView(popup, ViewGroup.LayoutParams(-1, -1)) else host.removeView(popup) }
            }
            browser.workspace = Workspace(File(act.filesDir, "ws-layer"))
            ready.countDown()
        }
        ready.await()
        Thread.sleep(800)
    }

    @After fun tearDown() { server.close(); scenario.close() }

    private fun url(p: String) = "http://127.0.0.1:${server.localPort}$p"

    @Test fun staleRefHealsAfterThePageRerenders() {
        browser.navigateAndWait(url("/rerender"))
        val snap = browser.snapshot()
        val ref = Regex("""\[(\d+)] button "Continue"""").find(snap)?.groupValues?.get(1)?.toInt()
        assertTrue("no Continue button in:\n$snap", ref != null)
        // The site re-renders the button: the element the ref pointed at is detached now.
        browser.executeJavaScript("(function(){window.__swap();return 'ok'})()", 5)
        val out = browser.click(ref!!)
        assertTrue(out, out.contains("Clicked"))
        val title = browser.executeJavaScript("document.title", 5)
        assertTrue("the click never reached the re-rendered button (title=$title)\n$out", title.contains("clicked-ok"))
    }

    @Test fun actionResultsStaySmall() {
        browser.navigateAndWait(url("/rerender"))
        val snap = browser.snapshot()
        val ref = Regex("""\[(\d+)] button "Continue"""").find(snap)!!.groupValues[1].toInt()
        val out = browser.click(ref)
        assertTrue("an action result should say it is the brief view:\n$out", out.contains("brief view"))
        assertTrue("the brief view should not dump the whole page text", out.length < 4000)
    }

    @Test fun copyButtonsLandInTheInternalBufferNotOnHisClipboard() {
        var changes = 0
        val cm = ClipboardTools.manager(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)!!
        val l = android.content.ClipboardManager.OnPrimaryClipChangedListener { changes++ }
        scenario.onActivity { cm.addPrimaryClipChangedListener(l) }
        browser.navigateAndWait(url("/copy"))
        val snap = browser.snapshot()
        val api = Regex("""\[(\d+)] button "Copy API"""").find(snap)!!.groupValues[1].toInt()
        val ex = Regex("""\[(\d+)] button "Copy EXEC"""").find(snap)!!.groupValues[1].toInt()
        val (_, t1) = browser.copyViaClick(api)
        assertTrue("api copy not captured: $t1", t1 == "api-code-7")
        val snap2 = browser.snapshot()
        val ex2 = Regex("""\[(\d+)] button "Copy EXEC"""").find(snap2)!!.groupValues[1].toInt()
        val (_, t2) = browser.copyViaClick(ex2)
        assertTrue("exec copy not captured: $t2", t2 == "exec-code-42")
        Thread.sleep(500)
        assertTrue("the phone clipboard was changed $changes times", changes == 0)
    }
}
