package com.instinct.browser

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo

/** Plain description of one accessibility node, so filtering and redaction can be unit tested. */
data class NodeLite(
    val cls: String, val text: String, val desc: String, val hint: String, val viewId: String,
    val clickable: Boolean, val editable: Boolean, val scrollable: Boolean, val checked: Boolean?,
    val password: Boolean, val bounds: Rect, val sized: Boolean = true
)

object ChromeSnapshotFormatter {
    private val sensitive = Regex("password|passcode|otp|one.?time|verification code|security code|card number|cvv|cvc|ssn|كلمة|رمز|كود|بطاقة", RegexOption.IGNORE_CASE)

    fun role(n: NodeLite): String = when {
        n.password -> "password"
        n.editable -> "textbox"
        n.cls.endsWith("Button") -> "button"
        n.cls.endsWith("CheckBox") -> "checkbox"
        n.cls.endsWith("RadioButton") -> "radio"
        n.cls.endsWith("Switch") -> "switch"
        n.cls.endsWith("Spinner") -> "select"
        n.cls.endsWith("EditText") -> "textbox"
        n.cls.endsWith("Image") || n.cls.endsWith("ImageView") -> "image"
        n.clickable -> "clickable"
        n.scrollable -> "scrollable"
        else -> "text"
    }

    fun isSensitive(n: NodeLite) = n.password || sensitive.containsMatchIn(n.hint) || sensitive.containsMatchIn(n.desc) || (n.editable && sensitive.containsMatchIn(n.viewId))

    fun label(n: NodeLite): String = (n.text.ifBlank { n.desc }.ifBlank { n.hint }).replace(Regex("\\s+"), " ").trim().take(80)

    /** Returns the nodes worth showing (and the refs they map to). Interactive nodes get a ref; plain text is listed without one. */
    fun select(nodes: List<NodeLite>, max: Int = 150): List<NodeLite> =
        nodes.filter { n ->
            val visible = n.sized
            visible && (n.clickable || n.editable || n.scrollable || label(n).isNotEmpty())
        }.take(max)

    fun format(nodes: List<NodeLite>): String {
        val sb = StringBuilder()
        var ref = 1
        for (n in nodes) {
            val interactive = n.clickable || n.editable || n.scrollable
            val lbl = label(n)
            if (interactive) sb.append('[').append(ref++).append("] ") else sb.append("    ")
            sb.append(role(n))
            if (isSensitive(n)) {
                if (lbl.isNotEmpty() && !n.password) sb.append(" \"").append(lbl.take(30)).append('"')
                sb.append(" (hidden: sensitive field, the user must fill it)")
            } else if (lbl.isNotEmpty()) sb.append(" \"").append(lbl).append('"')
            if (n.checked != null) sb.append(if (n.checked) " [checked]" else " [unchecked]")
            sb.append('\n')
        }
        return sb.toString()
    }

    /** Refs are assigned to interactive nodes in order, matching [format]. */
    fun interactiveIndexes(nodes: List<NodeLite>): List<Int> =
        nodes.withIndex().filter { it.value.clickable || it.value.editable || it.value.scrollable }.map { it.index }
}

/** Works on any accessibility window root. The service passes Chrome's root; tests pass their own app's root. */
class ChromeEngine {
    private var nodes: List<AccessibilityNodeInfo> = emptyList()
    private var lite: List<NodeLite> = emptyList()
    private var interactive: List<Int> = emptyList()

