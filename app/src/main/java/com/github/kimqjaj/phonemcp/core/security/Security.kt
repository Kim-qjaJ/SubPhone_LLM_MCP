package com.github.kimqjaj.phonemcp.core.security

import java.net.URI
import java.security.MessageDigest

object TokenCompare {
    /** Constant-time comparison of a bearer token. */
    fun matches(expected: String, provided: String?): Boolean {
        if (provided == null || expected.isEmpty()) return false
        // MessageDigest.isEqual is constant-time for equal-length inputs; hashing first hides the length too.
        val sha = MessageDigest.getInstance("SHA-256")
        val a = sha.digest(expected.toByteArray(Charsets.UTF_8))
        val b = MessageDigest.getInstance("SHA-256").digest(provided.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(a, b)
    }

    /** Extracts the token from `Authorization: Bearer <token>`; null if the scheme is not Bearer. */
    fun bearer(authorizationHeader: String?): String? {
        val h = authorizationHeader?.trim() ?: return null
        val space = h.indexOf(' ')
        if (space <= 0) return null
        if (!h.substring(0, space).equals("Bearer", ignoreCase = true)) return null
        return h.substring(space + 1).trim().ifEmpty { null }
    }
}

/**
 * DNS-rebinding defence for the Origin header (MCP spec: if present and invalid → 403).
 *
 * A rebinding attack needs a DNS name that the attacker controls, so the browser's Origin
 * carries that name. We therefore accept an Origin only when its host is an IP literal,
 * a localhost name, or explicitly allowlisted. A missing Origin (non-browser clients) is accepted.
 */
class OriginValidator(private val extraAllowedHosts: () -> Set<String> = { emptySet() }) {
    fun isAllowed(origin: String?): Boolean {
        if (origin == null) return true
        val host = runCatching { URI(origin.trim()).host }.getOrNull()?.lowercase() ?: return false
        val bare = host.removePrefix("[").removeSuffix("]")
        if (bare == "localhost" || bare.endsWith(".localhost")) return true
        if (isIpv4(bare) || isIpv6(bare)) return true
        return extraAllowedHosts().any { it.equals(bare, ignoreCase = true) }
    }

    private fun isIpv4(h: String): Boolean {
        val parts = h.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && p.toInt() <= 255 }
    }

    private fun isIpv6(h: String): Boolean =
        h.contains(':') && h.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' || it == '%' }
}
