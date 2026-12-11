package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nl.radioknop.auto.domain.FaviconHostNormalizer
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class StationFaviconRepository(
    cacheDir: File,
    private val registry: FaviconHostRegistry,
    private val fetcher: ArtworkHttpFetcher,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isFetchEnabled: () -> Boolean = { true }
) {

    private val faviconsDir = File(cacheDir, FAVICONS_SUBDIR)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<File?>>()
    private val inFlightJobs = ConcurrentHashMap<String, Job>()
    private val diskLruLock = Any()
    private val repoScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val memoryCache = object : LruCache<String, Bitmap>(MEMORY_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun cachedFileIfFreshOrUsable(hostHash: String): File? {
        if (!isFetchEnabled()) return null
        if (!FaviconHostNormalizer.isValidHash(hostHash)) return null
        if (registry.hostForHash(hostHash) == null) return null
        return usableFileOnDisk(hostHash)
    }

    fun getMemoryBitmap(hostHash: String): Bitmap? {
        if (!isFetchEnabled()) return null
        if (!FaviconHostNormalizer.isValidHash(hostHash)) return null
        if (registry.hostForHash(hostHash) == null) return null
        return memoryCache.get(hostHash)?.takeIf { !it.isRecycled }
    }

    suspend fun clearCache() {
        memoryCache.evictAll()
        val jobs = inFlightJobs.entries.toList()
        for ((key, job) in jobs) {
            inFlightJobs.remove(key, job)
            job.cancel()
        }
        val pending = inFlight.entries.toList()
        for ((key, deferred) in pending) {
            inFlight.remove(key, deferred)
            deferred.complete(null)
        }
        withContext(ioDispatcher) {
            synchronized(diskLruLock) {
                faviconsDir.deleteRecursively()
            }
        }
    }

    suspend fun resolveFaviconFile(hostHash: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): File? {
        if (!isFetchEnabled()) return null
        if (!FaviconHostNormalizer.isValidHash(hostHash)) return null
        val host = registry.hostForHash(hostHash) ?: return null

        return withContext(ioDispatcher) {
            if (!isFetchEnabled()) return@withContext null
            fastCacheLookup(hostHash)?.let { return@withContext it.file }

            if (timeoutMs <= 0L) {
                return@withContext usableFileOnDisk(hostHash)
            }

            val created = CompletableDeferred<File?>()
            val existing = inFlight.putIfAbsent(hostHash, created)
            val target = if (existing == null) {
                val job = repoScope.launch {
                    var result: File? = null
                    try {
                        result = fetchAndStoreFavicon(hostHash, host, timeoutMs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        result = if (isFetchEnabled()) usableFileOnDisk(hostHash) else null
                    } finally {
                        inFlightJobs.remove(hostHash)
                        inFlight.remove(hostHash, created)
                        created.complete(if (isFetchEnabled()) result else null)
                    }
                }
                inFlightJobs[hostHash] = job
                if (!job.isActive) {
                    inFlightJobs.remove(hostHash, job)
                }
                created
            } else {
                existing
            }

            val resolved = withTimeoutOrNull(timeoutMs) {
                target.await()
            } ?: usableFileOnDisk(hostHash)
            if (isFetchEnabled()) resolved else null
        }
    }

    suspend fun loadFaviconBitmap(website: String): Bitmap? {
        if (!isFetchEnabled()) return null
        val normalized = registry.normalizedHostFor(website) ?: return null
        if (registry.hostForHash(normalized.hash) == null) return null

        getMemoryBitmap(normalized.hash)?.let { return it }

        val file = resolveFaviconFile(normalized.hash) ?: return null
        if (!isFetchEnabled()) return null
        return withContext(ioDispatcher) {
            if (!isFetchEnabled()) return@withContext null
            getMemoryBitmap(normalized.hash)?.let { return@withContext it }
            BitmapFactory.decodeFile(file.absolutePath)?.also { decoded ->
                if (isFetchEnabled()) {
                    memoryCache.put(normalized.hash, decoded)
                }
            }?.takeIf { isFetchEnabled() }
        }
    }

    fun resolveFaviconFileBlocking(hostHash: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): File? =
        try {
            runBlocking {
                resolveFaviconFile(hostHash, timeoutMs)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }

    private suspend fun fetchAndStoreFavicon(
        hostHash: String,
        host: String,
        timeoutMs: Long
    ): File? {
        fastCacheLookup(hostHash)?.let { return it.file }

        val pngFile = positiveFile(hostHash)
        val missFile = negativeFile(hostHash)
        val startNano = System.nanoTime()

        val renderedBytes = withTimeoutOrNull(timeoutMs) {
            fetchAndRenderCandidate(host, timeoutMs, startNano)
        }

        val now = clockMillis()
        if (renderedBytes != null) {
            synchronized(diskLruLock) {
                if (!isFetchEnabled()) return null
                ArtworkImageProcessor.writeAtomically(pngFile, renderedBytes)
                pngFile.setLastModified(now)
                missFile.delete()
                memoryCache.remove(hostHash)
                ArtworkImageProcessor.enforceDiskLru(
                    dir = faviconsDir,
                    maxBytes = MAX_DISK_BYTES,
                    maxAgeMs = null,
                    nowMs = now
                )
            }
            return pngFile.takeIf { isFetchEnabled() && it.isFile && it.length() > 0L }
        }

        if (!isFetchEnabled()) return null
        val staleFallback = usableFileOnDisk(hostHash)
        if (staleFallback != null) {
            return staleFallback
        }

        synchronized(diskLruLock) {
            if (!isFetchEnabled()) return null
            writeNegativeMarker(missFile, now)
        }
        return null
    }

    private suspend fun fetchAndRenderCandidate(
        host: String,
        totalTimeoutMs: Long,
        startNano: Long
    ): ByteArray? {
        val encodedHost = URLEncoder.encode(host, Charsets.UTF_8.name())
        val urls = listOf(
            "https://www.google.com/s2/favicons?domain=$encodedHost&sz=128",
            "https://icons.duckduckgo.com/ip3/$encodedHost.ico"
        )

        for (url in urls) {
            if (!isFetchEnabled()) return null
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNano)
            val remainingMs = totalTimeoutMs - elapsedMs
            if (remainingMs <= 0L) break

            val rawBytes = fetcher.fetchBytes(
                url = url,
                maxBytes = MAX_IMAGE_BYTES,
                callTimeoutMs = remainingMs
            ) ?: continue

            if (!isFetchEnabled()) return null
            val rendered = ArtworkImageProcessor.decodeAndRenderFaviconCard(rawBytes)
            if (rendered != null) {
                return rendered
            }
        }
        return null
    }

    private fun fastCacheLookup(hostHash: String): CacheHit? {
        val now = clockMillis()
        val pngFile = positiveFile(hostHash)
        if (isFreshPositiveFile(pngFile, now)) {
            return CacheHit(pngFile)
        }
        val missFile = negativeFile(hostHash)
        if (isFreshNegativeMarker(missFile, now)) {
            return CacheHit(usableFileOnDisk(hostHash))
        }
        return null
    }

    private fun usableFileOnDisk(hostHash: String): File? {
        val file = positiveFile(hostHash)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    private fun positiveFile(hostHash: String): File = File(faviconsDir, "$hostHash$POSITIVE_EXT")

    private fun negativeFile(hostHash: String): File = File(faviconsDir, "$hostHash$NEGATIVE_EXT")

    private fun isFreshPositiveFile(pngFile: File, nowMs: Long): Boolean {
        if (!pngFile.isFile || pngFile.length() <= 0L) return false
        val modifiedMs = pngFile.lastModified()
        if (modifiedMs <= 0L) return false
        val ageMs = nowMs - modifiedMs
        return ageMs in 0L..POSITIVE_TTL_MS
    }

    private fun isFreshNegativeMarker(missFile: File, nowMs: Long): Boolean {
        if (!missFile.isFile) return false
        val recordedAtMs = try {
            missFile.readText(Charsets.UTF_8).trim().toLongOrNull()
        } catch (_: IOException) {
            null
        } ?: missFile.lastModified()
        if (recordedAtMs <= 0L) return false
        val ageMs = nowMs - recordedAtMs
        return ageMs in 0L..NEGATIVE_TTL_MS
    }

    private fun writeNegativeMarker(missFile: File, nowMs: Long) {
        ArtworkImageProcessor.writeAtomically(
            missFile,
            nowMs.toString().toByteArray(Charsets.UTF_8)
        )
        missFile.setLastModified(nowMs)
    }

    private class CacheHit(val file: File?)

    private companion object {
        const val FAVICONS_SUBDIR = "artwork/favicons/v1"
        const val POSITIVE_EXT = ".png"
        const val NEGATIVE_EXT = ".miss"
        const val POSITIVE_TTL_MS = 180L * 24 * 60 * 60 * 1000
        const val NEGATIVE_TTL_MS = 24L * 60 * 60 * 1000
        const val MAX_DISK_BYTES = 15L * 1024 * 1024
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MEMORY_CACHE_KB = 6 * 1024
        const val DEFAULT_TIMEOUT_MS = 2_500L
    }
}
