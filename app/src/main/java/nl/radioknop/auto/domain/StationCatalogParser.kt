package nl.radioknop.auto.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.util.Locale

class StationCatalogParser(
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) {
    fun parse(rawJson: String): StationCatalog {
        val root = json.parseToJsonElement(rawJson)
        if (root !is JsonObject) {
            throw IllegalArgumentException("Expected JSON object at root of api.php response")
        }

        val genres = mutableListOf<Genre>()
        val uniqueById = LinkedHashMap<String, Station>()

        for ((rawGenreId, element) in root.entries) {
            val genreId = rawGenreId.trim()
            if (genreId.isEmpty() || element !is JsonArray) continue

            val genreStations = mutableListOf<Station>()
            val seenInGenre = HashSet<String>()
            for (item in element) {
                if (item !is JsonObject) continue
                val station = parseStation(item, genreId) ?: continue
                if (seenInGenre.add(station.id)) {
                    genreStations.add(station)
                }
                uniqueById.putIfAbsent(station.id, station)
            }

            if (genreStations.isNotEmpty()) {
                genres.add(
                    Genre(
                        id = genreId,
                        displayName = formatGenreDisplayName(genreId),
                        stations = genreStations
                    )
                )
            }
        }

        val sortedGenres = genres.sortedBy { it.displayName.lowercase(Locale.ROOT) }
        val uniqueList = uniqueById.values.toList()
        return StationCatalog(
            genres = sortedGenres,
            uniqueStations = uniqueList,
            stationsById = uniqueById.toMap()
        )
    }

    private fun parseStation(obj: JsonObject, genreId: String): Station? {
        val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val url = (obj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (name.isEmpty() || !isSupportedStreamUrl(url)) return null

        val description = (obj["description"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val website = (obj["website"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

        return Station(
            id = stationIdFromUrl(url),
            name = name,
            description = description,
            streamUrl = url,
            website = website,
            genreId = genreId
        )
    }

    private fun isSupportedStreamUrl(url: String): Boolean {
        if (url.isBlank()) return false
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }
}
