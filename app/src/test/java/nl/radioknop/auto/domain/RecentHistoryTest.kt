package nl.radioknop.auto.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecentHistoryTest {

    private fun station(index: Int, genre: String = "pop"): Station {
        val url = "https://stream.example.nl/station$index"
        return Station(
            id = stationIdFromUrl(url),
            name = "Station $index",
            description = "Desc $index",
            streamUrl = url,
            website = "",
            genreId = genre
        )
    }

    @Test
    fun movesPlayedStationToFrontWithoutDuplicatesAndCapsAtFifteen() {
        var recent = emptyList<Station>()
        for (i in 1..20) {
            recent = RecentHistory.recordPlay(recent, station(i))
        }

        assertEquals(RecentHistory.MAX_RECENT, recent.size)
        assertEquals("Station 20", recent.first().name)
        assertEquals("Station 6", recent.last().name)

        val replayed = station(10)
        val updated = RecentHistory.recordPlay(recent, replayed)
        assertEquals(RecentHistory.MAX_RECENT, updated.size)
        assertEquals("Station 10", updated.first().name)
        assertEquals(1, updated.count { it.id == replayed.id })
    }

    @Test
    fun adjacentStationCyclesWithinRecentOrGenreContext() {
        val s1 = station(1, genre = "rock")
        val s2 = station(2, genre = "rock")
        val s3 = station(3, genre = "rock")
        val catalog = StationCatalog(
            genres = listOf(Genre("rock", "Rock", listOf(s1, s2, s3))),
            uniqueStations = listOf(s1, s2, s3),
            stationsById = listOf(s1, s2, s3).associateBy { it.id }
        )
        val recent = listOf(s3, s1)

        assertEquals(s1, RecentHistory.adjacentStation(s3.id, PlaybackContext.Recent, recent, catalog, +1))
        assertEquals(s1, RecentHistory.adjacentStation(s3.id, PlaybackContext.Recent, recent, catalog, -1))
        assertEquals(s2, RecentHistory.adjacentStation(s1.id, PlaybackContext.GenreContext("rock"), recent, catalog, +1))
        assertEquals(s3, RecentHistory.adjacentStation(s1.id, PlaybackContext.GenreContext("rock"), recent, catalog, -1))

        assertNull(RecentHistory.adjacentStation(s1.id, PlaybackContext.Recent, listOf(s1), catalog, +1))
    }

    @Test
    fun recentSkipSessionStepsThroughAllStationsWithoutPingPonging() {
        val s1 = station(1)
        val s2 = station(2)
        val s3 = station(3)
        val initialOrder = listOf(s1, s2, s3)

        val stepper = RecentSkipStepper()
        val first = stepper.step(currentStationId = s1.id, liveRecent = initialOrder, offset = +1)
        assertEquals(s2, first)

        // Even after Recent reorders to [s2, s1, s3], stepping Next again must reach s3, NOT ping-pong back to s1!
        val reordered = RecentHistory.recordPlay(initialOrder, s2)
        val second = stepper.step(currentStationId = s2.id, liveRecent = reordered, offset = +1)
        assertEquals(s3, second)

        val reordered2 = RecentHistory.recordPlay(reordered, s3)
        val third = stepper.step(currentStationId = s3.id, liveRecent = reordered2, offset = +1)
        assertEquals(s1, third)
    }
}
