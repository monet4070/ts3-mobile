package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.protocol.OwnAvatarControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class AvatarImageProcessorTest {
    @Test fun cropsAndRotatesFromExifButStripsLocationFromTheUploadedJpeg() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("avatar-exif", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).apply {
                drawColor(Color.RED)
                drawRect(0f, 400f, 400f, 800f, Paint().apply { color = Color.BLUE })
            }
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            ExifInterface(source.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "30/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                saveAttributes()
            }
            val prepared = checkNotNull(prepareAvatar(source::inputStream))
            assertTrue(prepared.bytes.size in 1..OwnAvatarControl.MAX_UPLOAD_BYTES)
            val preview = prepared.preview
            assertEquals(300, preview.width)
            assertEquals(300, preview.height)
            assertTrue(Color.blue(preview.getPixel(40, 150)) > 200)
            assertTrue(Color.red(preview.getPixel(260, 150)) > 200)
            val encoded = ExifInterface(prepared.bytes.inputStream())
            assertNull(encoded.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertEquals(
                ExifInterface.ORIENTATION_UNDEFINED,
                encoded.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED),
            )
            preview.recycle()
        } finally {
            bitmap.recycle()
            source.delete()
        }
    }

    @Test fun rejectsNonImageInput() {
        assertNull(prepareAvatar { byteArrayOf(1, 2, 3).inputStream() })
    }

    @Test fun transparentPixelsUseANeutralMatteInTheUploadedJpeg() {
        val bitmap = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream()
        try {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            val prepared = checkNotNull(prepareAvatar { bytes.toByteArray().inputStream() })
            try {
                val center = prepared.preview.getPixel(40, 40)
                assertTrue(Color.red(center) in 160..195)
                assertTrue(Color.green(center) in 150..185)
                assertTrue(Color.blue(center) in 140..176)
            } finally {
                prepared.preview.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
