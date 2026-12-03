package nl.radioknop.auto.domain

import java.util.Locale

class StationSearchEngine {

    fun search(catalog: StationCatalog, query: String, limit: Int = 50): List<Station> {
        val needle = query.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty() || limit <= 0) return emptyList()

        // Map each station ID to all genre IDs it belongs to so multi-genre stations match all their genres.
        val genresByStationId = HashMap<String, MutableList<String>>()
        for (genre in catalog.genres) {
            for (station in genre.stations) {
                genresByStationId.getOrPut(station.id) { mutableListOf() }.add(genre.id.lowercase(Locale.ROOT))
            }
        }

        val scored = mutableListOf<Pair<Int, Station>>()
        for (station in catalog.uniqueStations) {
            val score = scoreStation(
                station = station,
                genreIds = genresByStationId[station.id] ?: listOf(station.genreId.lowercase(Locale.ROOT)),
                needle = needle
            )
            if (score != null) {
                scored.add(score to station)
            }
        }

        return scored
            .sortedWith(
                compareBy<Pair<Int, Station>> { it.first }
                    .thenBy { it.second.name.lowercase(Locale.ROOT) }
            )
            .take(limit)
            .map { it.second }
    }

    fun resolveVoiceQuery(catalog: StationCatalog, query: String): Station? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null

        findBestMatch(catalog, trimmed)?.let { return it }

        // First strip command/app filler words while preserving "radio" (e.g. "Speel NPO Radio 1 op RADIOKNOP" -> "npo radio 1").
        val withoutCommands = stripWords(trimmed, COMMAND_FILLERS)
        if (withoutCommands.isNotEmpty() && withoutCommands != trimmed.lowercase(Locale.ROOT)) {
            findBestMatch(catalog, withoutCommands)?.let { return it }
        }

        // Secondary fallback: also strip generic "radio" if still unmatched.
        val withoutRadio = stripWords(trimmed, COMMAND_FILLERS + "radio")
        if (withoutRadio.isNotEmpty() && withoutRadio != withoutCommands) {
            return findBestMatch(catalog, withoutRadio)
        }
        return null
    }

    private fun findBestMatch(catalog: StationCatalog, query: String): Station? {
        val needle = query.lowercase(Locale.ROOT)

        // 1. Direct/prefix/contains match on station names first (via ranked search)
        val ranked = search(catalog, needle, limit = 10)
        val nameMatch = ranked.firstOrNull { it.name.lowercase(Locale.ROOT).contains(needle) }
        if (nameMatch != null) return nameMatch

        // 2. Exact or prefix genre match
        val genreMatch = catalog.genres.firstOrNull {
            it.id.lowercase(Locale.ROOT) == needle || it.displayName.lowercase(Locale.ROOT) == needle
        } ?: catalog.genres.firstOrNull {
            it.id.lowercase(Locale.ROOT).startsWith(needle)
        }
        if (genreMatch != null && genreMatch.stations.isNotEmpty()) {
            return genreMatch.stations.first()
        }

        // 3. Remaining search matches (e.g. description match)
        return ranked.firstOrNull()
    }

    private fun scoreStation(station: Station, genreIds: List<String>, needle: String): Int? {
        val name = station.name.lowercase(Locale.ROOT)
        val description = station.description.lowercase(Locale.ROOT)
        return when {
            name == needle -> 0
            name.startsWith(needle) -> 1
            name.contains(needle) -> 2
            genreIds.any { it == needle } -> 3
            genreIds.any { it.contains(needle) } -> 4
            description.contains(needle) -> 5
            else -> null
        }
    }

    private fun stripWords(query: String, wordsToStrip: Set<String>): String =
        query
            .lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .filterNot { it in wordsToStrip }
            .joinToString(" ")
            .trim()

    companion object {
        private val COMMAND_FILLERS = setOf(
            "zender", "muziek", "music", "station", "speel", "play", "op", "on", "radioknop"
        )
    }
}
