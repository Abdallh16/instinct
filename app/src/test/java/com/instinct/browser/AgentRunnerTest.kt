package com.instinct.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerTest {
    private class Scripted(private val replies: List<JSONObject>) : ChatBackend {
        var i = 0
        val payloads = mutableListOf<JSONObject>()
        override fun postChat(url: String, apiKey: String, payload: JSONObject): JSONObject {
            payloads.add(JSONObject(payload.toString()))
            val r = replies[minOf(i, replies.size - 1)]; i++; return r
        }
    }
    private fun call(name: String, args: String = "{}") = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
        JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(JSONObject().put("id", "c$name").put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args)))))))
    private fun text(t: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", t))))
    private val cfg = AgentConfig("https://x.test/v1", "m", "k", 25)
    private val conv = listOf("user" to "go")
    private fun reg(counter: IntArray = IntArray(1)) = ToolRegistry()
        .register(FunctionTool("tick", "t", Schema.obj()) { counter[0]++; ToolResult("tick ${counter[0]}") })
        .register(AgentTools.terminate())

    @Test fun runsToolsThenAnswers() {
        val n = IntArray(1)
        val out = AgentRunner(Scripted(listOf(call("tick"), call("tick"), text("done")))).runConversation(cfg, conv, reg(n))
        assertEquals("done", out); assertEquals(2, n[0])
    }

    @Test fun moreThanTenStepsAreAllowed() {
        val replies = (1..14).map { call("tick") } + text("fin")
        val n = IntArray(1)
        val out = AgentRunner(Scripted(replies)).runConversation(cfg, conv, reg(n))
        assertEquals("fin", out); assertEquals(14, n[0])
    }

    @Test fun terminateEndsWithSummary() {
        val out = AgentRunner(Scripted(listOf(call("terminate", """{"status":"success","summary":"all good"}""")))).runConversation(cfg, conv, reg())
        assertEquals("all good", out)
    }

    @Test fun budgetEndsWithWrapUpWithoutTools() {
        val b = Scripted(listOf(call("tick", """{"i":1}"""), call("tick", """{"i":2}"""), text("wrap")))
        val out = AgentRunner(b).runConversation(cfg.copy(maxSteps = 2), conv, reg())
        assertEquals("wrap", out)
        assertTrue(!b.payloads.last().has("tools"))
    }

    @Test fun repeatedIdenticalCallsStop() {
        val replies = List(40) { call("same") }
        val r = ToolRegistry().register(FunctionTool("same", "s", Schema.obj()) { ToolResult("same result") })
        val out = AgentRunner(Scripted(replies)).runConversation(cfg, conv, r)
        assertTrue(out.contains("توقفت"))
    }

    @Test fun cancelStopsEarly() {
        val out = AgentRunner(Scripted(listOf(call("tick")))).runConversation(cfg, conv, reg(), null) { true }
        assertTrue(out.contains("إيقاف"))
    }
}
