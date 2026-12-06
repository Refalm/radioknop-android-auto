package nl.radioknop.auto.artwork

import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.NormalizedHost
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.StationCatalog
import java.util.concurrent.ConcurrentHashMap

class FaviconHostRegistry {

    private val hostsByHash = ConcurrentHashMap<String, String>()

    fun registerCatalog(catalog: StationCatalog) {
        registerStations(catalog.uniqueStations)
    }

    fun registerStations(stations: Iterable<Station>) {
        for (station in stations) {
            val normalized = FaviconHostNormalizer.normalize(station.website) ?: continue
            hostsByHash[normalized.hash] = normalized.host
        }
    }

    fun hostForHash(hostHash: String): String? {
        if (!FaviconHostNormalizer.isValidHash(hostHash)) return null
        return hostsByHash[hostHash]
    }

    fun normalizedHostFor(website: String?): NormalizedHost? =
        FaviconHostNormalizer.normalize(website)
}
