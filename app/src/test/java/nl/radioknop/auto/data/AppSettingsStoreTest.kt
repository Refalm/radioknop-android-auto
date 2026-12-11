package nl.radioknop.auto.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AppSettingsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultsToAutoPlayAndFetchArtworkEnabled() = runTest {
        val file = File(tempFolder.newFolder("settings_default"), "settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val store = AppSettingsStore(dataStore)

        val current = store.currentSettings()
        assertTrue(current.autoPlayOnOpen)
        assertTrue(current.fetchArtwork)
        assertEquals(AppSettings(autoPlayOnOpen = true, fetchArtwork = true), store.currentSettingsBlocking())
    }

    @Test
    fun persistsAutoPlayAndFetchArtworkUpdatesAcrossInstances() = runTest {
        val file = File(tempFolder.newFolder("settings_persist"), "settings.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) { file }
        val writer = AppSettingsStore(dataStore)

        writer.setAutoPlayOnOpen(false)
        writer.setFetchArtwork(false)

        val expected = AppSettings(autoPlayOnOpen = false, fetchArtwork = false)
        assertEquals(expected, writer.currentSettings())
        assertEquals(expected, writer.currentSettingsBlocking())
        assertEquals(expected, writer.settings.first())

        // Cold-start reader: currentSettingsBlocking() must read persisted false without prior Flow collection
        val coldReader = AppSettingsStore(dataStore)
        val coldSnapshot = coldReader.currentSettingsBlocking()
        assertFalse(coldSnapshot.autoPlayOnOpen)
        assertFalse(coldSnapshot.fetchArtwork)
    }

    @Test
    fun fallsBackToDefaultsOnIoException() = runTest {
        val failingDataStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                throw IOException("disk read error")
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                throw IOException("disk write error")
            }
        }
        val store = AppSettingsStore(failingDataStore)

        val current = store.currentSettings()
        assertEquals(AppSettings(autoPlayOnOpen = true, fetchArtwork = true), current)
        assertEquals(AppSettings(autoPlayOnOpen = true, fetchArtwork = true), store.currentSettingsBlocking())
    }
}
