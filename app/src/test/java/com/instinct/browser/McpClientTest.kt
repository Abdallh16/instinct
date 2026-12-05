package com.instinct.browser

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class McpClientTest {
    /** Tiny fake MCP server: first reply is JSON, tools/call reply is SSE. */
    private fun server(): Pair<ServerSocket, MutableList<String>> {
        val ss = ServerSocket(0); val seen = mutableListOf<String>()
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    val inp = s.getInputStream().buffered()
                    val head = StringBuilder(); var last4 = ""
                    while (!head.endsWith("\r\n\r\n")) head.append(inp.read().toChar())
                    val len = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                    val body = String(ByteArray(len).also { var o = 0; while (o < len) o += inp.read(it, o, len - o) })
                    seen.add(head.toString().lines().filter { it.startsWith("Mcp-Session-Id", true) || it.startsWith("Authorization", true) }.joinToString(";") + "|" + body)
                    val req = JSONObject(body); val m = req.getString("method")
                    var ct = "application/json"; var extra = ""; var payload = ""
                    when (m) {
                        "initialize" -> { extra = "Mcp-Session-Id: S1\r\n"; payload = JSONObject().put("jsonrpc", "2.0").put("id", req.get("id")).put("result", JSONObject().put("protocolVersion", "2025-06-18")).toString() }
                        "tools/list" -> payload = """{"jsonrpc":"2.0","id":${req.get("id")},"result":{"tools":[{"name":"echo","description":"Echo","inputSchema":{"type":"object","properties":{"t":{"type":"string"}}},"annotations":{"readOnlyHint":true}}]}}"""
                        "tools/call" -> { ct = "text/event-stream"; payload = "event: message\ndata: " + """{"jsonrpc":"2.0","id":${req.get("id")},"result":{"content":[{"type":"text","text":"hi ${req.getJSONObject("params").getJSONObject("arguments").optString("t")}"}]}}""" + "\n\n" }
                        else -> { s.getOutputStream().write("HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\n\r\n".toByteArray()); s.close(); continue }
                    }
                    val b = payload.toByteArray()
                    s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: $ct\r\n$extra" + "Content-Length: ${b.size}\r\n\r\n").toByteArray() + b)
                    s.close()
                } catch (_: Exception) { }
            }
        }
        return ss to seen
    }

    @Test fun listsAndCallsTools() {
        val (ss, seen) = server()
        val c = McpClient("http://127.0.0.1:${ss.localPort}/mcp", "TOK")
        val tools = c.listTools()
        assertEquals("echo", tools[0].name); assertTrue(tools[0].readOnly)
        assertEquals("hi there", c.call("echo", JSONObject().put("t", "there")))
        assertTrue(seen.any { it.contains("Mcp-Session-Id: S1") && it.contains("Authorization: Bearer TOK") })
        ss.close()
    }
    /** A fake legacy HTTP+SSE MCP server: one GET stream that announces an endpoint, then 202 answers to POSTs. */
    @Test fun legacySseTransport() {
        val ss = ServerSocket(0)
        val lock = Object()
        var stream: java.net.Socket? = null
        thread(isDaemon = true) {
            try {
                val s1 = ss.accept()
                val o1 = s1.getOutputStream()
                o1.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n" +
                    "event: endpoint\ndata: /message?sessionId=S1\n\n").toByteArray()); o1.flush()
                synchronized(lock) { stream = s1; lock.notifyAll() }
                while (!ss.isClosed) {
                    val s2 = ss.accept()
                    val inp = s2.getInputStream().buffered()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) { val ch = inp.read(); if (ch < 0) break; head.append(ch.toChar()) }
                    val len = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                    val body = String(ByteArray(len).also { var o = 0; while (o < len) o += inp.read(it, o, len - o) })
                    s2.getOutputStream().write("HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\n\r\n".toByteArray()); s2.close()
                    val req = JSONObject(body); val id = req.opt("id")
                    val reply = when (req.optString("method")) {
                        "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2024-11-05","capabilities":{}}}"""
                        "tools/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"ping","description":"Ping","inputSchema":{"type":"object"}}]}}"""
                        "tools/call" -> """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"pong"}]}}"""
                        else -> null
                    }
                    if (reply != null) {
                        val so = synchronized(lock) { stream!!.getOutputStream() }
                        so.write("event: message\ndata: $reply\n\n".toByteArray()); so.flush()
                    }
                }
            } catch (_: Exception) { }
        }
        val c = McpClient("http://127.0.0.1:${ss.localPort}/mcp", "", "sse")
        val tools = c.listTools()
        assertEquals(1, tools.size); assertEquals("ping", tools[0].name)
        assertEquals("pong", c.call("ping", JSONObject()))
        c.close(); ss.close()
    }

    @Test fun names() { assertEquals("mcp_gh__create_issue", McpTools.safeName("gh", "create_issue")); assertTrue(McpTools.safeName("a b", "x.y").all { it.isLetterOrDigit() || it == '_' || it == '-' }) }
}
