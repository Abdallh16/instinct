package com.instinct.browser

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Runs the real WebView on the emulator against local pages that reproduce the login problems. */
@RunWith(AndroidJUnit4::class)
class BrowserControllerTest {
    private lateinit var server: ServerSocket
    private lateinit var server2: ServerSocket
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var browser: BrowserController
    private lateinit var host: FrameLayout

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
        server2 = ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        val p2 = server2.localPort
        serve(server2) { path -> when (path.substringBefore('?')) {
            "/inner" -> "<html><body><p>inner frame</p><input name='fe' placeholder='Frame email'><button onclick=\"document.title='frame-clicked'\">Frame go</button></body></html>"
            else -> null } }
        serve(server) { path -> when (path.substringBefore('?')) {
            "/main" -> """<html><head><title>Main</title><meta name=viewport content="width=device-width"></head><body>
                <h1>Test site</h1>
                <button id=o onclick="window.open('/popup','login')">Open login</button>
                <button id=t onclick="document.getElementById('r').textContent = event.isTrusted ? 'TRUSTED CLICK OK' : 'untrusted blocked'">Trusted only</button>
                <button id=a onclick="alert('hello dialog')">Show alert</button>
                <select id=s onchange="document.getElementById('r').textContent='picked '+this.value"><option value=a>Alpha</option><option value=b>Beta</option></select>
                <input type=email placeholder="Main email">
                <p id=r>none</p>
                <iframe src="http://localhost:$p2/inner" width=300 height=140></iframe>
                </body></html>"""
            "/covered" -> """<html><head><title>Start</title><meta name=viewport content="width=device-width"></head><body>
                <button id=b onclick="document.title='covered-clicked'">Hidden target</button>
                <div style="position:fixed;left:0;top:0;width:100%;height:100%;z-index:9;background:rgba(0,0,0,0.01)"></div>
                <p style="margin-top:2000px">end</p></body></html>"""
            "/popup" -> """<html><head><title>Popup</title></head><body><h2>Sign in popup</h2>
                <input type=email placeholder="Email"><button onclick="window.close()">Sign in</button></body></html>"""
            else -> null } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val ready = java.util.concurrent.CountDownLatch(1)
        scenario.onActivity { act ->
            host = FrameLayout(act)
            val wv = WebView(act)
            host.addView(wv, ViewGroup.LayoutParams(-1, -1))
            act.setContentView(host)
            browser = BrowserController(wv, null) { popup, opened ->
                act.runOnUiThread { if (opened) host.addView(popup, ViewGroup.LayoutParams(-1, -1)) else host.removeView(popup) }
            }
            ready.countDown()
        }
        ready.await()
        Thread.sleep(800)
    }

    @After fun tearDown() { server.close(); server2.close(); scenario.close() }

    private fun url(p: String) = "http://127.0.0.1:${server.localPort}$p"
    private fun refOf(snapshot: String, role: String, label: String): Int {
        val m = Regex("""\[(\d+)] $role "[^"]*$label[^"]*"""").find(snapshot)
        assertTrue("no $role '$label' in snapshot:\n$snapshot", m != null)
        return m!!.groupValues[1].toInt()
    }

    @Test fun snapshotListsNumberedElementsIncludingIframe() {
        assumeTrue("WebView lacks DOCUMENT_START_SCRIPT (old emulator WebView)", androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
        val s = browser.navigateAndWait(url("/main"))
        assertTrue(s, s.contains("Interactive elements"))
        refOf(s, "button", "Open login"); refOf(s, "textbox", "Main email")
        assertTrue("iframe elements missing:\n$s", s.contains("Frame email") && s.contains("(iframe)"))
    }

    @Test fun clickFallsBackWhenElementIsCovered() {
        val s = browser.navigateAndWait(url("/covered"))
        val out = browser.click(refOf(s, "button", "Hidden target"))
        assertTrue(out, out.contains("js-click") && out.contains("Title: covered-clicked"))
    }

    @Test fun realTapIsTrusted() {
        val s = browser.navigateAndWait(url("/main"))
        val after = browser.click(refOf(s, "button", "Trusted only"))
        assertTrue(after, after.contains("TRUSTED CLICK OK"))
    }

    @Test fun popupOpensAndCanBeUsedAndCloses() {
        val s = browser.navigateAndWait(url("/main"))
        val after = browser.click(refOf(s, "button", "Open login"))
        Thread.sleep(1500)
        assertEquals(1, browser.popupCount())
        val ps = browser.snapshot()
        assertTrue(ps, ps.contains("Sign in popup"))
        val typed = browser.typeText(refOf(ps, "textbox", "Email"), "a@b.com")
        val done = browser.click(refOf(typed, "button", "Sign in"))
        Thread.sleep(1200)
        assertEquals(0, browser.popupCount())
        val back = browser.snapshot()
        assertTrue(back, back.contains("Test site"))
    }

    @Test fun typesIntoCrossOriginIframe() {
        assumeTrue("WebView lacks DOCUMENT_START_SCRIPT (old emulator WebView)", androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
        val s = browser.navigateAndWait(url("/main"))
        val after = browser.typeText(refOf(s, "textbox", "Frame email"), "frame@x.com")
        assertTrue(after, after.contains("frame@x.com"))
        val clicked = browser.click(refOf(after, "button", "Frame go"))
        assertTrue(clicked, clicked.contains("Frame go"))
    }

    @Test fun selectAndDialog() {
        val s = browser.navigateAndWait(url("/main"))
        val sel = browser.selectOption(refOf(s, "select", ""), "Beta")
        assertTrue(sel, sel.contains("picked b"))
        val al = browser.click(refOf(sel, "button", "Show alert"))
        assertTrue(al, al.contains("hello dialog"))
    }

    @Test fun screenshotProducesJpeg() {
        browser.navigateAndWait(url("/main"))
        Thread.sleep(500)
        val img = browser.screenshotBase64()
        assertTrue("screenshot is null", img != null)
        val bytes = android.util.Base64.decode(img, android.util.Base64.DEFAULT)
        assertTrue("too small: ${bytes.size}", bytes.size > 2000)
        assertTrue("not a JPEG", bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
    }

    @Test fun userAgentDoesNotAnnounceWebView() {
        browser.navigateAndWait(url("/main"))
        val ua = browser.executeJavaScript("navigator.userAgent")
        assertTrue(ua, !ua.contains("; wv"))
    }
}
