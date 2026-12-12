package io.github.ts3mobile.app.appearance

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

private const val INPUT_LIMIT = 24 * 1024 * 1024
private const val MAX_EDGE = 1600
internal const val STAGE_RATIO = 2f

/** Coordinates are fractions of the available travel, so rotation does not change the crop. */
internal data class StageCrop(val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f) {
    fun bounds(source: Bitmap): Rect = bounds(source.width, source.height)

    fun bounds(
        sourceWidth: Int,
        sourceHeight: Int,
    ): Rect {
        val width = (minOf(sourceWidth.toFloat(), sourceHeight * STAGE_RATIO) / zoom).roundToInt().coerceIn(1, sourceWidth)
        val height = (width / STAGE_RATIO).roundToInt().coerceIn(1, sourceHeight)
        val left = ((sourceWidth - width) * x.coerceIn(0f, 1f)).roundToInt()
        val top = ((sourceHeight - height) * y.coerceIn(0f, 1f)).roundToInt()
        return Rect(left, top, left + width, top + height)
    }

    /** Pans strictly along axes with remaining travel so dragging never snaps an unzoomed axis to an edge. */
    fun panBy(
        sourceWidth: Int,
        sourceHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        deltaX: Float,
        deltaY: Float,
    ): StageCrop {
        val rectWidth = (minOf(sourceWidth.toFloat(), sourceHeight * STAGE_RATIO) / zoom).roundToInt().coerceIn(1, sourceWidth)
        val rectHeight = (rectWidth / STAGE_RATIO).roundToInt().coerceIn(1, sourceHeight)
        val spanX = sourceWidth - rectWidth
        val spanY = sourceHeight - rectHeight
        val dx = if (spanX > 0 && viewportWidth > 0) deltaX * rectWidth / viewportWidth / spanX else 0f
        val dy = if (spanY > 0 && viewportHeight > 0) deltaY * rectHeight / viewportHeight / spanY else 0f
        return copy(x = (x - dx).coerceIn(0f, 1f), y = (y - dy).coerceIn(0f, 1f))
    }

    fun render(source: Bitmap): Bitmap {
        val rect = bounds(source)
        return Bitmap.createBitmap(source, rect.left, rect.top, rect.width(), rect.height())
    }
}

internal fun readStagePhoto(
    resolver: ContentResolver,
    uri: Uri,
): Bitmap {
    val bytes =
        resolver.openInputStream(uri)?.use { input ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (result.size() + count > INPUT_LIMIT) throw IOException("Image too large")
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        } ?: throw IOException("Photo unavailable")
    return decodeStagePhoto(bytes)
}

internal fun decodeStagePhoto(bytes: ByteArray): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val width = options.outWidth
    val height = options.outHeight
    if (options.outMimeType !in setOf("image/jpeg", "image/png", "image/webp") ||
        width !in 1..32768 || height !in 1..32768 || width.toLong() * height > 48_000_000
    ) {
        throw IOException("Unsupported image")
    }
    val exif = ExifInterface(ByteArrayInputStream(bytes))
    options.inJustDecodeBounds = false
    while (maxOf(width, height) > MAX_EDGE * options.inSampleSize.coerceAtLeast(1)) {
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    }
    val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw IOException("Invalid photo")
    if (!exif.isFlipped && exif.rotationDegrees == 0) return image
    val transform =
        Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
    return Bitmap.createBitmap(image, 0, 0, image.width, image.height, transform, true)
}
