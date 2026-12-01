package com.instinct.browser

import java.net.URI

object ProviderEndpoint {
    fun chatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Provider URL is required" }
        val uri = URI(trimmed)
        require(uri.scheme?.equals("https", true) == true) {
            "Provider URL must use HTTPS because requests contain an API key"
        }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null) {
            "Provider URL must contain a valid host and no query or fragment"
        }
        val path = uri.rawPath.orEmpty().trimEnd('/')
        return when {
            path.endsWith("/v1/chat/completions") -> trimmed
            path.endsWith("/chat/completions") -> trimmed
            path.endsWith("/v1") -> "${trimmed}/chat/completions"
            else -> "${trimmed}/v1/chat/completions"
        }
    }
}
