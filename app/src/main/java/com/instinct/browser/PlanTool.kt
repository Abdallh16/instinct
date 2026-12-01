package com.instinct.browser

import org.json.JSONArray
import org.json.JSONObject

/** Task plan the agent keeps while it works (idea from OpenManus' PlanningTool, MIT). */
class PlanState {
    enum class Status(val label: String, val mark: String) {
        NOT_STARTED("not_started", "[ ]"),
        IN_PROGRESS("in_progress", "[>]"),
        COMPLETED("completed", "[x]"),
        BLOCKED("blocked", "[!]");
        companion object { fun parse(s: String?) = values().firstOrNull { it.label == s?.trim()?.lowercase() } }
    }
    data class Step(var text: String, var status: Status = Status.NOT_STARTED, var note: String = "")

    var title: String = ""
    val steps = mutableListOf<Step>()

    fun render(): String {
        if (steps.isEmpty()) return "No plan yet. Call plan with command=create."
        val done = steps.count { it.status == Status.COMPLETED }
        val sb = StringBuilder("Plan: $title ($done/${steps.size} done)\n")
        steps.forEachIndexed { i, s ->
            sb.append("${i}. ${s.status.mark} ${s.text}")
            if (s.note.isNotBlank()) sb.append("  -- ${s.note}")
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }
}

class PlanTool(val state: PlanState = PlanState(), private val onChange: (PlanState) -> Unit = {}) : Tool {
    override val name = "plan"
    override val description = "Keep a short step-by-step plan for the task. Commands: create (title + steps), update (step_index + status not_started|in_progress|completed|blocked, optional note), add_step (step text), get. Create a plan for any task with more than 2 actions and update it as you go."
    override val parameters: JSONObject = Schema.obj(listOf("command"),
        "command" to Schema.enum("create", "update", "add_step", "get"),
        "title" to Schema.str("plan title (create)"),
        "steps" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "step texts (create)"),
        "step_index" to Schema.int("0-based index (update)"),
        "status" to Schema.enum("not_started", "in_progress", "completed", "blocked"),
        "note" to Schema.str("optional note (update)"),
        "step" to Schema.str("new step text (add_step)"))

    override fun run(args: JSONObject): ToolResult {
        when (args.optString("command")) {
            "create" -> {
                val arr: JSONArray = args.optJSONArray("steps") ?: return ToolResult("create needs a non-empty steps array.")
                if (arr.length() == 0) return ToolResult("create needs a non-empty steps array.")
                state.title = args.optString("title", "Task")
                state.steps.clear()
                for (i in 0 until arr.length()) state.steps.add(PlanState.Step(arr.optString(i)))
                state.steps[0].status = PlanState.Status.IN_PROGRESS
            }
            "update" -> {
                val i = args.optInt("step_index", -1)
                if (i !in state.steps.indices) return ToolResult("step_index out of range. " + state.render())
                val st = PlanState.Status.parse(args.optString("status"))
                    ?: return ToolResult("status must be not_started, in_progress, completed or blocked.")
                state.steps[i].status = st
                if (args.has("note")) state.steps[i].note = args.optString("note")
            }
            "add_step" -> {
                val t = args.optString("step").trim()
                if (t.isEmpty()) return ToolResult("add_step needs step text.")
                state.steps.add(PlanState.Step(t))
            }
            "get" -> {}
            else -> return ToolResult("Unknown command. Use create, update, add_step or get.")
        }
        onChange(state)
        return ToolResult(state.render())
    }
}
