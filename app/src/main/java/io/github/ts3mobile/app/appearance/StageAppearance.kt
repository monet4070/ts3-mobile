package io.github.ts3mobile.app.appearance

import android.graphics.Bitmap
import android.util.AtomicFile
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.ts3mobile.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

internal enum class StageBackground(val label: Int, val image: Int? = null) {
    ORBIT(R.string.stage_orbit, R.drawable.stage_orbit),
    HILLS(R.string.stage_hills, R.drawable.stage_hills),
    TIDE(R.string.stage_tide, R.drawable.stage_tide),
    CITY(R.string.stage_city, R.drawable.stage_city),
    SOLID(R.string.stage_solid),
    CUSTOM(R.string.stage_custom),
}

internal enum class AvatarStyle(val label: Int) {
    WARM(R.string.avatar_warm),
    MONO(R.string.avatar_mono),
    CLASSIC(R.string.avatar_classic),
}

internal data class StageAppearance(
    val background: StageBackground = StageBackground.ORBIT,
    val avatar: AvatarStyle = AvatarStyle.WARM,
    val reduceMotion: Boolean = false,
    val dim: Float = .4f,
    val photo: Bitmap? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

internal val LocalStage = staticCompositionLocalOf { StageAppearance() }

// Store only the confirmed, metadata-free crop. A single rename commits the photo and selection together.
internal class StageAppearanceStore(file: File, private val scope: CoroutineScope) {
    private val disk = AtomicFile(file)
    private val mutex = Mutex()
    private val current = MutableStateFlow(StageAppearance(loading = true))
    val state = current.asStateFlow()
    private var encoded: ByteArray? = null

    init {
        reload()
    }

    fun reload() =
        runOperation {
            if (!disk.baseFile.exists() && !File(disk.baseFile.path + ".bak").exists()) return@runOperation StageAppearance()
            DataInputStream(disk.openRead().buffered()).use { input ->
                check(input.readInt() == 1)
                val background = StageBackground.valueOf(input.readUTF())
                val avatar = AvatarStyle.valueOf(input.readUTF())
                val reduceMotion = input.readBoolean()
                val dim = input.readFloat()
                check(dim in 0.25f..0.8f)
                val length = input.readInt()
                check(length in 0..MAX_STORED_BYTES)
                val image = if (length == 0) null else ByteArray(length).also { input.readFully(it) }
                val photo = image?.let(::decodeStagePhoto)
                check(photo != null || background != StageBackground.CUSTOM)
                encoded = image
                StageAppearance(background, avatar, reduceMotion, dim, photo)
            }
        }

    fun select(background: StageBackground) = update { it.copy(background = background) }

    fun select(avatar: AvatarStyle) = update { it.copy(avatar = avatar) }

    fun reduceMotion(enabled: Boolean) = update { it.copy(reduceMotion = enabled) }

    fun apply(
        source: Bitmap,
        crop: StageCrop,
        dim: Float,
    ) = update {
        it.copy(background = StageBackground.CUSTOM, photo = crop.render(source), dim = dim.coerceIn(.25f, .8f))
    }

    fun removePhoto() =
        update {
            it.copy(background = if (it.background == StageBackground.CUSTOM) StageBackground.HILLS else it.background, photo = null)
        }

    private fun update(change: (StageAppearance) -> StageAppearance) =
        runOperation {
            val previous = current.value
            val next = change(previous).copy(loading = false, failed = false)
            check(next.background != StageBackground.CUSTOM || next.photo != null)
            val image =
                if (next.photo === previous.photo) {
                    encoded
                } else {
                    next.photo?.let { photo ->
                        ByteArrayOutputStream().use {
                            if (!photo.compress(Bitmap.CompressFormat.JPEG, 94, it)) throw IOException("Cannot encode photo")
                            it.toByteArray()
                        }
                    }
                }
            val confirmed = if (next.photo === previous.photo) next else next.copy(photo = image?.let(::decodeStagePhoto))
            check((image?.size ?: 0) <= MAX_STORED_BYTES)
            val out = disk.startWrite()
            try {
                val stream = DataOutputStream(out.buffered())
                stream.writeInt(1)
                stream.writeUTF(next.background.name)
                stream.writeUTF(next.avatar.name)
                stream.writeBoolean(next.reduceMotion)
                stream.writeFloat(next.dim)
                stream.writeInt(image?.size ?: 0)
                if (image != null) stream.write(image)
                stream.flush()
                disk.finishWrite(out)
            } catch (error: Throwable) {
                disk.failWrite(out)
                throw error
            }
            encoded = image
            confirmed
        }

    private fun runOperation(block: () -> StageAppearance) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            mutex.withLock {
                current.value =
                    try {
                        withContext(Dispatchers.IO) { block() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        current.value.copy(loading = false, failed = true)
                    } catch (_: OutOfMemoryError) {
                        current.value.copy(loading = false, failed = true)
                    }
            }
        }
    }

    private companion object {
        const val MAX_STORED_BYTES = 5 * 1024 * 1024
    }
}
