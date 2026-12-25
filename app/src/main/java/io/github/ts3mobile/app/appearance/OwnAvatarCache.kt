package io.github.ts3mobile.app.appearance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

private const val MAX_AVATAR_THUMBNAIL_PX = 128
private const val MAX_STORED_AVATARS = 32
private const val MEMORY_CACHE_ENTRIES = 8

internal fun ownAvatarCacheKey(
    host: String,
    port: Int,
    identityProfileId: String?,
): String? {
    val normalizedHost = host.trim().lowercase(Locale.ROOT)
    if (normalizedHost.isEmpty() || port !in 1..65535) return null
    val payload = "$normalizedHost\n$port\n${identityProfileId.orEmpty()}"
    val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            append(HEX_CHARS[value ushr 4])
            append(HEX_CHARS[value and 0x0F])
        }
    }
}

private const val HEX_CHARS = "0123456789abcdef"

/**
 * Private, non-backed-up thumbnail cache of the user's own server avatar, keyed by hashed
 * `(host, port, identityProfileId)` so each server and identity shows its own avatar on the
 * connection screen without storing plaintext server addresses in filenames.
 */
internal class OwnAvatarCache(private val directory: File) {
    private val memoryLock = Any()
    private val memory = LruCache<String, Bitmap>(MEMORY_CACHE_ENTRIES)
    private val diskMutex = Mutex()
    private val operationGeneration = AtomicLong(0L)
    private val mutableRevision = MutableStateFlow(0)
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    fun cached(
        host: String,
        port: Int,
        identityProfileId: String?,
    ): Bitmap? {
        val key = ownAvatarCacheKey(host, port, identityProfileId) ?: return null
        return synchronized(memoryLock) { memory.get(key)?.takeIf { !it.isRecycled } }
    }

    suspend fun read(
        host: String,
        port: Int,
        identityProfileId: String?,
    ): Bitmap? {
        val key = ownAvatarCacheKey(host, port, identityProfileId) ?: return null
        synchronized(memoryLock) {
            memory.get(key)?.takeIf { !it.isRecycled }?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            diskMutex.withLock {
                currentCoroutineContext().ensureActive()
                val operation = operationGeneration.get()
                val file = avatarFile(key)
                if (!file.isFile) return@withLock null
                val decoded = runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull()
                if (decoded == null) {
                    runCatching { file.delete() }
                    return@withLock null
                }
                if (operationGeneration.get() != operation) {
                    decoded.recycle()
                    return@withLock null
                }
                synchronized(memoryLock) { memory.put(key, decoded) }
                decoded
            }
        }
    }

    suspend fun save(
        host: String,
        port: Int,
        identityProfileId: String?,
        bitmap: Bitmap,
    ) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return
        val key = ownAvatarCacheKey(host, port, identityProfileId) ?: return
        val thumbnail = scaleThumbnail(bitmap)
        val operation = operationGeneration.incrementAndGet()
        var written = false
        try {
            written =
                withContext(Dispatchers.IO) {
                    diskMutex.withLock {
                        currentCoroutineContext().ensureActive()
                        if (operationGeneration.get() != operation) return@withLock false
                        if (!directory.exists() && !directory.mkdirs()) return@withLock false
                        val target = avatarFile(key)
                        val tempPath = Files.createTempFile(directory.toPath(), "$key-", ".tmp")
                        var moved = false
                        try {
                            FileOutputStream(tempPath.toFile()).use { out ->
                                check(thumbnail.compress(Bitmap.CompressFormat.PNG, 100, out))
                            }
                            currentCoroutineContext().ensureActive()
                            if (operationGeneration.get() != operation) return@withLock false
                            try {
                                Files.move(
                                    tempPath,
                                    target.toPath(),
                                    StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING,
                                )
                            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                                Files.move(tempPath, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            }
                            moved = true
                            trimOverflow()
                            true
                        } finally {
                            if (!moved) runCatching { Files.deleteIfExists(tempPath) }
                        }
                    }
                }
            if (written) {
                synchronized(memoryLock) { memory.put(key, thumbnail) }
                mutableRevision.update { it + 1 }
            }
        } finally {
            if (!written && thumbnail !== bitmap && !thumbnail.isRecycled) thumbnail.recycle()
        }
    }

    suspend fun clear(
        host: String,
        port: Int,
        identityProfileId: String?,
    ) {
        val key = ownAvatarCacheKey(host, port, identityProfileId) ?: return
        operationGeneration.incrementAndGet()
        val existedInMemory = synchronized(memoryLock) { memory.remove(key) != null }
        val existedOnDisk =
            withContext(Dispatchers.IO) {
                diskMutex.withLock {
                    val file = avatarFile(key)
                    val tempPrefix = "$key-"
                    directory.listFiles { entry -> entry.isFile && entry.name.startsWith(tempPrefix) }
                        ?.forEach { runCatching { it.delete() } }
                    file.exists() && runCatching { file.delete() }.getOrDefault(false)
                }
            }
        if (existedInMemory || existedOnDisk) {
            mutableRevision.update { it + 1 }
        }
    }

    private fun avatarFile(key: String): File = File(directory, "$key.png")

    private fun trimOverflow() {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".png") } ?: return
        if (files.size <= MAX_STORED_AVATARS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_STORED_AVATARS)
            .forEach { runCatching { it.delete() } }
    }

    private fun scaleThumbnail(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height
        val longest = maxOf(width, height)
        if (longest <= MAX_AVATAR_THUMBNAIL_PX) {
            return source.copy(Bitmap.Config.ARGB_8888, false) ?: source
        }
        val ratio = MAX_AVATAR_THUMBNAIL_PX.toFloat() / longest.toFloat()
        val targetW = (width * ratio).toInt().coerceAtLeast(1)
        val targetH = (height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }
}
