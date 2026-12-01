package com.instinct.browser

import org.json.JSONObject

/** Callbacks the UI implements so tools can talk to the human. Must be safe to call from the worker thread. */
interface HumanChannel {
    /** Blocks until the user answers. Returns null if the user cancelled or the run was stopped. */
    fun ask(question: String, confirmOnly: Boolean): String?

    /** Shows the browser full screen so the user can log in by hand. Blocks until "done". Returns false if cancelled. */
    fun humanLogin(url: String?, why: String): Boolean
}

object AgentTools {
    fun terminate() = FunctionTool("terminate",
        "End the task. Call it when the task is finished (status=success) or cannot be completed (status=failure). Put the final answer for the user in summary.",
        Schema.obj(listOf("status", "summary"),
            "status" to Schema.enum("success", "failure"),
            "summary" to Schema.str("final answer for the user")
        )) { a -> ToolResult(a.optString("summary").ifBlank { "تم." }, terminate = true) }

    fun askHuman(channel: HumanChannel) = FunctionTool("ask_human",
        "Ask the user something and wait for the answer. Use it when a human-only step is needed (login, CAPTCHA, payment, permission) or BEFORE any irreversible action (sending a message or email, buying, deleting, changing an account). kind=confirm for yes/no, kind=text for a free answer.",
        Schema.obj(listOf("question"),
            "question" to Schema.str("what to ask, in the user's language"),
            "kind" to Schema.enum("confirm", "text")
        )) { a ->
        val confirm = a.optString("kind", "text") == "confirm"
        val answer = channel.ask(a.optString("question"), confirm)
        ToolResult(if (answer == null) "The user did not answer (cancelled or stopped). Do not continue the risky action; summarize and stop."
            else "User answer: $answer")
    }

    fun askHumanLogin(channel: HumanChannel) = FunctionTool("ask_human_login",
        "Hand the browser to the user so they log in (or solve a CAPTCHA / 2FA) with their own fingers. Optionally open url first. The user taps Done when finished and you continue in the same logged-in browser. Never type passwords yourself.",
        Schema.obj(listOf("why"),
            "why" to Schema.str("short reason shown to the user, in their language"),
            "url" to Schema.str("login page to open first (optional)")
        )) { a ->
        val ok = channel.humanLogin(a.optString("url").ifBlank { null }, a.optString("why"))
        ToolResult(if (ok) "The user finished the manual step. Take a fresh browser_snapshot and continue."
            else "The user cancelled the manual step. Do not continue the task; summarize and stop.")
    }

    fun wait() = FunctionTool("wait", "Wait 1-15 seconds for something slow to settle.",
        Schema.obj(emptyList(), "seconds" to Schema.int())) { a ->
        val s = a.optInt("seconds", 3).coerceIn(1, 15)
        Thread.sleep(s * 1000L)
        ToolResult("Waited $s seconds.")
    }
}
