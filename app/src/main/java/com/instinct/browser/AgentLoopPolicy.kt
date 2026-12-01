package com.instinct.browser

object AgentLoopPolicy {
    private const val MAX_ROUNDS = 10
    private val knownTools = setOf(
        "browser_navigate",
        "browser_read_page",
        "browser_inspect",
        "browser_click",
        "browser_type",
        "browser_select",
        "browser_press_enter",
        "browser_scroll",
        "browser_wait",
        "browser_get_url",
        "browser_go_back"
    )

    fun allowedRounds(requested: Int): Int = requested.coerceIn(0, MAX_ROUNDS)
    fun isKnownTool(name: String): Boolean = name in knownTools
}
