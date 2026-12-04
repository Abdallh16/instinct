package com.instinct.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagerTest {
    private class Slow : ChatBackend {
        @Volatile var cancelled = false
        override fun postChat(url: String, apiKey: String, payload: JSONObject): JSONObject {
            val end = System.currentTimeMillis() + 20000
            while (!cancelled && System.currentTimeMillis() < end) Thread.sleep(20)
            throw java.io.IOException("cancelled")
        }
        override fun cancel() { cancelled = true }
    }
    private class Quick(val reply: JSONObject) : ChatBackend { override fun postChat(url: String, apiKey: String, payload: JSONObject) = reply }
    private fun call(name: String, args: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
        JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(JSONObject().put("id", "c").put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args)))))))
    private val cfg = AgentConfig("https://x.test/v1", "m", "k", 5)

    @Test fun finishesAndReports() {
        val m = AgentManager()
        var done: AgentJob? = null
        val (j, _) = m.spawn("t", "general", "do it", 5, cfg, { ToolRegistry().register(AgentTools.terminate()) },
            { AgentRunner(Quick(call("terminate", """{"status":"success","summary":"ok"}"""))) }) { done = it }
        assertNotNull(j)
        j!!.thread!!.join(15000)
        assertEquals("done", j.status); assertEquals("ok", j.result); assertNotNull(done)
    }
    @Test fun inventedDoneToolEndsTask() {
        val out = AgentRunner(Quick(call("task_complete", """{"summary":"site is open"}"""))).runConversation(cfg, listOf("user" to "open"), ToolRegistry())
        assertEquals("site is open", out)
    }
    @Test fun limitsAndStop() {
        val m = AgentManager(maxConcurrent = 2, maxBrowser = 1)
        fun sp(mode: String) = m.spawn("t", mode, "x", 5, cfg, { ToolRegistry() }, { AgentRunner(Slow()) }) { }
        val a = sp("browser"); val b = sp("browser"); val c = sp("general"); val d = sp("general")
        assertNotNull(a.first); assertNull(b.first); assertNotNull(c.first); assertNull(d.first)
        val start = System.currentTimeMillis()
        m.stopAll()
        a.first!!.thread!!.join(15000); c.first!!.thread!!.join(15000)
        assertTrue(System.currentTimeMillis() - start < 10000)
        assertEquals("stopped", a.first!!.status)
        assertTrue(m.active().isEmpty())
        assertNotNull(sp("browser").first)
        m.stopAll()
    }
    @Test fun leaseIsExclusive() {
        val l = BrowserLease()
        assertTrue(l.acquire("a")); assertTrue(!l.acquire("b")); l.release("a"); assertTrue(l.acquire("b"))
    }
}
