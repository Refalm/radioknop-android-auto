package nl.radioknop.auto.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nl.radioknop.auto.domain.PlaybackContext
import nl.radioknop.auto.domain.RecentHistory
import nl.radioknop.auto.domain.Station
import java.io.IOException

data class RecentStationsState(
    val recentStations: List<Station> = emptyList(),
    val lastContext: PlaybackContext = PlaybackContext.Recent
) {
    val lastPlayed: Station?
        get() = recentStations.firstOrNull()
}

class RecentStationsStore(
    private val dataStore: DataStore<Preferences>,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val recentJsonKey = stringPreferencesKey(KEY_RECENT_JSON)
    private val contextGenreKey = stringPreferencesKey(KEY_CONTEXT_GENRE)

    val state: Flow<RecentStationsState> = dataStore.data
        .catch { error ->
            if (error is IOException) {
                emit(emptyPreferences())
            } else {
                throw error
            }
        }
        .map { prefs -> decodePreferences(prefs) }

    suspend fun recordPlayed(station: Station, context: PlaybackContext) {
        dataStore.edit { prefs ->
            val current = decodeStations(prefs[recentJsonKey])
            val updated = RecentHistory.recordPlay(current, station)
            prefs[recentJsonKey] = json.encodeToString(updated)
            when (context) {
                PlaybackContext.Recent -> prefs.remove(contextGenreKey)
                is PlaybackContext.GenreContext -> prefs[contextGenreKey] = context.genreId
            }
        }
    }

    suspend fun currentState(): RecentStationsState = state.first()

    private fun decodePreferences(prefs: Preferences): RecentStationsState {
        val stations = decodeStations(prefs[recentJsonKey])
        val genreId = prefs[contextGenreKey]?.takeIf { it.isNotBlank() }
        val context = if (genreId != null) {
            PlaybackContext.GenreContext(genreId)
        } else {
            PlaybackContext.Recent
        }
        return RecentStationsState(recentStations = stations, lastContext = context)
    }

    private fun decodeStations(raw: String?): List<Station> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString<List<Station>>(raw).take(RecentHistory.MAX_RECENT)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    companion object {
        const val KEY_RECENT_JSON = "recent_stations_json"
        const val KEY_CONTEXT_GENRE = "last_context_genre_id"
    }
}
