package com.instinct.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ProviderEndpointTest {
    @Test fun appendsDefaultOpenAiPath() {
        assertEquals("https://api.example.com/v1/chat/completions",
            ProviderEndpoint.chatCompletionsUrl("https://api.example.com"))
    }

    @Test fun appendsChatPathWhenBaseAlreadyEndsInV1() {
        assertEquals("https://host.test/custom/v1/chat/completions",
            ProviderEndpoint.chatCompletionsUrl("https://host.test/custom/v1/"))
    }

    @Test fun preservesCompleteEndpoint() {
        assertEquals("https://host.test/v1/chat/completions",
            ProviderEndpoint.chatCompletionsUrl("https://host.test/v1/chat/completions"))
    }

    @Test fun rejectsEmbeddedCredentialsInProviderUrl() {
        try {
            ProviderEndpoint.chatCompletionsUrl("https://user:pass@provider.example")
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsRelativeProviderUrlWithoutScheme() {
        try {
            ProviderEndpoint.chatCompletionsUrl("provider.example/v1")
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsPlainHttpBecauseProviderRequestsCarryCredentials() {
        try {
            ProviderEndpoint.chatCompletionsUrl("http://provider.example")
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsNonHttpSchemes() {
        try {
            ProviderEndpoint.chatCompletionsUrl("file:///tmp/model")
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) { }
    }
}
