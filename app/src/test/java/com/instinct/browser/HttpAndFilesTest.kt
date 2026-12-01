package com.instinct.browser

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HttpAndFilesTest {
    private fun ws() = Workspace(java.nio.file.Files.createTempDirectory("ws").toFile())
    @Test fun workspaceStaysInside() {
        val w = ws()
        assertNull(w.resolve("../etc/passwd")); assertNull(w.resolve("a/../../x"))
        assertNotNull(w.resolve("a/b.txt")); assertTrue(w.write("a/b.txt", "hi", false).startsWith("Wrote"))
        assertEquals("hi", w.read("a/b.txt")); assertTrue(w.write("../evil", "x", false).startsWith("Refused"))
        assertTrue(w.delete("a").startsWith("Deleted")); assertTrue(w.delete(".").startsWith("Refused"))
    }
    @Test fun urlPolicy() {
        assertNull(HttpPolicy.checkUrl("https://api.github.com/user"))
        assertNotNull(HttpPolicy.checkUrl("http://api.github.com")); assertNotNull(HttpPolicy.checkUrl("https://localhost/x"))
        assertNotNull(HttpPolicy.checkUrl("https://192.168.1.1/")); assertNotNull(HttpPolicy.checkUrl("https://169.254.169.254/"))
        assertTrue(HttpPolicy.hostMatches("api.github.com", "github.com")); assertTrue(!HttpPolicy.hostMatches("evilgithub.com", "github.com"))
    }
    private val creds = object : CredentialProvider {
        override fun get(name: String) = if (name == "gh") Credential("gh", "SECRET", "Bearer", "api.github.com") else null
        override fun names() = listOf("gh")
    }
    @Test fun credentialBoundToHost() {
        val r = HttpTool.run(JSONObject().put("method", "GET").put("url", "https://evil.example.com/").put("auth", "gh"), ws(), creds, { true }, okhttp3.OkHttpClient())
        assertTrue(r, r.startsWith("Refused")); assertTrue(!r.contains("SECRET"))
    }
    @Test fun declinedWriteSendsNothing() {
        val r = HttpTool.run(JSONObject().put("method", "POST").put("url", "https://api.github.com/x").put("body", "{}"), ws(), creds, { false }, okhttp3.OkHttpClient())
        assertTrue(r, r.contains("declined"))
    }
    @Test fun neverReadsSecretsBack() { assertTrue(!HttpPolicy.headerAllowed("Authorization")) }
}
