package com.instinct.browser

import android.graphics.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromeFormatterTest {
    private fun n(text: String = "", cls: String = "android.view.View", click: Boolean = false, edit: Boolean = false, pw: Boolean = false, hint: String = "", id: String = "") =
        NodeLite(cls, text, "", hint, id, click, edit, false, null, pw, Rect(0, 0, 100, 40))

    @Test fun passwordIsHiddenAndSensitive() {
        val out = ChromeSnapshotFormatter.format(listOf(n(text = "hunter2", edit = true, pw = true)))
        assertFalse(out, out.contains("hunter2")); assertTrue(out, out.contains("hidden"))
    }
    @Test fun otpFieldsAreSensitive() {
        assertTrue(ChromeSnapshotFormatter.isSensitive(n(edit = true, hint = "Enter verification code")))
        assertFalse(ChromeSnapshotFormatter.isSensitive(n(edit = true, hint = "Search")))
    }
    @Test fun refsOnlyOnInteractive() {
        val out = ChromeSnapshotFormatter.format(listOf(n(text = "Title"), n(text = "Go", cls = "android.widget.Button", click = true)))
        assertTrue(out, out.contains("[1] button \"Go\"")); assertFalse(out.contains("[2]"))
    }
    @Test fun capsNodes() {
        assertTrue(ChromeSnapshotFormatter.select((1..400).map { n(text = "t$it") }).size == 150)
    }
}
