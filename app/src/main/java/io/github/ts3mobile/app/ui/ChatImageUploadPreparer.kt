package io.github.ts3mobile.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import io.github.ts3mobile.protocol.ChannelFiles
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal class PreparedChatImage(
    val fileName: String,
    val stagedFile: Path,
    val byteSize: Long,
    val preview: Bitmap,
) {
    fun discard(recyclePreview: Boolean = true) {
        try {
            Files.deleteIfExists(stagedFile)
        } catch (_: Exception) {
            // Best-effort temp cleanup.
        }
        if (recyclePreview && !preview.isRecycled) preview.recycle()
    }
}

private const val MAX_CHAT_IMAGE_SOURCE_PIXELS = 200_000_000L
private const val MAX_CHAT_IMAGE_EDGE_PX = 2_048
private const val MAX_CHAT_IMAGE_PREVIEW_EDGE_PX = 720
private val chatImageRandom = SecureRandom()

internal fun chatImageSampleSize(
    width: Int,
    height: Int,
): Int {
    if (width <= 0 || height <= 0) return 1
    var sampleSize = 1
    while (maxOf(width, height) / sampleSize > MAX_CHAT_IMAGE_EDGE_PX) sampleSize *= 2
    return sampleSize
}

internal fun generateChatImageFileName(
    nowMs: Long = System.currentTimeMillis(),
    suffix: String = randomChatImageSuffix(),
): String {
    val formatter = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return "chat_${formatter.format(Date(nowMs))}_$suffix.jpg"
}

private fun randomChatImageSuffix(): String {
    val bytes = ByteArray(2)
    chatImageRandom.nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(Locale.US, it) }
}

internal fun prepareChatImageFromUri(
    contentResolver: ContentResolver,
    uri: Uri,
    cacheDirectory: Path,
    nowMs: Long = System.currentTimeMillis(),
    suffix: String = randomChatImageSuffix(),
): PreparedChatImage? {
    val primary =
        prepareChatImage(
            open = { contentResolver.openInputStream(uri) },
            cacheDirectory = cacheDirectory,
            nowMs = nowMs,
            suffix = suffix,
        )
    if (primary != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return primary

    // Fallback for formats better handled by platform ImageDecoder (e.g. HEIC/HEIF, AVIF, UltraHDR).
    val decoded =
        try {
            val source = ImageDecoder.createSource(contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > MAX_CHAT_IMAGE_SOURCE_PIXELS) {
                    throw IllegalArgumentException("Image dimensions outside safe bounds")
                }
                val longest = maxOf(width, height)
                if (longest > MAX_CHAT_IMAGE_EDGE_PX) {
                    val scale = MAX_CHAT_IMAGE_EDGE_PX.toFloat() / longest.toFloat()
                    decoder.setTargetSize(
                        (width * scale).toInt().coerceAtLeast(1),
                        (height * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        } catch (_: OutOfMemoryError) {
            return null
        } catch (_: Exception) {
            return null
        }

    return try {
        try {
            encodeAndStageChatImage(decoded, cacheDirectory, generateChatImageFileName(nowMs, suffix))
        } catch (_: OutOfMemoryError) {
            null
        }
    } finally {
        if (!decoded.isRecycled) decoded.recycle()
    }
}

internal fun prepareChatImage(
    open: () -> InputStream?,
    cacheDirectory: Path,
    nowMs: Long = System.currentTimeMillis(),
    suffix: String = randomChatImageSuffix(),
): PreparedChatImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsStream = open() ?: return null
    boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0 || width.toLong() * height.toLong() > MAX_CHAT_IMAGE_SOURCE_PIXELS) return null

    val orientation = open()?.use(::readImageExifOrientation) ?: ExifInterface.ORIENTATION_NORMAL
    val decodeOptions =
        BitmapFactory.Options().apply {
            inSampleSize = chatImageSampleSize(width, height)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    val decoded =
        try {
            open()?.use { BitmapFactory.decodeStream(it, null, decodeOptions) }
        } catch (_: OutOfMemoryError) {
            null
        } ?: return null
    val oriented =
        try {
            val matrix = imageExifMatrix(orientation)
            if (matrix.isIdentity) {
                decoded
            } else {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    decoded.recycle()
                }
            }
        } catch (_: OutOfMemoryError) {
            if (!decoded.isRecycled) decoded.recycle()
            return null
        } catch (_: Exception) {
            if (!decoded.isRecycled) decoded.recycle()
            return null
        }

    return try {
        try {
            encodeAndStageChatImage(oriented, cacheDirectory, generateChatImageFileName(nowMs, suffix))
        } catch (_: OutOfMemoryError) {
            null
        }
    } finally {
        if (!oriented.isRecycled) oriented.recycle()
    }
}

private fun encodeAndStageChatImage(
    source: Bitmap,
    cacheDirectory: Path,
    fileName: String,
): PreparedChatImage? {
    val targetDir = cacheDirectory.resolve("chat_image_uploads")
    Files.createDirectories(targetDir)
    val output = ByteArrayOutputStream()
    val maxEdges = listOf(MAX_CHAT_IMAGE_EDGE_PX, 1_600, 1_280, 960)
    for (edgeLimit in maxEdges) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val scaled = scaleForChatImage(source, edgeLimit)
        var flattenedRef: Bitmap? = null
        try {
            val opaque = flattenAlphaForJpeg(scaled)
            flattenedRef = opaque
            if (scaled !== source && scaled !== opaque && !scaled.isRecycled) scaled.recycle()
            for (quality in listOf(86, 78, 68, 58, 48)) {
                output.reset()
                if (opaque.compress(Bitmap.CompressFormat.JPEG, quality, output) &&
                    output.size().toLong() in 1..ChannelFiles.MAX_CHAT_IMAGE_UPLOAD_BYTES
                ) {
                    val bytes = output.toByteArray()
                    val preview =
                        try {
                            decodeChatThumbnailFromBytes(bytes, MAX_CHAT_IMAGE_PREVIEW_EDGE_PX)
                        } catch (_: OutOfMemoryError) {
                            null
                        } ?: return null
                    val staged = Files.createTempFile(targetDir, "chat-img-", ".jpg")
                    try {
                        Files.write(staged, bytes)
                    } catch (_: Exception) {
                        Files.deleteIfExists(staged)
                        preview.recycle()
                        return null
                    }
                    return PreparedChatImage(fileName, staged, bytes.size.toLong(), preview)
                }
            }
        } finally {
            val flattened = flattenedRef
            if (flattened != null && flattened !== scaled && flattened !== source && !flattened.isRecycled) {
                flattened.recycle()
            }
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
        }
    }
    return null
}

private fun scaleForChatImage(
    source: Bitmap,
    maxEdge: Int,
): Bitmap {
    val longest = maxOf(source.width, source.height)
    if (longest <= maxEdge) return source
    val scale = maxEdge.toFloat() / longest.toFloat()
    val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
    val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
}

private fun flattenAlphaForJpeg(source: Bitmap): Bitmap {
    if (!source.hasAlpha()) return source
    val opaque = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    Canvas(opaque).apply {
        drawColor(Color.WHITE)
        drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
    }
    return opaque
}

internal fun decodeChatThumbnailFromBytes(
    bytes: ByteArray,
    maxEdgePx: Int = MAX_CHAT_IMAGE_PREVIEW_EDGE_PX,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sampleSize = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > maxEdgePx) sampleSize *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
