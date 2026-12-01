package com.instinct.browser

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PythonTest {
    private val py by lazy { PythonRunner(InstrumentationRegistry.getInstrumentation().targetContext) }

    @Test fun runsScriptAndReturnsOutput() {
        val r = py.run("import json\nprint(json.dumps({'sum': sum(range(10))}))", 60)
        assertTrue(r, r.contains("\"sum\": 45"))
    }
    @Test fun blocksNetworkAndSubprocess() {
        val r = py.run("try:\n import socket\n print('SOCKET OK')\nexcept ImportError:\n print('socket blocked')\nimport os\ntry:\n os.system('id')\n print('SYSTEM OK')\nexcept PermissionError:\n print('system blocked')", 60)
        assertTrue(r, r.contains("socket blocked") && r.contains("system blocked") && !r.contains("OK"))
    }
    @Test fun blocksFilesOutsideFolder() {
        val r = py.run("try:\n open('/proc/self/status').read()\n print('READ OK')\nexcept PermissionError:\n print('outside blocked')\nopen('note.txt','w').write('hi')\nprint(open('note.txt').read())", 60)
        assertTrue(r, r.contains("outside blocked") && r.contains("hi") && !r.contains("READ OK"))
    }
    @Test fun timeoutKillsProcessAndItRecovers() {
        val t0 = System.currentTimeMillis()
        val r = py.run("while True:\n pass", 3)
        assertTrue(r, r.contains("Timed out") && System.currentTimeMillis() - t0 < 15000)
        val r2 = py.run("print('back')", 60)
        assertTrue(r2, r2.contains("back"))
    }
}
