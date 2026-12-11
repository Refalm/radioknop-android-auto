package nl.radioknop.auto.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import nl.radioknop.auto.R
import nl.radioknop.auto.RadioknopApplication
import nl.radioknop.auto.domain.FaviconHostNormalizer
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

class ArtworkContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        return when (val route = parseRoute(uri)) {
            is ArtworkRoute.StaticIcon,
            is ArtworkRoute.Favicon -> MIME_PNG
            is ArtworkRoute.Track -> {
                val ctx = context ?: return MIME_PNG
                if (resolveCachedTrackFile(ctx, route.trackHash) != null) MIME_JPEG else MIME_PNG
            }
            null -> null
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw FileNotFoundException("Read-only provider")
        }
        val route = parseRoute(uri) ?: throw FileNotFoundException("Invalid artwork URI: $uri")
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")

        return when (route) {
            is ArtworkRoute.StaticIcon -> openStaticIcon(ctx, route.key, route.resId)
            is ArtworkRoute.Favicon -> {
                val container = (ctx.applicationContext as? RadioknopApplication)?.containerOrNull()
                if (container?.appSettingsStore?.currentSettingsBlocking()?.fetchArtwork == false) {
                    return openStaticIcon(ctx, KEY_LOGO, R.drawable.ic_radioknop_logo)
                }
                val faviconFile = container?.stationFaviconRepository?.resolveFaviconFileBlocking(
                    hostHash = route.hostHash,
                    timeoutMs = FAVICON_RESOLVE_TIMEOUT_MS
                )
                openReadOnlyOrFallback(ctx, faviconFile)
            }
            is ArtworkRoute.Track -> {
                val trackFile = resolveCachedTrackFile(ctx, route.trackHash)
                openReadOnlyOrFallback(ctx, trackFile)
            }
        }
    }

    private fun parseRoute(uri: Uri): ArtworkRoute? {
        val segments = uri.pathSegments
        return when (segments.size) {
            1 -> {
                val key = segments[0]
                val resId = ICON_ALLOWLIST[key] ?: return null
                ArtworkRoute.StaticIcon(key, resId)
            }
            2 -> {
                val kind = segments[0]
                val hash = segments[1]
                if (!FaviconHostNormalizer.isValidHash(hash)) return null
                when (kind) {
                    PATH_FAVICON -> ArtworkRoute.Favicon(hash)
                    PATH_TRACK -> ArtworkRoute.Track(hash)
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun resolveCachedTrackFile(ctx: Context, trackHash: String): File? {
        val container = (ctx.applicationContext as? RadioknopApplication)?.containerOrNull()
        if (container?.appSettingsStore?.currentSettingsBlocking()?.fetchArtwork == false) {
            return null
        }
        val fromRepo = container?.trackArtworkRepository?.getCachedTrackFile(trackHash)
        if (fromRepo != null && fromRepo.isFile && fromRepo.length() > 0L) {
            return fromRepo
        }
        val directFile = File(ctx.cacheDir, "$TRACKS_CACHE_SUBDIR/$trackHash.jpg")
        return directFile.takeIf { it.isFile && it.length() > 0L }
    }

    private fun openReadOnlyOrFallback(ctx: Context, file: File?): ParcelFileDescriptor {
        if (file != null && file.isFile && file.length() > 0L) {
            try {
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: FileNotFoundException) {
                // File was evicted or removed concurrently; fall back to logo below.
            }
        }
        return openStaticIcon(ctx, KEY_LOGO, R.drawable.ic_radioknop_logo)
    }

    private fun openStaticIcon(ctx: Context, key: String, resId: Int): ParcelFileDescriptor {
        val artworkRoot = File(ctx.cacheDir, ARTWORK_ROOT_DIR)
        val artworkDir = File(artworkRoot, CACHE_VERSION).apply { mkdirs() }
        val pngFile = File(artworkDir, "$key.png")
        synchronized(renderLock) {
            cleanupLegacyCacheLocked(artworkRoot)
            if (!pngFile.exists() || pngFile.length() == 0L) {
                renderDrawableToPng(ctx, resId, pngFile)
            }
        }
        return ParcelFileDescriptor.open(pngFile, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun cleanupLegacyCacheLocked(artworkRoot: File) {
        if (legacyCacheCleaned) return
        legacyCacheCleaned = true
        artworkRoot.listFiles()?.forEach { child ->
            if (child.name !in PRESERVED_CACHE_DIRS) {
                child.deleteRecursively()
            }
        }
    }

    private fun renderDrawableToPng(context: android.content.Context, resId: Int, targetFile: File) {
        val drawable = ContextCompat.getDrawable(context, resId)
            ?: throw FileNotFoundException("Missing drawable resource: $resId")
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, ICON_SIZE_PX, ICON_SIZE_PX)
        drawable.draw(canvas)

        val tempFile = File(targetFile.parentFile, "${targetFile.name}.${tempFileSeq.incrementAndGet()}.tmp")
        try {
            FileOutputStream(tempFile).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw FileNotFoundException("Failed to encode PNG for $resId")
                }
                out.flush()
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    private sealed interface ArtworkRoute {
        data class StaticIcon(val key: String, val resId: Int) : ArtworkRoute
        data class Favicon(val hostHash: String) : ArtworkRoute
        data class Track(val trackHash: String) : ArtworkRoute
    }

    companion object {
        const val MIME_PNG = "image/png"
        const val MIME_JPEG = "image/jpeg"
        const val KEY_LOGO = "logo"
        const val KEY_TAB_RECENT = "tab_recent"
        const val KEY_TAB_GENRES = "tab_genres"
        const val KEY_GENRE_RADIO = "genre_radio"
        const val CACHE_VERSION = "v2"

        private const val ARTWORK_ROOT_DIR = "artwork"
        private const val PATH_FAVICON = "favicon"
        private const val PATH_TRACK = "track"
        private const val DIR_FAVICONS = "favicons"
        private const val DIR_TRACKS = "tracks"
        private const val TRACKS_CACHE_SUBDIR = "$ARTWORK_ROOT_DIR/$DIR_TRACKS/v1"
        private const val FAVICON_RESOLVE_TIMEOUT_MS = 2_500L
        private const val ICON_SIZE_PX = 256
        private val PRESERVED_CACHE_DIRS = setOf(CACHE_VERSION, DIR_FAVICONS, DIR_TRACKS)
        private val renderLock = Any()
        private var legacyCacheCleaned = false
        private val tempFileSeq = AtomicLong(0L)

        private val ICON_ALLOWLIST: Map<String, Int> = mapOf(
            KEY_LOGO to R.drawable.ic_radioknop_logo,
            KEY_TAB_RECENT to R.drawable.ic_tab_recent,
            KEY_TAB_GENRES to R.drawable.ic_tab_genres,
            KEY_GENRE_RADIO to R.drawable.ic_genre_radio
        )

        fun uriForIcon(authority: String, iconKey: String): Uri =
            Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(iconKey)
                .build()

        fun uriForFavicon(authority: String, hostHash: String): Uri =
            Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(PATH_FAVICON)
                .appendPath(hostHash)
                .build()

        fun uriForTrack(authority: String, trackHash: String): Uri =
            Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(PATH_TRACK)
                .appendPath(trackHash)
                .build()
    }
}
