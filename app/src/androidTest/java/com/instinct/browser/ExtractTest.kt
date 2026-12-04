package com.instinct.browser

import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** The page-to-file bridge: a big code block must reach a file whole, and the clipboard must round-trip. */
@RunWith(AndroidJUnit4::class)
class ExtractTest {
    private lateinit var server: ServerSocket
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var browser: BrowserController
    private lateinit var ws: Workspace
    private val code = (1..400).joinToString("\n") { "print('line $it of a long generated script with some padding text')" }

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
            "/code" -> """<html><head><title>Code page</title><meta name=viewport content="width=device-width"></head><body>
                <h1>Generated</h1><p>Here is the code:</p>
                <pre id="out"><code>${code.replace("<", "&lt;")}</code></pre>
                </body></html>"""
            "/copy" -> """<html><head><title>Copy page</title><meta name=viewport content="width=device-width"></head><body>
                <pre id=c>${code.replace("<", "&lt;")}</pre>
                <button id=cp onclick="var r=document.createRange();r.selectNodeContents(document.getElementById('c'));var s=getSelection();s.removeAllRanges();s.addRange(r);document.execCommand('copy')">Copy code</button>
                </body></html>"""
            "/late" -> """<html><body><div id=box>loading</div>
                <script>setTimeout(function(){document.getElementById('box').textContent='ready now'},1500)</script></body></html>"""
            "/text" -> """<html><body><textarea id=t rows=8 cols=40></textarea>
                <button onclick="document.title='len-'+document.getElementById('t').value.length">Check</button></body></html>"""
            else -> null } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val ready = java.util.concurrent.CountDownLatch(1)
        scenario.onActivity { act ->
            activity = act
            val host = FrameLayout(act)
            val wv = WebView(act)
            host.addView(wv, ViewGroup.LayoutParams(-1, -1))
            act.setContentView(host)
            browser = BrowserController(wv, null) { popup, opened ->
                act.runOnUiThread { if (opened) host.addView(popup, ViewGroup.LayoutParams(-1, -1)) else host.removeView(popup) }
            }
            ws = Workspace(File(act.filesDir, "ws-test"))
            ws.delete("code")
            browser.workspace = ws
            ready.countDown()
        }
        ready.await()
        Thread.sleep(800)
    }

    @After fun tearDown() { server.close(); scenario.close() }

    private fun url(p: String) = "http://127.0.0.1:${server.localPort}$p"

    @Test fun extractsWholeCodeBlockToFile() {
        assumeTrue("WebView lacks DOCUMENT_START_SCRIPT", androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT))
        browser.navigateAndWait(url("/code"))
        val out = browser.extractToFile(ws, "code/big.py", null, null, "text", false)
        assertTrue(out, out.contains("code/big.py"))
        val saved = ws.read("code/big.py", 10_000_000)
        assertTrue("saved ${saved.length} chars", saved.contains("line 1 of a long generated script"))
        assertTrue("saved ${saved.length} chars", saved.contains("line 400 of a long generated script"))
        assertTrue("extraction reported a partial copy:\n$out", !out.contains("Stopped at the 4MB cap"))
    }

    @Test fun extractBySelectorTakesOnlyTheCode() {
        browser.navigateAndWait(url("/code"))
        val out = browser.extractToFile(ws, "code/only.py", null, "pre code", "text", false)
        assertTrue(out, out.contains("code/only.py"))
        val saved = ws.read("code/only.py", 10_000_000)
        assertTrue(saved, saved.startsWith("print('line 1"))
        assertTrue("should not include the heading", !saved.contains("Generated"))
    }

    @Test fun extractEditInfoPipeline() {
        browser.navigateAndWait(url("/code"))
        browser.extractToFile(ws, "code/run.py", null, "pre code", "text", false)
        val edited = ws.edit("code/run.py", "print('line 1 of", "print('LINE 1 of", false)
        assertTrue(edited, edited.startsWith("Edited"))
        assertTrue(ws.info("code/run.py").contains("400 lines"))
    }

    @Test fun clipboardRoundTrip() {
        val big = "x".repeat(5000) + "\nend"
        assertTrue(ClipboardTools.write(activity, big))
        val read = ClipboardTools.read(activity)
        assertTrue("clipboard came back null", read != null)
        assertTrue("clipboard length ${read!!.length}", read == big)
    }

    @Test fun pastePutsLongTextInTheField() {
        browser.navigateAndWait(url("/text"))
        val snap = browser.snapshot()
        val ref = Regex("""\[(\d+)] textbox""").find(snap)!!.groupValues[1].toInt()
        val text = "line\n".repeat(300)
        val out = browser.pasteInto(ref, text, { t -> ClipboardTools.write(activity, t) })
        assertTrue(out, out.contains("Field now holds"))
        val buttonRef = Regex("""\[(\d+)] button""").find(out)!!.groupValues[1].toInt()
        val after = browser.click(buttonRef)
        assertTrue(after, after.contains("len-1500"))
    }

    @Test fun copyButtonThenClipboardGivesTheWholeCode() {
        browser.navigateAndWait(url("/copy"))
        val snap = browser.snapshot()
        val ref = Regex("""\[(\d+)] button "Copy code"""").find(snap)!!.groupValues[1].toInt()
        browser.click(ref)
        Thread.sleep(600)
        val text = ClipboardTools.read(activity)
        assertTrue("the page's copy button did not reach the clipboard", text != null)
        assertTrue("clipboard has ${text!!.length} chars", text.contains("line 1 of a long generated script"))
        assertTrue("clipboard has ${text.length} chars", text.contains("line 400 of a long generated script"))
        ws.write("code/from-clipboard.py", text, false)
        assertTrue(ws.info("code/from-clipboard.py").contains("400 lines"))
    }

    @Test fun waitForWaitsForLateText() {
        browser.navigateAndWait(url("/late"))
        val out = browser.waitFor("ready now", null, 10)
        assertTrue(out, out.contains("Appeared after"))
        val miss = browser.waitFor("never appears here", null, 2)
        assertTrue(miss, miss.contains("Still not there"))
    }
}
