package nl.radioknop.auto.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.text.Normalizer
import java.util.Locale

data class TrackQuery(
    val artist: String,
    val title: String,
    val searchTerm: String,
    val cacheHash: String
)

private val DIACRITICS_REGEX = Regex("\\p{Mn}+")
private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")

private fun tokenizeNormalized(value: String): List<String> =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(DIACRITICS_REGEX, "")
        .split(NON_ALNUM_REGEX)
        .filter { it.isNotEmpty() }

object TrackQueryParser {

    private val SEPARATORS = listOf(" - ", " – ", " — ", " | ")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_TAG_REGEX = Regex(
        """(?:\s*[\(\[](?:[^()\[\]]*(?:\b(?:radio|edit|live|remix|mix|explicit|clean|remaster(?:ed)?|version|acoustic|instrumental|extended|club|original|single|album|deluxe|edition|mono|stereo|demo|session|official|video|audio|lyric|lyrics)\b|\b(?:feat|ft)(?:\.|\b))[^()\[\]]*|\d{4})[\)\]])+\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val BLOCKED_WORD_REGEX = Regex(
        """\b(?:reclame|commercial|advertentie|nieuws|news|verkeer|traffic|weerbericht|jingle|station\s+id|unknown|onbekend)\b""",
        RegexOption.IGNORE_CASE
    )
    private val URL_OR_EMAIL_MARKERS = listOf("http://", "https://", "www.", "@")

    fun parse(rawTitle: String?, stationName: String? = null): TrackQuery? {
        val trimmed = rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val (rawArtist, rawSong) = splitArtistAndTitle(trimmed) ?: return null

        val artist = normalizeWhitespace(rawArtist)
        val title = normalizeWhitespace(stripTrailingTags(rawSong))

        if (isRejectedSide(artist, stationName) || isRejectedSide(title, stationName)) {
            return null
        }
        // Check rawSong before tag stripping in case a blocked word appeared inside a trailing tag.
        if (containsBlockedWord(rawSong)) {
            return null
        }

        val keyInput = "${normalizeKey(artist)}|${normalizeKey(title)}"
        return TrackQuery(
            artist = artist,
            title = title,
            searchTerm = "$artist $title",
            cacheHash = sha256Hex32(keyInput)
        )
    }

    private fun splitArtistAndTitle(raw: String): Pair<String, String>? {
        var bestIndex = Int.MAX_VALUE
        var bestSeparator: String? = null

        for (separator in SEPARATORS) {
            val idx = raw.indexOf(separator)
            if (idx >= 0 && idx < bestIndex) {
                bestIndex = idx
                bestSeparator = separator
            }
        }

        val sep = bestSeparator ?: return null
        val artist = raw.substring(0, bestIndex).trim()
        val title = raw.substring(bestIndex + sep.length).trim()
        return artist to title
    }

    private fun stripTrailingTags(rawTitle: String): String {
        val stripped = TRAILING_TAG_REGEX.replace(rawTitle, "").trim()
        return stripped.ifEmpty { rawTitle }
    }

    private fun normalizeWhitespace(value: String): String =
        WHITESPACE_REGEX.replace(value.trim(), " ")

    private fun isRejectedSide(side: String, stationName: String?): Boolean {
        if (side.count(Char::isLetterOrDigit) < 2) return true

        val normalizedStation = stationName?.let(::normalizeWhitespace)?.takeIf { it.isNotEmpty() }
        if (normalizedStation != null && side.equals(normalizedStation, ignoreCase = true)) {
            return true
        }

        val lower = side.lowercase(Locale.ROOT)
        if (URL_OR_EMAIL_MARKERS.any { marker -> lower.contains(marker) }) {
            return true
        }

        return containsBlockedWord(side)
    }

    private fun containsBlockedWord(value: String): Boolean =
        BLOCKED_WORD_REGEX.containsMatchIn(value)

    private fun normalizeKey(value: String): String =
        tokenizeNormalized(value).joinToString(" ")
}

object TrackArtworkMatcher {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val ITUNES_SIZE_REGEX = Regex("\\d+x\\d+bb")

    fun findItunesArtworkUrl(rawJson: String, query: TrackQuery): String? {
        val root = parseRootObject(rawJson) ?: return null
        val results = root["results"] as? JsonArray ?: return null

        for (element in results) {
            val item = element as? JsonObject ?: continue
            val candidateArtist = item.stringOrNull("artistName")
            val candidateTitle = item.stringOrNull("trackName")
            if (!matchesQuery(query, candidateArtist, candidateTitle)) continue

            val artworkUrl = httpsUrlOrNull(item.stringOrNull("artworkUrl100"))
                ?: httpsUrlOrNull(item.stringOrNull("artworkUrl60"))
                ?: continue
            return ITUNES_SIZE_REGEX.replace(artworkUrl, "512x512bb")
        }
        return null
    }

    fun findDeezerArtworkUrl(rawJson: String, query: TrackQuery): String? {
        val root = parseRootObject(rawJson) ?: return null
        val data = root["data"] as? JsonArray ?: return null

        for (element in data) {
            val item = element as? JsonObject ?: continue
            val candidateTitle = item.stringOrNull("title")
            val candidateArtist = (item["artist"] as? JsonObject)?.stringOrNull("name")
            if (!matchesQuery(query, candidateArtist, candidateTitle)) continue

            val album = item["album"] as? JsonObject ?: continue
            val artworkUrl = httpsUrlOrNull(album.stringOrNull("cover_big"))
                ?: httpsUrlOrNull(album.stringOrNull("cover_medium"))
                ?: continue
            return artworkUrl
        }
        return null
    }

    private fun parseRootObject(rawJson: String): JsonObject? {
        if (rawJson.isBlank()) return null
        return try {
            json.parseToJsonElement(rawJson) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun httpsUrlOrNull(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.takeIf { it.startsWith("https://") }
    }

    private fun matchesQuery(
        query: TrackQuery,
        candidateArtist: String?,
        candidateTitle: String?
    ): Boolean {
        if (candidateArtist.isNullOrBlank() || candidateTitle.isNullOrBlank()) return false
        return tokensMatch(query.artist, candidateArtist) &&
            tokensMatch(query.title, candidateTitle)
    }

    private fun tokensMatch(queryPart: String, candidatePart: String): Boolean {
        val queryTokens = meaningfulTokens(queryPart)
        if (queryTokens.isEmpty()) return false
        val candidateTokens = tokenizeNormalized(candidatePart).toSet()
        val matchedCount = queryTokens.count { it in candidateTokens }
        return matchedCount >= 1 && matchedCount * 2 >= queryTokens.size
    }

    private fun meaningfulTokens(value: String): List<String> {
        val allTokens = tokenizeNormalized(value)
        val longTokens = allTokens.filter { it.length >= 2 }
        return longTokens.ifEmpty { allTokens }
    }
}
