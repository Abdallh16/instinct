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

/**
 * The Google AI Studio case: a prompt box that sits inside an open shadow root, below a long page of
 * links, in a contenteditable editor. The old snapshot skipped everything off-screen, never entered a
 * shadow root, and could be crowded out by page links; typing used textContent, which these editors ignore.
 */
@RunWith(AndroidJUnit4::class)
class PromptBoxTest {
    private lateinit var server: ServerSocket
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var browser: BrowserController

    private val links = (1..120).joinToString("") { "<a href=\"#l$it\">some page link number $it for the navigation area</a><br>" }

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

    private val studioPage = """<html><head><title>Studio</title>
        <meta name=viewport content="width=device-width, initial-scale=1"></head><body>
        <div id="links">$links</div>
        <div id="host"></div>
        <div id="echo">empty</div>
        <script>
          var host = document.getElementById('host');
          var root = host.attachShadow({ mode: 'open' });
          root.innerHTML = '<div id="p" role="textbox" contenteditable="true" aria-label="Prompt"></div>';
          var p = root.getElementById('p');
          p.addEventListener('input', function () {
            document.getElementById('echo').textContent = 'value:' + (p.innerText || p.textContent);
          });
        </script>
        </body></html>"""

    @Before fun setUp() {
        server = ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        serve(server) { path -> when (path.substringBefore('?')) {
            "/studio" -> studioPage
            else -> null
        } }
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
            browser.workspace = Workspace(File(act.filesDir, "ws-prompt"))
            ready.countDown()
        }
        ready.await()
        Thread.sleep(800)
    }

    @After fun tearDown() { server.close(); scenario.close() }

    private fun url(p: String) = "http://127.0.0.1:${server.localPort}$p"

    @Test fun snapshotFindsThePromptBoxInsideAShadowRootBelowTheFold() {
        browser.navigateAndWait(url("/studio"))
        val snap = browser.snapshot()
        val m = Regex("""\[(\d+)] textbox( "Prompt")?""").find(snap)
        assertTrue("the prompt box must be listed even though it is below the fold and in a shadow root:\n$snap", m != null)
        assertTrue("it should be marked as below the fold so the agent scrolls:\n$snap", snap.contains("below the fold"))
    }

    @Test fun typingLandsInTheShadowEditor() {
        browser.navigateAndWait(url("/studio"))
        val ref = Regex("""\[(\d+)] textbox""").find(browser.snapshot())?.groupValues?.get(1)?.toInt()
        assertTrue("no textbox in the snapshot", ref != null)
        val out = browser.typeText(ref!!, "hello from the agent")
        assertTrue(out, out.contains("Typed into [$ref]"))
        val echo = browser.readPageBlocking(20)
        assertTrue("the page never saw the typed text:\n$echo", echo.contains("value:hello from the agent"))
    }
}
