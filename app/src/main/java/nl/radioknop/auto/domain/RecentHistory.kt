package nl.radioknop.auto.domain

object RecentHistory {
    const val MAX_RECENT = 15

    fun recordPlay(
        current: List<Station>,
        played: Station,
        maxSize: Int = MAX_RECENT
    ): List<Station> {
        if (maxSize <= 0) return emptyList()
        return buildList(minOf(current.size + 1, maxSize)) {
            add(played)
            for (station in current) {
                if (size >= maxSize) break
                if (station.id != played.id) {
                    add(station)
                }
            }
        }
    }

    fun adjacentStation(
        currentStationId: String,
        context: PlaybackContext,
        recent: List<Station>,
        catalog: StationCatalog,
        offset: Int
    ): Station? {
        val list = when (context) {
            PlaybackContext.Recent -> recent
            is PlaybackContext.GenreContext -> catalog.genreById(context.genreId)?.stations.orEmpty()
        }
        if (list.size <= 1) return null

        val currentIndex = list.indexOfFirst { it.id == currentStationId }
        val baseIndex = if (currentIndex == -1) 0 else currentIndex
        val nextIndex = Math.floorMod(baseIndex + offset, list.size)
        return list[nextIndex]
    }
}

/**
 * Preserves a stable snapshot of the Recent list while stepping via Next/Previous
 * so recording the newly played station at index 0 does not ping-pong between two stations.
 */
class RecentSkipStepper {
    private var snapshot: List<Station> = emptyList()

    fun step(currentStationId: String, liveRecent: List<Station>, offset: Int): Station? {
        if (snapshot.size <= 1 || snapshot.none { it.id == currentStationId }) {
            snapshot = liveRecent
        }
        if (snapshot.size <= 1) return null

        val currentIndex = snapshot.indexOfFirst { it.id == currentStationId }
        val baseIndex = if (currentIndex == -1) 0 else currentIndex
        val nextIndex = Math.floorMod(baseIndex + offset, snapshot.size)
        return snapshot[nextIndex]
    }

    fun reset() {
        snapshot = emptyList()
    }
}
