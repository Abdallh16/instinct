package com.instinct.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTest {
    private val reg = ToolRegistry()
        .register(FunctionTool("echo", "echo", Schema.obj(listOf("t"), "t" to Schema.str())) { ToolResult(it.optString("t")) })
        .register(FunctionTool("boom", "boom", Schema.obj()) { throw IllegalStateException("x") })
        .register(AgentTools.terminate())

    @Test fun executesAndRejectsUnknown() {
        assertEquals("hi", reg.execute("echo", JSONObject().put("t", "hi")).text)
        assertTrue(reg.execute("rm_rf", JSONObject()).text.startsWith("Rejected"))
    }

    @Test fun toolFailureBecomesResultNotCrash() {
        assertTrue(reg.execute("boom", JSONObject()).text.contains("failed"))
    }

    @Test fun definitionsAreOpenAiShaped() {
        val d = reg.definitions()
        assertEquals(3, d.length())
        assertEquals("function", d.getJSONObject(0).getString("type"))
        assertEquals("echo", d.getJSONObject(0).getJSONObject("function").getString("name"))
    }

    @Test fun terminateEndsRun() {
        val r = reg.execute("terminate", JSONObject().put("status", "success").put("summary", "done"))
        assertTrue(r.terminate); assertEquals("done", r.text)
    }

    @Test fun planLifecycle() {
        val plan = PlanTool()
        val create = plan.run(JSONObject().put("command", "create").put("title", "T").put("steps", JSONArray(listOf("a", "b"))))
        assertTrue(create.text.contains("0. [>] a"))
        val upd = plan.run(JSONObject().put("command", "update").put("step_index", 0).put("status", "completed"))
        assertTrue(upd.text.contains("1/2 done"))
        assertTrue(plan.run(JSONObject().put("command", "update").put("step_index", 9).put("status", "completed")).text.contains("out of range"))
    }
}
