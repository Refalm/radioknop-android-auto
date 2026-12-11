package nl.radioknop.auto.artwork

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.radioknop.auto.domain.FaviconHostNormalizer
import nl.radioknop.auto.domain.TrackArtworkMatcher
import nl.radioknop.auto.domain.TrackQuery
import nl.radioknop.auto.domain.TrackQueryParser
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves and caches track cover artwork via iTunes Search API with Deezer fallback.
 *
 * Cached covers are resized up to 512px JPEG and stored in `cacheDir/artwork/tracks/v1/<trackHash>.jpg`
 * under a 7-day / 50MB disk LRU. Repeated misses are suppressed via a 200-entry in-memory LRU.
 */
class TrackArtworkRepository(
    cacheDir: File,
    private val fetcher: ArtworkHttpFetcher,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isFetchEnabled: () -> Boolean = { true }
) {

    private val tracksDir = File(cacheDir, TRACKS_SUBDIR)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val diskLruLock = Any()
    private val negativeCacheLock = Any()
    private val repoScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val negativeCache = object : LinkedHashMap<String, Boolean>(
        NEGATIVE_CACHE_SIZE + 1,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > NEGATIVE_CACHE_SIZE
    }

    /**
     * Disk-only lookup for [ArtworkContentProvider]. Never touches the network.
     */
    fun getCachedTrackFile(trackHash: String): File? {
        if (!isFetchEnabled()) return null
        if (!FaviconHostNormalizer.isValidHash(trackHash)) return null
        val file = trackFile(trackHash)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    suspend fun clearCache() {
        val pending = inFlight.entries.toList()
        for ((key, deferred) in pending) {
            inFlight.remove(key, deferred)
            deferred.complete(null)
        }
        synchronized(negativeCacheLock) {
            negativeCache.clear()
        }
        withContext(ioDispatcher) {
            synchronized(diskLruLock) {
                tracksDir.deleteRecursively()
            }
        }
    }

    /**
     * Parses [rawTitle] with [stationName] noise filtering, checks disk and negative caches,
     * deduplicates concurrent lookups by `cacheHash`, and resolves cover artwork via iTunes -> Deezer.
     */
    suspend fun resolveTrackArtworkHash(rawTitle: String?, stationName: String?): String? {
        if (!isFetchEnabled()) return null
        val query = TrackQueryParser.parse(rawTitle, stationName) ?: return null

        return withContext(ioDispatcher) {
            if (!isFetchEnabled()) return@withContext null
            fastLookup(query.cacheHash)?.let { return@withContext it.hash }

            val created = CompletableDeferred<String?>()
            val existing = inFlight.putIfAbsent(query.cacheHash, created)
            val target = if (existing == null) {
                repoScope.launch {
                    var result: String? = null
                    try {
                        result = fetchAndStoreTrackArtwork(query)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        result = null
                    } finally {
                        inFlight.remove(query.cacheHash, created)
                        created.complete(if (isFetchEnabled()) result else null)
                    }
                }
                created
            } else {
                existing
            }

            target.await().takeIf { isFetchEnabled() }
        }
    }

    private suspend fun fetchAndStoreTrackArtwork(query: TrackQuery): String? {
        if (!isFetchEnabled()) return null
        fastLookup(query.cacheHash)?.let { return it.hash }

        val encodedTerm = URLEncoder.encode(query.searchTerm, Charsets.UTF_8.name())
        val itunesUrl = "https://itunes.apple.com/search?term=$encodedTerm&media=music&entity=song&limit=5"
        val deezerUrl = "https://api.deezer.com/search?q=$encodedTerm&limit=5"

        val artworkUrl = lookupArtworkUrl(itunesUrl, query, TrackArtworkMatcher::findItunesArtworkUrl)
            ?: lookupArtworkUrl(deezerUrl, query, TrackArtworkMatcher::findDeezerArtworkUrl)
            ?: return recordNegativeAndNull(query.cacheHash)

        if (!isFetchEnabled()) return null
        val imageBytes = fetcher.fetchBytes(artworkUrl, MAX_IMAGE_BYTES, CALL_TIMEOUT_MS)
            ?: return recordNegativeAndNull(query.cacheHash)

        val resizedBytes = ArtworkImageProcessor.decodeAndResizeTrackArtwork(imageBytes)
            ?: return recordNegativeAndNull(query.cacheHash)

        val targetFile = trackFile(query.cacheHash)
        val now = clockMillis()
        synchronized(diskLruLock) {
            if (!isFetchEnabled()) return null
            ArtworkImageProcessor.writeAtomically(targetFile, resizedBytes)
            targetFile.setLastModified(now)
            ArtworkImageProcessor.enforceDiskLru(
                dir = tracksDir,
                maxBytes = MAX_DISK_BYTES,
                maxAgeMs = MAX_AGE_MS,
                nowMs = now
            )
        }
        synchronized(negativeCacheLock) {
            negativeCache.remove(query.cacheHash)
        }
        return if (isFetchEnabled() && targetFile.isFile && targetFile.length() > 0L) query.cacheHash else null
    }

    private suspend fun lookupArtworkUrl(
        searchUrl: String,
        query: TrackQuery,
        matcher: (String, TrackQuery) -> String?
    ): String? {
        if (!isFetchEnabled()) return null
        val jsonBytes = fetcher.fetchBytes(searchUrl, MAX_JSON_BYTES, CALL_TIMEOUT_MS) ?: return null
        return matcher(jsonBytes.toString(Charsets.UTF_8), query)
    }

    private fun fastLookup(cacheHash: String): CacheHit? {
        val now = clockMillis()
        val file = trackFile(cacheHash)
        if (isFreshTrackFile(file, now)) {
            file.setLastModified(now)
            return CacheHit(cacheHash)
        }
        if (isNegativelyCached(cacheHash)) {
            return CacheHit(null)
        }
        return null
    }

    private fun isFreshTrackFile(file: File, nowMs: Long): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val modifiedMs = file.lastModified()
        if (modifiedMs <= 0L) return false
        val ageMs = nowMs - modifiedMs
        return ageMs in 0L..MAX_AGE_MS
    }

    private fun isNegativelyCached(cacheHash: String): Boolean =
        synchronized(negativeCacheLock) {
            negativeCache[cacheHash] != null
        }

    private fun recordNegativeAndNull(cacheHash: String): String? {
        if (!isFetchEnabled()) return null
        synchronized(negativeCacheLock) {
            negativeCache[cacheHash] = true
        }
        return null
    }

    private fun trackFile(trackHash: String): File = File(tracksDir, "$trackHash$TRACK_EXT")

    private class CacheHit(val hash: String?)

    private companion object {
        const val TRACKS_SUBDIR = "artwork/tracks/v1"
        const val TRACK_EXT = ".jpg"
        const val MAX_JSON_BYTES = 256 * 1024
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MAX_DISK_BYTES = 50L * 1024 * 1024
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val NEGATIVE_CACHE_SIZE = 200
        const val CALL_TIMEOUT_MS = 6_000L
    }
}
