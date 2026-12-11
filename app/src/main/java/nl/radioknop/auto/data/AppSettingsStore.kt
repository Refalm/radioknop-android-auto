package nl.radioknop.auto.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

data class AppSettings(
    val autoPlayOnOpen: Boolean = true,
    val fetchArtwork: Boolean = true
)

class AppSettingsStore(
    private val dataStore: DataStore<Preferences>
) {
    private val autoPlayOnOpenKey = booleanPreferencesKey(KEY_AUTO_PLAY_ON_OPEN)
    private val fetchArtworkKey = booleanPreferencesKey(KEY_FETCH_ARTWORK)
    private val cachedSettings = AtomicReference<AppSettings?>(null)

    val settings: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) {
                emit(emptyPreferences())
            } else {
                throw error
            }
        }
        .map { prefs -> decodePreferences(prefs) }
        .onEach { decoded -> cachedSettings.set(decoded) }

    suspend fun currentSettings(): AppSettings = settings.first()

    fun currentSettingsBlocking(): AppSettings {
        cachedSettings.get()?.let { return it }
        return try {
            runBlocking { currentSettings() }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            cachedSettings.get() ?: AppSettings(autoPlayOnOpen = true, fetchArtwork = false)
        }
    }

    suspend fun setAutoPlayOnOpen(enabled: Boolean) {
        val updated = dataStore.edit { prefs ->
            prefs[autoPlayOnOpenKey] = enabled
        }
        cachedSettings.set(decodePreferences(updated))
    }

    suspend fun setFetchArtwork(enabled: Boolean) {
        val updated = dataStore.edit { prefs ->
            prefs[fetchArtworkKey] = enabled
        }
        cachedSettings.set(decodePreferences(updated))
    }

    private fun decodePreferences(prefs: Preferences): AppSettings = AppSettings(
        autoPlayOnOpen = prefs[autoPlayOnOpenKey] ?: true,
        fetchArtwork = prefs[fetchArtworkKey] ?: true
    )

    companion object {
        const val KEY_AUTO_PLAY_ON_OPEN = "auto_play_on_open"
        const val KEY_FETCH_ARTWORK = "fetch_artwork"
    }
}
