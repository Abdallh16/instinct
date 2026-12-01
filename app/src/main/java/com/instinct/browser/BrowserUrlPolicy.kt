package com.instinct.browser

import java.net.URI

object BrowserUrlPolicy {
    fun normalize(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val candidate = if (value.contains("://")) value else "https://$value"
        return try {
            val uri = URI(candidate)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (uri.host.isNullOrBlank() || uri.userInfo != null) return null
            uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }

    const val HOME = "https://www.google.com/"

    /** Address-bar rule: a URL opens as a URL, anything else becomes a Google search. */
    fun resolve(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val looksLikeUrl = value.contains("://") ||
            (!value.contains(' ') && (value.contains('.') || value.startsWith("localhost")))
        return if (looksLikeUrl) normalize(value)
        else "https://www.google.com/search?q=" + java.net.URLEncoder.encode(value, "UTF-8")
    }
}
