package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import io.github.ts3mobile.protocol.OwnAvatarControl
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal class PreparedAvatar(val bytes: ByteArray, val preview: Bitmap)

internal fun prepareAvatar(open: () -> InputStream?): PreparedAvatar? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val (width, height) = bounds.outWidth to bounds.outHeight
    if (width <= 0 || height <= 0 || width.toLong() * height > 200_000_000) return null

    val orientation = open()?.use(::readImageExifOrientation) ?: return null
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
    val exifMatrix = imageExifMatrix(orientation)
    for (size in listOf(300, 256, 200).map { minOf(it, side) }.distinct()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.rgb(179, 170, 161))
                val center = size / 2f
                translate(center, center)
                concat(exifMatrix)
                translate(-center, -center)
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
