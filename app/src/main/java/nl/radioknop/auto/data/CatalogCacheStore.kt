package nl.radioknop.auto.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

@Serializable
data class CachedCatalogPayload(
    val rawJson: String,
    val savedAtMillis: Long
)

class CatalogCacheStore(
    private val directory: File,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val cacheFile: File
        get() = File(directory, CACHE_FILE_NAME)

    fun read(): CachedCatalogPayload? {
        val file = cacheFile
        if (!file.exists() || !file.isFile) return null
        return try {
            val text = file.readText(Charsets.UTF_8)
            val payload = json.decodeFromString<CachedCatalogPayload>(text)
            if (payload.rawJson.isBlank()) null else payload
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun write(rawJson: String, nowMillis: Long) {
        if (!directory.exists()) {
            directory.mkdirs()
        }
        val payload = CachedCatalogPayload(rawJson = rawJson, savedAtMillis = nowMillis)
        val encoded = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val tempFile = File(directory, "$CACHE_FILE_NAME.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(encoded)
                fos.flush()
                fos.fd.sync()
            }
            if (!tempFile.renameTo(cacheFile)) {
                // Fallback if atomic rename fails across filesystems
                cacheFile.writeBytes(encoded)
                tempFile.delete()
            }
        } catch (e: IOException) {
            tempFile.delete()
            throw e
        }
    }

    fun isFresh(payload: CachedCatalogPayload, nowMillis: Long): Boolean {
        val age = nowMillis - payload.savedAtMillis
        return age in 0 until ttlMillis
    }

    companion object {
        const val CACHE_FILE_NAME = "radioknop_cache.json"
        const val DEFAULT_TTL_MILLIS = 24L * 60L * 60L * 1000L
    }
}
