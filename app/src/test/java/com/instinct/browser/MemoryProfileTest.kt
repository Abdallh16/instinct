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

    @Test fun recentTasksDoNotEchoWholeAnswers() {
        val answer = "تم تنفيذ المهمة بنجاح. التفاصيل الكاملة موجودة في السجل لو حبيت تراجعها. " + "x".repeat(300)
        val s = MemoryProfile.summary(emptyList(), recent = listOf(Triple("chat", "hello", answer)))
        assertTrue(s.contains("- [chat] hello ->"))
        assertTrue("the whole old answer must not be echoed back", !s.contains("x".repeat(100)))
        assertTrue("no newlines inside the echoed outcome", !s.contains("\n\n"))
    }

    @Test fun secretsAreNotStored() {
        assertTrue(MemoryTools.looksSecret("my password is hunter2"))
        assertTrue(MemoryTools.looksSecret("card 4111 1111 1111 1111"))
        assertTrue(MemoryTools.looksSecret("كلمة السر 1234"))
        assertFalse(MemoryTools.looksSecret("home_city: Fayoum"))
    }
}
