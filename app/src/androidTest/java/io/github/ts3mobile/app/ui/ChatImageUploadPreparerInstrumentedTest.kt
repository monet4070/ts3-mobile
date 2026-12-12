package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.protocol.ChannelFiles
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class ChatImageUploadPreparerInstrumentedTest {
    @Test
    fun prepareChatImageCompressesRealJpegAndAlphaPngUnderLimit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheDir = context.cacheDir.toPath()

        val jpegBytes = encodeSampleBitmap(width = 2_400, height = 1_600, format = Bitmap.CompressFormat.JPEG)
        val preparedJpeg =
            prepareChatImage(
                open = { ByteArrayInputStream(jpegBytes) },
                cacheDirectory = cacheDir,
            )
        assertNotNull("Expected real JPEG image to prepare successfully", preparedJpeg)
        val jpeg = checkNotNull(preparedJpeg)
        try {
            assertTrue(jpeg.byteSize in 1..ChannelFiles.MAX_CHAT_IMAGE_UPLOAD_BYTES)
            assertTrue(Files.exists(jpeg.stagedFile))
            assertTrue(jpeg.preview.width > 0 && jpeg.preview.height > 0)
        } finally {
            jpeg.discard()
        }

        val pngBytes = encodeSampleBitmap(width = 640, height = 480, format = Bitmap.CompressFormat.PNG)
        val preparedPng =
            prepareChatImage(
                open = { ByteArrayInputStream(pngBytes) },
                cacheDirectory = cacheDir,
            )
        assertNotNull("Expected real alpha PNG image to prepare successfully", preparedPng)
        val png = checkNotNull(preparedPng)
        try {
            assertTrue(png.byteSize in 1..ChannelFiles.MAX_CHAT_IMAGE_UPLOAD_BYTES)
            assertTrue(Files.exists(png.stagedFile))
        } finally {
            png.discard()
        }
    }

    private fun encodeSampleBitmap(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(bitmap).drawColor(Color.rgb(180, 96, 58))
            ByteArrayOutputStream().also { out ->
                bitmap.compress(format, 92, out)
            }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
