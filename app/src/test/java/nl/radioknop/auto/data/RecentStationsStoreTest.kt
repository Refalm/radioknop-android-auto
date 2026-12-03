package nl.radioknop.auto.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.test.runTest
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.RecentHistory
import nl.radioknop.auto.domain.Station
import nl.radioknop.auto.domain.stationIdFromUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecentStationsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun station(index: Int, genre: String = "pop"): Station {
        val url = "https://stream.example.nl/s$index"
        return Station(
            id = stationIdFromUrl(url),
            name = "Zender $index",
            description = "Omschrijving $index",
            streamUrl = url,
            website = "https://example.nl/$index",
            genreId = genre
        )
    }

    @Test
    fun persistsPlayedStationsInMostRecentOrderUpToFifteen() = runTest {
        val file = File(tempFolder.newFolder("ds1"), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val store = RecentStationsStore(dataStore)

        for (i in 1..17) {
            store.recordPlayed(station(i), PlaybackContext.Recent)
        }

        val current = store.currentState()
        assertEquals(RecentHistory.MAX_RECENT, current.recentStations.size)
        assertEquals("Zender 17", current.lastPlayed?.name)
        assertEquals("Zender 3", current.recentStations.last().name)
    }

    @Test
    fun persistsPlaybackContextAcrossReads() = runTest {
        val file = File(tempFolder.newFolder("ds2"), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val store = RecentStationsStore(dataStore)

        store.recordPlayed(station(1, genre = "jazz"), PlaybackContext.GenreContext("jazz"))

        val state = store.currentState()
        assertEquals(PlaybackContext.GenreContext("jazz"), state.lastContext)
    }

    @Test
    fun preservesFullStationSnapshotIndependentOfCatalog() = runTest {
        val file = File(tempFolder.newFolder("ds3"), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val writer = RecentStationsStore(dataStore)
        val original = station(42, genre = "twente")

        writer.recordPlayed(original, PlaybackContext.GenreContext("twente"))

        val freshReader = RecentStationsStore(dataStore)
        val restored = freshReader.currentState().lastPlayed
        assertEquals(original, restored)
    }

    @Test
    fun returnsEmptyStateOnCorruptedStoredJson() = runTest {
        val file = File(tempFolder.newFolder("ds4"), "recent.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey(RecentStationsStore.KEY_RECENT_JSON)] = "{corrupt"
        }

        val store = RecentStationsStore(dataStore)
        val state = store.currentState()
        assertTrue(state.recentStations.isEmpty())
        assertEquals(PlaybackContext.Recent, state.lastContext)
    }
}
