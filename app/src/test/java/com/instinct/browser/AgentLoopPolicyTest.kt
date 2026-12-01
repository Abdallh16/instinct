package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentLoopPolicyTest {
    @Test fun capsToolRoundsAtTen() {
        assertEquals(10, AgentLoopPolicy.allowedRounds(99))
    }

    @Test fun rejectsUnknownTools() {
        assertEquals(false, AgentLoopPolicy.isKnownTool("browser.execute_shell"))
        assertEquals(true, AgentLoopPolicy.isKnownTool("browser_read_page"))
        assertEquals(true, AgentLoopPolicy.isKnownTool("browser_click"))
        assertEquals(true, AgentLoopPolicy.isKnownTool("browser_type"))
        assertEquals(true, AgentLoopPolicy.isKnownTool("browser_inspect"))
    }
}
