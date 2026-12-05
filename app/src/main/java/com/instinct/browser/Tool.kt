package com.instinct.browser

import org.json.JSONArray
import org.json.JSONObject

/** Result of one tool call. [terminate] ends the agent run. [imageJpegBase64] is shown to a vision model. */
data class ToolResult(
    val text: String,
    val terminate: Boolean = false,
    val imageJpegBase64: String? = null
)

interface Tool {
    val name: String
    val description: String
    /** JSON schema object for the arguments. */
    val parameters: JSONObject
    fun run(args: JSONObject): ToolResult
}

object Schema {
    fun obj(required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>): JSONObject {
        val p = JSONObject()
        props.forEach { (k, v) -> p.put(k, v) }
        val o = JSONObject().put("type", "object").put("properties", p)
        if (required.isNotEmpty()) o.put("required", JSONArray(required))
        return o
    }
    fun str(description: String = "") = JSONObject().put("type", "string").apply { if (description.isNotEmpty()) put("description", description) }
    fun int(description: String = "") = JSONObject().put("type", "integer").apply { if (description.isNotEmpty()) put("description", description) }
    fun enum(vararg values: String, description: String = "") =
        JSONObject().put("type", "string").put("enum", JSONArray(values.toList())).apply { if (description.isNotEmpty()) put("description", description) }
}

/** Simple tool wrapper so tools can be declared with a lambda. */
class FunctionTool(
    override val name: String,
    override val description: String,
    override val parameters: JSONObject,
    private val body: (JSONObject) -> ToolResult
) : Tool {
    override fun run(args: JSONObject): ToolResult = body(args)
}

class ToolRegistry {
    private val tools = linkedMapOf<String, Tool>()

    fun register(tool: Tool): ToolRegistry {
        require(tool.name.isNotBlank()) { "tool name required" }
        tools[tool.name] = tool
        return this
    }

    /** Wrap every tool whose name starts with [prefix]: [check] runs first; a non-null text blocks the call. */
    fun guard(prefix: String, check: () -> String?) {
        tools.keys.filter { it.startsWith(prefix) }.forEach { n ->
            val t = tools[n]!!
            tools[n] = object : Tool {
                override val name = t.name; override val description = t.description; override val parameters = t.parameters
                override fun run(args: JSONObject): ToolResult = check()?.let { ToolResult(it) } ?: t.run(args)
            }
        }
    }

    fun names(): Set<String> = tools.keys
    fun has(name: String) = tools.containsKey(name)

    fun definitions(): JSONArray {
        val arr = JSONArray()
        tools.values.forEach { t ->
            arr.put(JSONObject().put("type", "function").put("function", JSONObject()
                .put("name", t.name).put("description", t.description).put("parameters", t.parameters)))
        }
        return arr
    }

    private val noTimeout = setOf("ask_human", "ask_human_login", "wait", "web_request", "execute_python", "terminate")

    fun execute(name: String, args: JSONObject): ToolResult {
        val tool = tools[name] ?: return ToolResult("Rejected: unknown tool '$name'. Available: ${tools.keys.joinToString()}")
        val t0 = android.os.SystemClock.uptimeMillis()
        val secretive = name.startsWith("mcp_") || name.startsWith("http") || name.startsWith("web_request") || name.startsWith("clipboard")
        DebugLog.log("tool $name start " + if (secretive) "(args hidden)" else args.toString().take(120))
        val limit = when {
            name in noTimeout || name.startsWith("mcp_") -> 0L
            name == "file_download" -> 120_000L
            else -> 60_000L
        }
        val result: ToolResult = if (limit == 0L) {
            try { tool.run(args) } catch (e: Exception) { ToolResult("Tool '$name' failed: ${e.javaClass.simpleName}: ${e.message}") }
        } else {
            val box = arrayOfNulls<ToolResult>(1)
            val th = Thread({
                box[0] = try { tool.run(args) } catch (e: Exception) { ToolResult("Tool '$name' failed: ${e.javaClass.simpleName}: ${e.message}") }
            }, "tool-$name")
            th.isDaemon = true; th.start(); th.join(limit)
            if (th.isAlive) {
                th.interrupt()
                ToolResult("Tool '$name' timed out after ${limit / 1000}s and was abandoned. The page may be heavy or stuck. Try: browser_snapshot again, scroll, a different element, navigate elsewhere, or tell the user.")
            } else box[0] ?: ToolResult("Tool '$name' returned nothing.")
        }
        DebugLog.log("tool $name done ${android.os.SystemClock.uptimeMillis() - t0}ms: ${(if (secretive) "(hidden)" else result.text.take(100).replace('\n', ' '))}")
        return result
    }
}
