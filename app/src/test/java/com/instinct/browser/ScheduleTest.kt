package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class ScheduleTest {
    @Test fun storeRoundTripAndDue() {
        var saved = ""
        val s = ScheduleStore("") { saved = it }
        val a = s.add(2000, "late", "general", "t2", "c"); s.add(1000, "early", "browser", "t1", "c")
        assertEquals(listOf("early", "late"), s.all().map { it.title })
        assertEquals(listOf("early"), s.due(1500).map { it.title })
        val s2 = ScheduleStore(saved) { }
        assertEquals(2, s2.all().size); assertTrue(s2.remove(a.id)); assertEquals(1, s2.all().size)
    }
    @Test fun parseWhen() {
        assertEquals(1_000_000L + 600_000L, ScheduleStore.parseWhen(10, "", 1_000_000L))
        assertEquals(1767225600000L, ScheduleStore.parseWhen(0, "2026-01-01 00:00", 0, TimeZone.getTimeZone("UTC")))
        assertNull(ScheduleStore.parseWhen(0, "tomorrow", 0)); assertNull(ScheduleStore.parseWhen(0, "", 0))
    }
}
