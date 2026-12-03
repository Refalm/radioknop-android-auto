package nl.radioknop.auto.domain

import kotlinx.serialization.Serializable
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

@Serializable
data class Station(
    val id: String,
    val name: String,
    val description: String,
    val streamUrl: String,
    val website: String,
    val genreId: String
)

data class Genre(
    val id: String,
    val displayName: String,
    val stations: List<Station>
)

data class StationCatalog(
    val genres: List<Genre>,
    val uniqueStations: List<Station>,
    val stationsById: Map<String, Station>
) {
    fun genreById(genreId: String): Genre? = genres.firstOrNull { it.id == genreId }

    companion object {
        val EMPTY = StationCatalog(
            genres = emptyList(),
            uniqueStations = emptyList(),
            stationsById = emptyMap()
        )
    }
}

sealed interface PlaybackContext {
    data object Recent : PlaybackContext
    data class GenreContext(val genreId: String) : PlaybackContext
}

fun normalizeStreamUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return try {
        val uri = URI(trimmed)
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT) ?: return trimmed
        val port = if (uri.port != -1 &&
            !((scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443))
        ) {
            ":${uri.port}"
        } else {
            ""
        }
        val rawPath = uri.rawPath.orEmpty()
        val normalizedPath = if (rawPath.length > 1 && rawPath.endsWith("/")) {
            rawPath.trimEnd('/')
        } else {
            rawPath
        }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        "$scheme://$host$port$normalizedPath$query"
    } catch (_: Exception) {
        trimmed.trimEnd('/')
    }
}

fun stationIdFromUrl(rawUrl: String): String {
    val normalized = normalizeStreamUrl(rawUrl)
    val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it) }
}

fun formatGenreDisplayName(genreId: String): String {
    val trimmed = genreId.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
    }
}
