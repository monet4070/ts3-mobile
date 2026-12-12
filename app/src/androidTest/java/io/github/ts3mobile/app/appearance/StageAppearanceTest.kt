package io.github.ts3mobile.app.appearance

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.ui.firstAvatarGlyph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class StageAppearanceTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun cropIsTheOnlyPersistedImageAndSelectionsSurviveReload() =
        runBlocking {
            val file = File.createTempFile("stage", ".bin", cache).also { check(it.delete()) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val image = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)
            try {
                Canvas(image).apply {
                    drawColor(Color.RED)
                    drawRect(100f, 0f, 300f, 100f, Paint().apply { color = Color.BLUE })
                }
                val store = StageAppearanceStore(file, scope)
                withTimeout(5000) {
                    val start = store.state.first { !it.loading }
                    assertEquals(StageBackground.ORBIT, start.background)
                    assertFalse(start.failed)
                    store.apply(image, StageCrop(), .5f)
                    store.select(AvatarStyle.MONO)
                    store.reduceMotion(true)
                    store.state.first { it.reduceMotion }
                    val loaded = StageAppearanceStore(file, scope)
                    val saved = loaded.state.first { !it.loading }
                    assertEquals(AvatarStyle.MONO, saved.avatar)
                    assertEquals(StageBackground.CUSTOM, saved.background)
                    assertEquals(.5f, saved.dim)
                    val crop = checkNotNull(saved.photo)
                    assertEquals(200, crop.width)
                    assertEquals(100, crop.height)
                    for (x in listOf(0, 100, 199)) assertTrue(Color.blue(crop.getPixel(x, 25)) > 245)
                    loaded.select(StageBackground.TIDE)
                    assertTrue(loaded.state.first { it.background == StageBackground.TIDE }.photo != null)
                    loaded.select(StageBackground.CUSTOM)
                    loaded.removePhoto()
                    val removed = loaded.state.first { it.background == StageBackground.HILLS }
                    assertNull(removed.photo)
                    assertTrue(file.length() < 128)
                    assertEquals(Color.RED, image.getPixel(0, 0))
                }
            } finally {
                scope.cancel()
                file.delete()
                image.recycle()
            }
        }

    @Test fun invalidReplacementPreservesTheLastConfirmedSelection() =
        runBlocking {
            val file = File.createTempFile("stage", ".bin", cache).also { check(it.delete()) }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                withTimeout(5000) {
                    val store = StageAppearanceStore(file, scope)
                    store.select(StageBackground.CITY)
                    store.state.first { it.background == StageBackground.CITY }
                    store.select(StageBackground.CUSTOM)
                    assertEquals(StageBackground.CITY, store.state.first { it.failed }.background)
                    store.reload()
                    assertEquals(StageBackground.CITY, store.state.first { !it.failed }.background)
                }
            } finally {
                scope.cancel()
                file.delete()
            }
        }

    @Test fun rotationAndInvalidInputsAreHandledBeforeCrop() {
        val file = File.createTempFile("stage", ".jpg", cache)
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val photo = decodeStagePhoto(file.readBytes())
            assertEquals(64, photo.width)
            assertEquals(96, photo.height)
            assertEquals(96, StageCrop(3f, 1f, 1f).bounds(photo).bottom)
            assertThrows(IOException::class.java) { decodeStagePhoto(byteArrayOf(1, 2, 3)) }
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    @Test fun avatarGlyphPreservesCombiningMarksAndJoinedEmoji() {
        assertEquals("林", firstAvatarGlyph("  林一"))
        assertEquals("e\u0301", firstAvatarGlyph("e\u0301mile"))
        assertEquals("👩🏽‍💻", firstAvatarGlyph("👩🏽‍💻 Eve"))
        assertEquals("", firstAvatarGlyph("  "))
    }
}