    fun snapshot(root: AccessibilityNodeInfo?): String {
        if (root == null) return "No window to read. Is Chrome open and in front?"
        val all = mutableListOf<AccessibilityNodeInfo>()
        collect(root, all, 0)
        val infos = all.map { toLite(it) }
        val keep = ChromeSnapshotFormatter.select(infos)
        val keepIdx = infos.indices.filter { infos[it] in keep }.take(keep.size)
        nodes = keepIdx.map { all[it] }
        lite = keepIdx.map { infos[it] }
        interactive = ChromeSnapshotFormatter.interactiveIndexes(lite)
        val urlBar = infos.firstOrNull { it.viewId.endsWith("url_bar") }?.text.orEmpty()
        return "Chrome page (accessibility view). URL bar: ${urlBar.take(200)}\nElements (use the number as ref):\n" + ChromeSnapshotFormatter.format(lite)
    }

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
        if (out.size > 600 || depth > 60) return
        if (n.isVisibleToUser) out.add(n)
        for (i in 0 until n.childCount) { n.getChild(i)?.let { collect(it, out, depth + 1) } }
    }

    private fun toLite(n: AccessibilityNodeInfo): NodeLite {
        val r = Rect(); n.getBoundsInScreen(r)
        return NodeLite(n.className?.toString().orEmpty(), n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(),
            if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else "", n.viewIdResourceName.orEmpty(),
            n.isClickable, n.isEditable, n.isScrollable, if (n.isCheckable) n.isChecked else null, n.isPassword, r, r.width() > 1 && r.height() > 1)
    }

    /** All visible text on the page in reading order, skipping sensitive fields. */
    fun pageText(root: AccessibilityNodeInfo?, cap: Int = 200000): String {
        if (root == null) return ""
        val sb = StringBuilder()
        walkText(root, sb, 0, cap)
        return sb.toString()
    }

    private fun walkText(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int, cap: Int) {
        if (sb.length >= cap || depth > 80) return
        if (n.isVisibleToUser) {
            val l = toLite(n)
            if (!ChromeSnapshotFormatter.isSensitive(l)) {
                val t = (n.text?.toString().orEmpty().ifBlank { n.contentDescription?.toString().orEmpty() }).trim()
                if (t.isNotEmpty()) {
                    if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
                    sb.append(t)
                }
            }
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walkText(it, sb, depth + 1, cap) }
    }

    private fun node(ref: Int): AccessibilityNodeInfo? = interactive.getOrNull(ref - 1)?.let { nodes.getOrNull(it) }
    private fun liteOf(ref: Int): NodeLite? = interactive.getOrNull(ref - 1)?.let { lite.getOrNull(it) }

    fun bounds(ref: Int): Rect? = liteOf(ref)?.bounds

    /** Semantic click (node or nearest clickable ancestor). Returns null on success or an error text. */
    fun click(ref: Int): String? {
        val n = node(ref) ?: return "Unknown ref $ref (refs only exist for the latest snapshot). Take a new snapshot."
        n.refresh()
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return null
            cur = cur.parent; hops++
        }
        return "needs-gesture"
    }

    fun setText(ref: Int, text: String): String? {
        val n = node(ref) ?: return "Unknown ref $ref. Take a new snapshot."
        val l = liteOf(ref)!!
        if (ChromeSnapshotFormatter.isSensitive(l)) return "Refused: this is a sensitive field (password, code or card). Ask the user to fill it with ask_human."
        if (!l.editable) return "Element $ref is not a text field."
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return if (n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) null else "The field refused the text."
    }

    fun scroll(root: AccessibilityNodeInfo?, forward: Boolean): String? {
        val target = nodes.firstOrNull { it.isScrollable } ?: root?.let { findScrollable(it) } ?: return "needs-gesture"
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return if (target.performAction(action)) null else "needs-gesture"
    }

    private fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isScrollable) return n
        for (i in 0 until n.childCount) { n.getChild(i)?.let { c -> findScrollable(c)?.let { return it } } }
        return null
    }

    fun pressEnter(ref: Int?): String? {
        val n = (ref?.let { node(it) }) ?: nodes.firstOrNull { it.isFocused } ?: return "No focused field."
        return if (Build.VERSION.SDK_INT >= 30 && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) null
        else "Enter is not available on this Android version through accessibility. Click the page's submit/search button instead."
    }
}
