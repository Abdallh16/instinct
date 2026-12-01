package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentLoopPolicyTest {
    @Test fun stepBudgetIsConfigurableNotTen() {
        assertEquals(25, AgentLoopPolicy.parseBudget(null))
        assertEquals(40, AgentLoopPolicy.parseBudget("40"))
        assertEquals(100, AgentLoopPolicy.allowedRounds(999))
        assertEquals(1, AgentLoopPolicy.allowedRounds(0))
        assertEquals(25, AgentLoopPolicy.parseBudget("abc"))
    }

    @Test fun stuckDetectorNudgesThenStops() {
        val d = StuckDetector(3)
        assertEquals(StuckDetector.Verdict.OK, d.record("click", "{a}", "r"))
        assertEquals(StuckDetector.Verdict.OK, d.record("click", "{a}", "r"))
        assertEquals(StuckDetector.Verdict.NUDGE, d.record("click", "{a}", "r"))
        d.record("click", "{a}", "r"); d.record("click", "{a}", "r")
        assertEquals(StuckDetector.Verdict.STOP, d.record("click", "{a}", "r"))
    }

    @Test fun differentResultsAreNotStuck() {
        val d = StuckDetector(3)
        repeat(10) { assertEquals(StuckDetector.Verdict.OK, d.record("scroll", "{}", "page $it")) }
    }
}
