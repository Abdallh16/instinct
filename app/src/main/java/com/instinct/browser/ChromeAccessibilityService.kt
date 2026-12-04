package com.instinct.browser

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * User-enabled, restricted to Chrome (see accessibility_service_config.xml). Commands come in through the in-process
 * [instance]; there is no network endpoint and nothing is exported.
 */
class ChromeAccessibilityService : AccessibilityService() {
    private val engine = ChromeEngine()
    /** True only after chrome_open in this task: other tools refuse to act on a tab the user opened. */
    @Volatile var ownTab = false

    override fun onServiceConnected() { instance = this }
    fun resetTask() { ownTab = false }
    override fun onUnbind(intent: Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun chromeRoot() = rootInActiveWindow?.takeIf { (it.packageName?.toString() ?: "").let { p -> p.startsWith("com.android.chrome") || p.startsWith("com.chrome.") } }

    fun snapshot(): String = if (!ownTab) "Call chrome_open first (own tab only)." else engine.snapshot(chromeRoot()).let { if (chromeRoot() == null) "Chrome is not in front. Use chrome_open first." else it }

    /** Every visible text on the page (no element numbers), for copying content out of a Google page. */
    fun readText(): String {
        if (!ownTab) return "Call chrome_open first (own tab only)."
        val root = chromeRoot() ?: return "Chrome is not in front. Use chrome_open first."
        val t = engine.pageText(root)
        return if (t.isBlank()) "The page shows no readable text right now." else t
    }

    fun click(ref: Int): String {
        guard()?.let { return it }
        val err = engine.click(ref)
        if (err == null) { settle(); return "Clicked [$ref].\n" + snapshot() }
        if (err == "needs-gesture") {
            val b = engine.bounds(ref) ?: return "Unknown ref $ref."
            if (tap(b)) { settle(); return "Clicked [$ref] with a gesture.\n" + snapshot() }
            return "Could not click [$ref]."
        }
        return err
    }

    fun type(ref: Int, text: String): String { guard()?.let { return it }; return engine.setText(ref, text) ?: run { settle(); "Typed into [$ref].\n" + snapshot() } }
    fun enter(ref: Int?): String { guard()?.let { return it }; return engine.pressEnter(ref) ?: run { settle(); "Pressed Enter.\n" + snapshot() } }
    fun back(): String { guard()?.let { return it }; performGlobalAction(GLOBAL_ACTION_BACK); settle(); return "Went back.\n" + snapshot() }

    fun scroll(forward: Boolean): String {
        guard()?.let { return it }
        val err = engine.scroll(chromeRoot(), forward)
        if (err != null) {
            val dm = resources.displayMetrics
            val x = dm.widthPixels / 2; val h = dm.heightPixels
            swipe(x, if (forward) (h * 0.7).toInt() else (h * 0.3).toInt(), x, if (forward) (h * 0.3).toInt() else (h * 0.7).toInt())
        }
        settle()
        return "Scrolled ${if (forward) "down" else "up"}.\n" + snapshot()
    }

    /** Opens the URL in Chrome. Android 10 only allows this while Instinct is in front (or the user is in Chrome). */
    fun open(url: String): String {
        val safe = BrowserUrlPolicy.normalize(url) ?: return "URL rejected: only http and https."
        return try {
            // Always a NEW tab, so the user's open tabs are never reused.
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).setPackage("com.android.chrome")
                .putExtra("com.android.browser.application_id", "com.instinct.assistant.agent." + System.currentTimeMillis())
                .putExtra("create_new_tab", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ownTab = true
            Thread.sleep(2500); "Opened in Chrome: $safe\n" + snapshot()
        } catch (e: Exception) { "Could not open Chrome (${e.javaClass.simpleName}). Is Chrome installed?" }
    }

    fun returnToApp() { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) }

    private fun guard(): String? = if (!ownTab) "Call chrome_open first. I only work in my own new tab, never in the user's open tabs." else if (AgentService.stopRequested) "The user pressed Stop." else if (chromeRoot() == null) "Chrome is not in front. Use chrome_open first." else null
    private fun settle() { Thread.sleep(900) }
    private fun tap(b: Rect): Boolean = swipe(b.centerX(), b.centerY(), b.centerX(), b.centerY(), 60)

    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long = 350): Boolean {
        val p = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        val done = CountDownLatch(1); var ok = false
        val cb = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(g: GestureDescription?) { done.countDown() }
        }
        if (!dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build(), cb, null)) return false
        done.await(3, TimeUnit.SECONDS)
        return ok
    }

    companion object { @Volatile var instance: ChromeAccessibilityService? = null }
}
