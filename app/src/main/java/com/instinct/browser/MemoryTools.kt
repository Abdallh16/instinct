package com.instinct.browser

import org.json.JSONObject

object MemoryTools {
    fun register(registry: ToolRegistry, store: MemoryStore) {
        registry.register(FunctionTool("remember",
            "Save a durable fact or preference about the user (name, language, city, habits, accounts they use, how they like tasks done). Never save passwords, card numbers or secrets.",
            Schema.obj(listOf("key", "value"), "key" to Schema.str("short label, e.g. home_city"), "value" to Schema.str())) { a ->
            val key = a.optString("key"); val value = a.optString("value")
            if (key.isBlank() || value.isBlank()) ToolResult("remember needs key and value.")
            else if (looksSecret(key + " " + value)) ToolResult("Refused: do not store passwords, card numbers or secrets.")
            else { store.remember(key, value); ToolResult("Saved: $key") }
        })
        registry.register(FunctionTool("recall", "Search saved facts about the user. Empty query lists the most recent facts.",
            Schema.obj(emptyList(), "query" to Schema.str())) { a ->
            val q = a.optString("query")
            val r = if (q.isBlank()) store.facts().take(30) else store.recall(q)
            ToolResult(if (r.isEmpty()) "Nothing saved matches." else r.joinToString("\n") { "${it.first}: ${it.second}" })
        })
        registry.register(FunctionTool("forget", "Delete a saved fact by key.",
            Schema.obj(listOf("key"), "key" to Schema.str())) { a ->
            ToolResult(if (store.forget(a.optString("key"))) "Deleted." else "No such key.")
        })
    }

    fun looksSecret(text: String): Boolean {
        val t = text.lowercase()
        if (Regex("""\b(?:\d[ -]?){13,19}\b""").containsMatchIn(t)) return true
        return listOf("password", "passcode", "كلمة السر", "كلمة المرور", "api key", "api_key", "secret", "cvv", "token", "private key").any { t.contains(it) }
    }
}
