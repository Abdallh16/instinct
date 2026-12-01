package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryProfileTest {
    @Test fun emptyFactsGiveEmptySummary() = assertEquals("", MemoryProfile.summary(emptyList()))

    @Test fun summaryListsFactsAndRespectsLimit() {
        val s = MemoryProfile.summary(listOf("city" to "Fayoum", "language" to "Arabic"))
        assertTrue(s.contains("- city: Fayoum") && s.contains("- language: Arabic"))
        val long = MemoryProfile.summary(List(100) { "k$it" to "v".repeat(40) }, maxChars = 300)
        assertTrue(long.length <= 300)
    }

    @Test fun secretsAreNotStored() {
        assertTrue(MemoryTools.looksSecret("my password is hunter2"))
        assertTrue(MemoryTools.looksSecret("card 4111 1111 1111 1111"))
        assertTrue(MemoryTools.looksSecret("كلمة السر 1234"))
        assertFalse(MemoryTools.looksSecret("home_city: Fayoum"))
    }
}
