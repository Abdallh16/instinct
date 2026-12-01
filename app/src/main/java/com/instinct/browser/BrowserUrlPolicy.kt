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
}
