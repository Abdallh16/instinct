package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserUrlPolicyTest {
    @Test fun acceptsHttpAndHttps() {
        assertEquals("https://example.com", BrowserUrlPolicy.normalize("https://example.com"))
        assertEquals("http://example.com", BrowserUrlPolicy.normalize("http://example.com"))
    }

    @Test fun addsHttpsToSchemelessHost() {
        assertEquals("https://example.com/path", BrowserUrlPolicy.normalize("example.com/path"))
    }

    @Test fun rejectsCredentialsEmbeddedInBrowserUrl() {
        assertNull(BrowserUrlPolicy.normalize("https://user:pass@example.com"))
    }

    @Test fun rejectsPrivilegedOrUnsupportedSchemes() {
        listOf("file:///etc/passwd", "content://private", "data:text/html,hi",
            "javascript:alert(1)", "intent://scan").forEach {
            assertNull(BrowserUrlPolicy.normalize(it))
        }
    }
}
