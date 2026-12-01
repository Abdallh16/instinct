package com.instinct.browser

import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/** One background sub-agent started by the chat orchestrator. */
class AgentJob(val id: Int, val title: String, val mode: String, val task: String, val maxSteps: Int) {
    @Volatile var status = "running"      // running | done | failed | stopped
    @Volatile var step = 0
    @Volatile var lastTool = ""
    @Volatile var result = ""
    val startedAt = System.currentTimeMillis()
    @Volatile var endedAt = 0L
    @Volatile var cancelled = false
    val inbox = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val logLines = java.util.ArrayList<String>()
    fun log(line: String) { synchronized(logLines) { logLines.add(line.take(300)); if (logLines.size > 200) logLines.removeAt(0) } }
    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }
    @Volatile internal var runner: AgentRunner? = null
    @Volatile internal var thread: Thread? = null
    val running get() = status == "running"
}

/**
 * Runs a bounded number of agents in parallel, each on its own thread with its own tools and step budget.
 * The chat is the orchestrator: it starts, checks and stops them through the spawn/list/check/stop tools.
 */
class AgentManager(val maxConcurrent: Int = 3, val maxBrowser: Int = 1) {
    private val ids = AtomicInteger(0)
    private val jobs = linkedMapOf<Int, AgentJob>()

    fun list(): List<AgentJob> = synchronized(jobs) { jobs.values.toList() }
    fun get(id: Int): AgentJob? = synchronized(jobs) { jobs[id] }
    fun active(): List<AgentJob> = list().filter { it.running }

    /** Returns the job, or an error text explaining the limit that was hit. */
    fun spawn(
        title: String, mode: String, task: String, maxSteps: Int,
        config: AgentConfig, registryFor: (AgentJob) -> ToolRegistry,
        runnerFactory: () -> AgentRunner = { AgentRunner() },
        onDone: (AgentJob) -> Unit
    ): Pair<AgentJob?, String> {
        val job: AgentJob
        synchronized(jobs) {
            val running = jobs.values.filter { it.running }
            if (running.size >= maxConcurrent) return null to "Limit: $maxConcurrent agents already running (${running.joinToString { "#${it.id}" }}). Wait for one to finish or stop one."
            if (mode == "browser" && running.count { it.mode == "browser" } >= maxBrowser)
                return null to "Limit: only $maxBrowser browser agent can run at a time (there is a single agent browser). Use mode=general or wait."
            job = AgentJob(ids.incrementAndGet(), title.ifBlank { task.take(30) }, mode, task, maxSteps)
            jobs[job.id] = job
        }
        val runner = runnerFactory(); job.runner = runner
        job.thread = Thread {
            try {
                val registry = registryFor(job)
                val listener = object : AgentListener {
                    override fun onStep(step: Int, maxSteps: Int, tool: String, args: String) { job.step = step; job.lastTool = tool; job.log("▶ $step: $tool ${args.take(80)}") }
                    override fun onToolResult(tool: String, result: String) { job.log("   ← ${result.replace('\n', ' ').take(120)}") }
                }
                job.log("بدأ: ${job.task.take(200)}")
                val out = runner.runConversation(config.copy(maxSteps = maxSteps), listOf("user" to task), registry, listener, { job.inbox.poll() }) { job.cancelled }
                job.result = out
                job.log("✔ انتهى: ${out.take(200)}")
                job.status = if (job.cancelled) "stopped" else "done"
            } catch (e: Exception) {
                job.result = if (job.cancelled) "stopped" else (e.message ?: e.javaClass.simpleName)
                job.status = if (job.cancelled) "stopped" else "failed"
            } finally {
                job.endedAt = System.currentTimeMillis()
                try { onDone(job) } catch (_: Exception) { }
            }
        }.also { it.isDaemon = true; it.start() }
        return job to "ok"
    }

    fun stop(id: Int): Boolean {
        val j = get(id) ?: return false
        if (!j.running) return false
        j.cancelled = true
        try { j.runner?.cancel() } catch (_: Exception) { }
        try { j.thread?.interrupt() } catch (_: Exception) { }
        return true
    }

    fun stopAll() = active().forEach { stop(it.id) }

    fun describe(j: AgentJob): String {
        val secs = ((if (j.running) System.currentTimeMillis() else j.endedAt) - j.startedAt) / 1000
        return "#${j.id} [${j.mode}] \"${j.title}\" status=${j.status} step=${j.step}/${j.maxSteps} last=${j.lastTool.ifBlank { "-" }} ${secs}s"
    }
}

/** The browser belongs to one agent at a time so two agents never fight over one page. */
class BrowserLease {
    @Volatile var owner: String? = null
        private set
    @Synchronized fun acquire(who: String): Boolean { if (owner == null || owner == who) { owner = who; return true }; return false }
    @Synchronized fun release(who: String) { if (owner == who) owner = null }
}

object ManagerTools {
    fun register(registry: ToolRegistry, manager: AgentManager, spawn: (title: String, mode: String, task: String, maxSteps: Int) -> String) {
        registry.register(FunctionTool("spawn_agent",
            "Start a background sub-agent that works on a task in parallel while you keep chatting. mode=browser (uses the in-app browser; only one at a time) or mode=general (no browser: analysis, memory, scripts). Give it a complete, self-contained task. It reports back in the chat when done. Use it for long or parallel work; do quick things yourself.",
            Schema.obj(listOf("task"), "task" to Schema.str("complete self-contained instructions"), "title" to Schema.str("short name"),
                "mode" to Schema.enum("browser", "general"), "max_steps" to Schema.int("tool-step budget, default 15, max 30"))) { a ->
            ToolResult(spawn(a.optString("title"), a.optString("mode", "general"), a.optString("task"), a.optInt("max_steps", 15).coerceIn(3, 30)))
        })
        registry.register(FunctionTool("list_agents", "List all sub-agents with their status and progress.", Schema.obj()) { _ ->
            val l = manager.list(); ToolResult(if (l.isEmpty()) "No agents." else l.joinToString("\n") { manager.describe(it) })
        })
        registry.register(FunctionTool("check_agent", "Get one sub-agent's status and, if finished, its result.",
            Schema.obj(listOf("id"), "id" to Schema.int())) { a ->
            val j = manager.get(a.optInt("id", -1)); ToolResult(if (j == null) "No such agent." else manager.describe(j) + (if (j.running) "" else "\nResult: ${j.result.take(1500)}"))
        })
        registry.register(FunctionTool("message_agent", "Send a message or new instruction to a RUNNING sub-agent. It reads it before its next step.",
            Schema.obj(listOf("id", "text"), "id" to Schema.int(), "text" to Schema.str())) { a ->
            val j = manager.get(a.optInt("id", -1))
            if (j == null || !j.running) ToolResult("That agent is not running.") else { j.inbox.add(a.optString("text")); j.log("📨 من الشات: ${a.optString("text").take(150)}"); ToolResult("Sent to #${j.id}.") }
        })
        registry.register(FunctionTool("stop_agent", "Stop a running sub-agent.", Schema.obj(listOf("id"), "id" to Schema.int())) { a ->
            ToolResult(if (manager.stop(a.optInt("id", -1))) "Stopping agent #${a.optInt("id")}." else "That agent is not running.")
        })
    }
}
