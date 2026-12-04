package nl.radioknop.auto.playback

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment

sealed interface StreamMetadataResult {
    data class Title(val text: String) : StreamMetadataResult
    data object Cleared : StreamMetadataResult
    data object NoChange : StreamMetadataResult
}

@OptIn(UnstableApi::class)
object StreamMetadataExtractor {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val PUNCTUATION_ONLY_REGEX = Regex("^[\\p{Punct}\\p{Pd}\\s]+$")

    fun extract(metadata: Metadata, stationName: String? = null): StreamMetadataResult {
        var sawTrackField = false
        var icyTitle: String? = null
        var artist: String? = null
        var title: String? = null

        for (index in 0 until metadata.length()) {
            when (val entry = metadata.get(index)) {
                is IcyInfo -> {
                    sawTrackField = true
                    icyTitle = entry.title
                }
                is VorbisComment -> {
                    when {
                        entry.key.equals("TITLE", ignoreCase = true) -> {
                            sawTrackField = true
                            title = entry.value
                        }
                        entry.key.equals("ARTIST", ignoreCase = true) -> {
                            sawTrackField = true
                            artist = entry.value
                        }
                    }
                }
                is TextInformationFrame -> {
                    val value = entry.values.firstOrNull()
                    when (entry.id) {
                        "TIT2" -> {
                            sawTrackField = true
                            title = value
                        }
                        "TPE1" -> {
                            sawTrackField = true
                            artist = value
                        }
                    }
                }
            }
        }

        if (!sawTrackField) {
            return StreamMetadataResult.NoChange
        }

        val candidate = icyTitle ?: combineArtistAndTitle(artist, title)
        val cleaned = sanitizeStreamTitle(candidate, stationName)
        return if (cleaned != null) {
            StreamMetadataResult.Title(cleaned)
        } else {
            StreamMetadataResult.Cleared
        }
    }

    fun sanitizeStreamTitle(raw: String?, stationName: String? = null): String? {
        val normalized = raw
            ?.trim()
            ?.replace(WHITESPACE_REGEX, " ")
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        if (PUNCTUATION_ONLY_REGEX.matches(normalized)) {
            return null
        }

        val normalizedStation = stationName?.trim()?.replace(WHITESPACE_REGEX, " ")
        if (!normalizedStation.isNullOrEmpty() && normalized.equals(normalizedStation, ignoreCase = true)) {
            return null
        }

        return normalized
    }

    private fun combineArtistAndTitle(artist: String?, title: String?): String? {
        val cleanArtist = artist?.trim()?.replace(WHITESPACE_REGEX, " ")?.takeIf { it.isNotEmpty() }
        val cleanTitle = title?.trim()?.replace(WHITESPACE_REGEX, " ")?.takeIf { it.isNotEmpty() }

        return when {
            cleanArtist != null && cleanTitle != null -> {
                if (cleanTitle.contains(cleanArtist, ignoreCase = true)) {
                    cleanTitle
                } else {
                    "$cleanArtist - $cleanTitle"
                }
            }
            cleanTitle != null -> cleanTitle
            else -> cleanArtist
        }
    }
}
