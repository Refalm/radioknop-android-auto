package nl.radioknop.auto.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

object ArtworkImageProcessor {

    const val FAVICON_MIN_DIM_PX = 32
    const val FAVICON_CARD_SIZE_PX = 256
    const val TRACK_MAX_DIM_PX = 512
    const val MAX_DECODE_DIM_PX = 4096

    private const val FAVICON_CONTENT_BOX_PX = 184
    private const val FAVICON_CARD_BACKGROUND_COLOR = 0xFFF2F5F7.toInt()
    private const val TRACK_JPEG_QUALITY = 90
    private const val TEMP_SUFFIX = ".tmp"

    private val tempFileSeq = AtomicLong(0L)

    fun decodeAndRenderFaviconCard(bytes: ByteArray): ByteArray? {
        val decoded = decodeBoundedBitmap(
            bytes = bytes,
            targetMaxDimPx = TRACK_MAX_DIM_PX,
            minDimPx = FAVICON_MIN_DIM_PX
        ) ?: return null

        val card = Bitmap.createBitmap(
            FAVICON_CARD_SIZE_PX,
            FAVICON_CARD_SIZE_PX,
            Bitmap.Config.ARGB_8888
        )
        return try {
            val canvas = Canvas(card)
            canvas.drawColor(FAVICON_CARD_BACKGROUND_COLOR)

            val scale = minOf(
                FAVICON_CONTENT_BOX_PX.toFloat() / decoded.width,
                FAVICON_CONTENT_BOX_PX.toFloat() / decoded.height
            )
            val dstWidth = decoded.width * scale
            val dstHeight = decoded.height * scale
            val left = (FAVICON_CARD_SIZE_PX - dstWidth) / 2f
            val top = (FAVICON_CARD_SIZE_PX - dstHeight) / 2f
            val destRect = RectF(left, top, left + dstWidth, top + dstHeight)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(decoded, null, destRect, paint)

            encodeBitmap(card, Bitmap.CompressFormat.PNG, 100)
        } finally {
            decoded.recycle()
            card.recycle()
        }
    }

    fun decodeAndResizeTrackArtwork(bytes: ByteArray): ByteArray? {
        val decoded = decodeBoundedBitmap(
            bytes = bytes,
            targetMaxDimPx = TRACK_MAX_DIM_PX,
            minDimPx = 1
        ) ?: return null

        var scaled: Bitmap? = null
        return try {
            val maxDim = maxOf(decoded.width, decoded.height)
            val outputBitmap = if (maxDim > TRACK_MAX_DIM_PX) {
                val scale = TRACK_MAX_DIM_PX.toFloat() / maxDim
                val targetWidth = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                val targetHeight = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true).also {
                    if (it !== decoded) {
                        scaled = it
                    }
                }
            } else {
                decoded
            }
            encodeBitmap(outputBitmap, Bitmap.CompressFormat.JPEG, TRACK_JPEG_QUALITY)
        } finally {
            scaled?.recycle()
            decoded.recycle()
        }
    }

    fun writeAtomically(target: File, bytes: ByteArray) {
        val parentDir = target.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        val tempFile = File(parentDir, "${target.name}.${tempFileSeq.incrementAndGet()}$TEMP_SUFFIX")
        try {
            FileOutputStream(tempFile).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    fun enforceDiskLru(dir: File, maxBytes: Long, maxAgeMs: Long?, nowMs: Long) {
        if (!dir.exists() || !dir.isDirectory) return
        val entries = dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(TEMP_SUFFIX) }
            ?: return

        val survivors = mutableListOf<File>()
        for (file in entries) {
            if (maxAgeMs != null && nowMs - file.lastModified() > maxAgeMs) {
                file.delete()
            } else {
                survivors += file
            }
        }

        var totalBytes = survivors.sumOf { it.length() }
        if (totalBytes <= maxBytes) return

        val ordered = survivors.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        for (file in ordered) {
            if (totalBytes <= maxBytes) break
            val size = file.length()
            if (file.delete()) {
                totalBytes -= size
            }
        }
    }

    private fun decodeBoundedBitmap(
        bytes: ByteArray,
        targetMaxDimPx: Int,
        minDimPx: Int
    ): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return null
            if (width > MAX_DECODE_DIM_PX || height > MAX_DECODE_DIM_PX) return null
            if (minOf(width, height) < minDimPx) return null

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(width, height, targetMaxDimPx)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, targetMaxDimPx: Int): Int {
        var inSampleSize = 1
        while (maxOf(width / (inSampleSize * 2), height / (inSampleSize * 2)) >= targetMaxDimPx) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun encodeBitmap(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int
    ): ByteArray? = ByteArrayOutputStream().use { out ->
        if (!bitmap.compress(format, quality, out)) {
            null
        } else {
            out.toByteArray()
        }
    }
}
