package nl.radioknop.auto.domain

import java.net.URI
import java.security.MessageDigest
import java.util.Locale

data class NormalizedHost(
    val host: String,
    val hash: String
)

object FaviconHostNormalizer {

    private val NON_HTTP_SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+-]*:")
    private val ALLOWED_HOST_REGEX = Regex("^[a-z0-9.-]+$")
    private val HASH_REGEX = Regex("^[0-9a-f]{32}$")

    fun normalize(rawWebsite: String?): NormalizedHost? {
        val trimmed = rawWebsite?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val candidateUrl = when {
            trimmed.contains("://") -> trimmed
            NON_HTTP_SCHEME_REGEX.containsMatchIn(trimmed) -> return null
            else -> "https://$trimmed"
        }

        val uri = try {
            URI(candidateUrl)
        } catch (_: Exception) {
            return null
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        if (!isValidHost(host)) return null

        return NormalizedHost(
            host = host,
            hash = hashForHost(host)
        )
    }

    fun hashForHost(normalizedHost: String): String = sha256Hex32(normalizedHost)

    fun isValidHash(candidate: String): Boolean = HASH_REGEX.matches(candidate)

    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host == "localhost") return false
        if (!host.contains('.') || host.startsWith('.') || host.contains("..")) return false
        if (!ALLOWED_HOST_REGEX.matches(host)) return false
        if (isIpv4Literal(host)) return false
        return true
    }

    private fun isIpv4Literal(host: String): Boolean {
        val labels = host.split('.')
        return labels.all { label -> label.isNotEmpty() && label.all(Char::isDigit) }
    }
}

internal fun sha256Hex32(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(input.toByteArray(Charsets.UTF_8))
    return digest.take(16).joinToString("") { "%02x".format(Locale.ROOT, it) }
}
