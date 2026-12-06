package nl.radioknop.auto.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nl.radioknop.auto.R
import nl.radioknop.auto.artwork.StationFaviconRepository
import nl.radioknop.auto.domain.FaviconHostNormalizer

private const val COVER_MEMORY_CACHE_KB = 4 * 1024
private const val TRACK_PATH_PREFIX = "/track/"
private const val FAVICON_PATH_PREFIX = "/favicon/"

private object CoverBitmapMemoryCache {
    private val cache = object : LruCache<String, Bitmap>(COVER_MEMORY_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }

    fun put(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }
}

private fun isCoverArtworkUri(uri: Uri): Boolean {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
    val path = uri.path ?: return false
    return path.startsWith(TRACK_PATH_PREFIX) || path.startsWith(FAVICON_PATH_PREFIX)
}

@Composable
fun StationFaviconImage(
    website: String,
    faviconRepository: StationFaviconRepository?,
    modifier: Modifier = Modifier
) {
    val hostHash = remember(website) { FaviconHostNormalizer.normalize(website)?.hash }
    val memoryBitmap = remember(hostHash, faviconRepository) {
        if (hostHash != null) faviconRepository?.getMemoryBitmap(hostHash) else null
    }
    var asyncBitmap by remember(website, faviconRepository) {
        mutableStateOf<Bitmap?>(null)
    }

    LaunchedEffect(website, faviconRepository) {
        if (memoryBitmap == null && hostHash != null && faviconRepository != null) {
            asyncBitmap = faviconRepository.loadFaviconBitmap(website)
        }
    }

    val bitmap = (memoryBitmap ?: asyncBitmap)?.takeIf { !it.isRecycled }
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Image(
            painter = painterResource(id = R.drawable.ic_radioknop_logo),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    }
}

@Composable
fun PreviewCoverImage(
    artworkUri: Uri?,
    fallbackWebsite: String,
    faviconRepository: StationFaviconRepository?,
    modifier: Modifier = Modifier
) {
    val uriKey = remember(artworkUri) {
        if (artworkUri != null && isCoverArtworkUri(artworkUri)) {
            artworkUri.toString()
        } else {
            null
        }
    }
    val cachedBitmap = remember(uriKey) {
        uriKey?.let { CoverBitmapMemoryCache.get(it) }
    }
    var loadedBitmap by remember(uriKey) {
        mutableStateOf(cachedBitmap)
    }
    val context = LocalContext.current

    LaunchedEffect(uriKey) {
        if (uriKey == null || artworkUri == null) {
            loadedBitmap = null
            return@LaunchedEffect
        }
        val existing = CoverBitmapMemoryCache.get(uriKey)
        if (existing != null) {
            loadedBitmap = existing
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(artworkUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        if (decoded != null && !decoded.isRecycled) {
            CoverBitmapMemoryCache.put(uriKey, decoded)
            loadedBitmap = decoded
        } else {
            loadedBitmap = null
        }
    }

    val bitmap = loadedBitmap?.takeIf { !it.isRecycled }
    val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    if (imageBitmap != null) {
        Image(
            bitmap = imageBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        StationFaviconImage(
            website = fallbackWebsite,
            faviconRepository = faviconRepository,
            modifier = modifier
        )
    }
}
