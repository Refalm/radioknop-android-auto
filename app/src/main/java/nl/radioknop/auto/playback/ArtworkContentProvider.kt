package nl.radioknop.auto.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import nl.radioknop.auto.R
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

class ArtworkContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        val key = extractIconKey(uri) ?: return null
        return if (key in ICON_ALLOWLIST) MIME_PNG else null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw FileNotFoundException("Read-only provider")
        }
        val key = extractIconKey(uri) ?: throw FileNotFoundException("Invalid icon URI: $uri")
        val resId = ICON_ALLOWLIST[key] ?: throw FileNotFoundException("Unknown icon key: $key")
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")

        val artworkRoot = File(ctx.cacheDir, "artwork")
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

    private fun extractIconKey(uri: Uri): String? {
        val segments = uri.pathSegments
        if (segments.size != 1) return null
        val key = segments[0]
        return if (key in ICON_ALLOWLIST) key else null
    }

    private fun cleanupLegacyCacheLocked(artworkRoot: File) {
        if (legacyCacheCleaned) return
        legacyCacheCleaned = true
        artworkRoot.listFiles()?.forEach { child ->
            if (child.name != CACHE_VERSION) {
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

    companion object {
        const val MIME_PNG = "image/png"
        const val KEY_LOGO = "logo"
        const val KEY_TAB_RECENT = "tab_recent"
        const val KEY_TAB_GENRES = "tab_genres"
        const val KEY_GENRE_RADIO = "genre_radio"
        const val CACHE_VERSION = "v2"

        private const val ICON_SIZE_PX = 256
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
    }
}
