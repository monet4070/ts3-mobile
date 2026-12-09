package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import io.github.ts3mobile.protocol.OwnAvatarControl
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal class PreparedAvatar(val bytes: ByteArray, val preview: Bitmap)

internal fun prepareAvatar(open: () -> InputStream?): PreparedAvatar? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val (width, height) = bounds.outWidth to bounds.outHeight
    if (width <= 0 || height <= 0 || width.toLong() * height > 200_000_000) return null

    val orientation =
        open()?.use { stream ->
            try {
                ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (_: IOException) {
                ExifInterface.ORIENTATION_NORMAL // Formats such as GIF may not carry EXIF.
            }
        } ?: return null
    val options =
        BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(width, height) / inSampleSize > 1_024) inSampleSize *= 2
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    val source = open()?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    return try {
        encodeAvatar(source, orientation)
    } finally {
        source.recycle()
    }
}

private fun encodeAvatar(
    source: Bitmap,
    orientation: Int,
): PreparedAvatar? {
    val side = minOf(source.width, source.height)
    val left = (source.width - side) / 2
    val top = (source.height - side) / 2
    val crop = Rect(left, top, left + side, top + side)
    val output = ByteArrayOutputStream()
    for (size in listOf(300, 256, 200).map { minOf(it, side) }.distinct()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.rgb(179, 170, 161))
                orientAvatar(orientation, size / 2f)
                drawBitmap(source, crop, Rect(0, 0, size, size), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            for (quality in listOf(88, 78, 68, 58)) {
                output.reset()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output) && output.size() in 1..OwnAvatarControl.MAX_UPLOAD_BYTES) {
                    val bytes = output.toByteArray()
                    val preview = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                    return PreparedAvatar(bytes, preview)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
    return null
}

private fun Canvas.orientAvatar(
    orientation: Int,
    center: Float,
) {
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> rotate(90f, center, center)
        ExifInterface.ORIENTATION_ROTATE_180 -> rotate(180f, center, center)
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> rotate(270f, center, center)
    }
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> scale(-1f, 1f, center, center)
        ExifInterface.ORIENTATION_FLIP_VERTICAL, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE ->
            scale(1f, -1f, center, center)
    }
}
