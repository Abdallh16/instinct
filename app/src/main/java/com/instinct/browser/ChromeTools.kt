package com.instinct.browser

import org.json.JSONObject

/** chrome_* tools: drive the user's real Chrome through the accessibility service. */
object ChromeTools {
    fun register(registry: ToolRegistry, ws: () -> Workspace? = { null }) {
        fun svc(): ChromeAccessibilityService? = ChromeAccessibilityService.instance
        val off = "Chrome mode is off: the accessibility service is not enabled. Ask the user to enable AI agent in Settings > Accessibility, or use the browser_* tools."
        fun t(name: String, desc: String, params: JSONObject, body: (ChromeAccessibilityService, JSONObject) -> String) =
            registry.register(FunctionTool(name, desc, params) { a -> ToolResult(svc()?.let { body(it, a) } ?: off) })
        val none = Schema.obj()
        t("chrome_open", "Open a URL in the user's real Chrome app (their logged-in session, Google sign-in works). Returns what Chrome shows.",
            Schema.obj(listOf("url"), "url" to Schema.str())) { s, a -> s.open(a.optString("url")) }
        t("chrome_snapshot", "Read your own Chrome tab (after chrome_open) as numbered elements. Sensitive fields are hidden.", none) { s, _ -> s.snapshot() }
        t("chrome_read_page", "Read all visible text from your Chrome tab (for Google pages, where the in-app browser is not allowed). Save it to a file in the app folder when it is long.",
            Schema.obj(emptyList(), "path" to Schema.str("save into this file (optional)"), "max_chars" to Schema.int("default 60000"))) { s, a ->
            val text = s.readText()
            val cap = a.optInt("max_chars", 60000).coerceIn(1000, 200000)
            val path = a.optString("path")
            if (path.isBlank()) text.take(cap) + (if (text.length > cap) "\n...[cut, ${text.length} chars; pass path to save it all]" else "")
            else {
                val w = ws()
                if (w == null) text.take(cap)
                else {
                    val saved = w.write(path, text, false)
                    "$saved\nFirst lines:\n" + text.take(600) + (if (text.length > 900) "\n...\nLast lines:\n" + text.takeLast(300) else "")
                }
            } }
        t("chrome_click", "Click element ref in Chrome.", Schema.obj(listOf("ref"), "ref" to Schema.int())) { s, a -> s.click(a.optInt("ref", -1)) }
        t("chrome_type", "Type text into the text field ref in Chrome. Never works on password/code/card fields.",
            Schema.obj(listOf("ref", "text"), "ref" to Schema.int(), "text" to Schema.str())) { s, a -> s.type(a.optInt("ref", -1), a.optString("text")) }
        t("chrome_press_enter", "Press Enter in the focused field (Android 11+ only; otherwise click the submit button).",
            Schema.obj(emptyList(), "ref" to Schema.int())) { s, a -> s.enter(if (a.has("ref")) a.optInt("ref") else null) }
        t("chrome_scroll", "Scroll Chrome's page.", Schema.obj(listOf("direction"), "direction" to Schema.enum("up", "down"))) { s, a -> s.scroll(a.optString("direction") != "up") }
        t("chrome_back", "Press Back in Chrome.", none) { s, _ -> s.back() }
        t("chrome_return_to_app", "Bring AI agent back to the front.", none) { s, _ -> s.returnToApp(); "Returned to AI agent." }
    }
}
