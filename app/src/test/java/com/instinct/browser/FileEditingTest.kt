package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The file tools the agent uses to create and edit code without rewriting whole files. */
class FileEditingTest {
    private fun ws() = Workspace(java.nio.file.Files.createTempDirectory("ws").toFile())

    @Test fun readsSlicesByLine() {
        val w = ws()
        w.write("code/a.py", (1..100).joinToString("\n") { "line $it" }, false)
        val slice = w.readLines("code/a.py", 10, 5)
        assertTrue(slice, slice.contains("lines 10-14 of 100"))
        assertTrue(slice, slice.contains("line 10") && slice.contains("line 14") && !slice.contains("line 15"))
        val tail = w.readLines("code/a.py", 98, 50)
        assertTrue(tail, tail.contains("lines 98-100 of 100"))
        val past = w.readLines("code/a.py", 500, 5)
        assertTrue(past, past.contains("of 100"))
    }

    @Test fun editsUniqueText() {
        val w = ws()
        w.write("m.py", "def a():\n    return 1\n\ndef b():\n    return 1\n", false)
        val r = w.edit("m.py", "return 1\n\ndef b", "return 2\n\ndef b", false)
        assertTrue(r, r.startsWith("Edited m.py"))
        assertTrue(w.read("m.py").contains("return 2"))
        assertTrue(w.read("m.py").contains("    return 1"))
    }

    @Test fun refusesAmbiguousOrMissingText() {
        val w = ws()
        w.write("m.py", "x = 1\nx = 1\n", false)
        val ambiguous = w.edit("m.py", "x = 1", "x = 2", false)
        assertTrue(ambiguous, ambiguous.contains("appears 2 times"))
        assertEquals("x = 1\nx = 1\n", w.read("m.py"))
        assertTrue(w.edit("m.py", "x = 1", "x = 2", true).startsWith("Edited"))
        assertEquals("x = 2\nx = 2\n", w.read("m.py"))
        val missing = w.edit("m.py", "nope", "y", false)
        assertTrue(missing, missing.contains("Not found"))
        assertTrue(w.edit("m.py", "", "y", false).startsWith("Refused"))
    }

    @Test fun infoReportsSizeLinesAndHash() {
        val w = ws()
        w.write("a.txt", "one\ntwo\nthree", false)
        val info = w.info("a.txt")
        assertTrue(info, info.contains("3 lines") && info.contains("sha256:"))
        assertTrue(w.info("missing.txt").contains("Not found"))
    }

    @Test fun writeStaysInsideTheFolder() {
        val w = ws()
        assertTrue(w.write("../x", "y", false).startsWith("Refused"))
        assertTrue(w.write("ok.txt", "y", true).startsWith("Wrote"))
        assertTrue(w.write("ok.txt", "z", true).startsWith("Wrote"))
        assertEquals("yz", w.read("ok.txt"))
    }
}
