package com.instinct.browser

object AgentLoopPolicy {
    const val DEFAULT_STEPS = 25
    const val MIN_STEPS = 1
    const val MAX_STEPS = 100

    /** Configurable step budget (replaces the old fixed 10-round cap). */
    fun allowedRounds(requested: Int): Int = requested.coerceIn(MIN_STEPS, MAX_STEPS)

    fun parseBudget(raw: String?): Int = raw?.trim()?.toIntOrNull()?.let { allowedRounds(it) } ?: DEFAULT_STEPS
}

/**
 * Detects an agent going in circles (idea from OpenManus' stuck detection).
 * Same tool + same args + same result repeated => first a nudge, then a stop.
 */
class StuckDetector(private val threshold: Int = 3) {
    enum class Verdict { OK, NUDGE, STOP }

    private val recent = ArrayDeque<String>()
    private var nudges = 0

    fun record(tool: String, args: String, result: String): Verdict {
        val sig = "$tool|$args|${result.hashCode()}"
        recent.addLast(sig)
        while (recent.size > 8) recent.removeFirst()
        val repeats = recent.count { it == sig }
        if (repeats < threshold) return Verdict.OK
        nudges++
        recent.clear()
        return if (nudges >= 2) Verdict.STOP else Verdict.NUDGE
    }
}
