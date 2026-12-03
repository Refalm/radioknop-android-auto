package nl.radioknop.auto.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CatalogCacheStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesAndReadsPayloadAtomically() {
        val dir = tempFolder.newFolder("cache")
        val store = CatalogCacheStore(dir)
        val raw = """{"rock":[{"name":"Arrow","url":"https://example.nl/arrow"}]}"""

        store.write(raw, nowMillis = 1_700_000_000_000L)

        val tmpFiles = dir.listFiles { file -> file.name.endsWith(".tmp") }.orEmpty()
        assertTrue(tmpFiles.isEmpty())

        val readBack = store.read()
        assertNotNull(readBack)
        assertEquals(raw, readBack?.rawJson)
        assertEquals(1_700_000_000_000L, readBack?.savedAtMillis)
    }

    @Test
    fun returnsNullForCorruptedCacheMetadataOrJson() {
        val dir = tempFolder.newFolder("corrupt_cache")
        val store = CatalogCacheStore(dir)
        File(dir, CatalogCacheStore.CACHE_FILE_NAME).writeText("{truncated_corrupt_json")

        assertNull(store.read())
    }

    @Test
    fun evaluatesTwentyFourHourTtlAccurately() {
        val store = CatalogCacheStore(tempFolder.newFolder("ttl_cache"))
        val savedAt = 1_000_000L
        val payload = CachedCatalogPayload(rawJson = "{}", savedAtMillis = savedAt)

        val almostExpired = savedAt + (23L * 60 + 59) * 60 * 1000L
        val justExpired = savedAt + (24L * 60 + 1) * 60 * 1000L

        assertTrue(store.isFresh(payload, nowMillis = almostExpired))
        assertFalse(store.isFresh(payload, nowMillis = justExpired))
    }
}
