package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChannelFileImageOrientationTest {
    @Test fun cameraRotationTurnsTheLeftSideIntoTheTopOfThePreview() {
        withPreview(ExifInterface.ORIENTATION_ROTATE_90) { preview ->
            assertEquals(64, preview.width)
            assertEquals(96, preview.height)
            assertTrue(Color.red(preview.getPixel(32, 12)) > 200)
            assertTrue(Color.blue(preview.getPixel(32, 84)) > 200)
        }
    }

    @Test fun mirroredRotationSwapsTheSidesOfTheTurnedPreview() {
        withPreview(ExifInterface.ORIENTATION_TRANSVERSE) { preview ->
            assertEquals(64, preview.width)
            assertEquals(96, preview.height)
            assertTrue(Color.blue(preview.getPixel(32, 12)) > 200)
            assertTrue(Color.red(preview.getPixel(32, 84)) > 200)
        }
    }

    private fun withPreview(
        orientation: Int,
        check: (Bitmap) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("channel-image-exif", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.RED)
                drawRect(48f, 0f, 96f, 64f, Paint().apply { color = Color.BLUE })
            }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            val preview = checkNotNull(decodeChannelFileImagePreview(file.toPath()))
            try {
                check(preview)
            } finally {
                preview.recycle()
            }
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }
}
