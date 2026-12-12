package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import io.github.ts3mobile.app.documents.removeVerifiedStaging
import io.github.ts3mobile.protocol.AttachmentDownload
import io.github.ts3mobile.protocol.ChannelAttachment
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path

internal sealed interface ChatInlineImageState {
    data object Loading : ChatInlineImageState

    data class Ready(val bitmap: Bitmap) : ChatInlineImageState

    data object Manual : ChatInlineImageState

    data object TooLarge : ChatInlineImageState

    data class Failed(val reason: ChannelFileFailure?) : ChatInlineImageState
}

private const val MAX_INLINE_CACHE_BYTES = 16 * 1024 * 1024
private const val MAX_INLINE_THUMBNAIL_EDGE_PX = 720
private const val MAX_INLINE_SOURCE_EDGE_PX = 16_384

/**
 * Session-scoped in-memory LRU cache and single-slot serial loader for same-server
 * `ts3file://` chat image previews. Never fetches external URLs and always removes
 * staged temporary files immediately after decoding.
 */
internal class ChatInlineImageScope(
    private val scope: CoroutineScope,
    private val cacheDirectory: File,
    private val autoPreviewEnabled: () -> Boolean,
    private val openAttachment: (ChannelAttachment) -> AttachmentDownload?,
) {
    private class PreviewRequest(val automatic: Boolean) {
        lateinit var job: Job
        var started = false
    }

    private val automaticTransfers = Mutex()
    private val manualTransfers = Mutex()
    private val keyStates = mutableMapOf<String, MutableState<ChatInlineImageState>>()
    private val cache =
        object : LruCache<String, Bitmap>(MAX_INLINE_CACHE_BYTES) {
            override fun sizeOf(
                key: String,
                value: Bitmap,
            ): Int = value.allocationByteCount.coerceAtLeast(1)

            override fun entryRemoved(
                evicted: Boolean,
                key: String,
                oldValue: Bitmap,
                newValue: Bitmap?,
            ) {
                if (evicted && newValue == null) {
                    val holder = keyStates[key]
                    val current = holder?.value
                    if (current is ChatInlineImageState.Ready && current.bitmap === oldValue) {
                        holder.value = ChatInlineImageState.Manual
                        pruneKeyStateIfIdle(key)
                    }
                }
            }
        }
    private val jobs = mutableMapOf<String, PreviewRequest>()
    private val visibleCards = mutableMapOf<String, Int>()
    private val fullPreviewFiles = mutableSetOf<String>()

    fun stateFor(file: ChannelAttachment): ChatInlineImageState {
        val key = keyOf(file)
        val current = stateHolder(key).value
        if (current is ChatInlineImageState.Ready) {
            val cached = cache.get(key)
            if (cached != null && !cached.isRecycled) return current
            return ChatInlineImageState.Manual
        }
        return current
    }

    fun observeVisible(file: ChannelAttachment): () -> Unit {
        val key = keyOf(file)
        visibleCards[key] = (visibleCards[key] ?: 0) + 1
        request(file)
        return { releaseVisibleCard(key) }
    }

    private fun releaseVisibleCard(key: String) {
        val count = visibleCards[key] ?: return
        if (count > 1) {
            visibleCards[key] = count - 1
            return
        }
        visibleCards.remove(key)
        val pending = jobs[key]?.takeIf { it.automatic && !it.started }
        if (pending != null) {
            jobs.remove(key)
            resetKeyState(key)
            pending.job.cancel()
        } else {
            pruneKeyStateIfIdle(key)
        }
    }

    fun request(
        file: ChannelAttachment,
        userInitiated: Boolean = false,
    ) {
        val key = keyOf(file)
        if (cache.get(key)?.isRecycled == false) return
        val existing = keyStates[key]?.value
        if (!userInitiated && ((existing != null && existing != ChatInlineImageState.Manual) || !autoPreviewEnabled())) return
        if (jobs.containsKey(key) || key in fullPreviewFiles) return
        val maxBytes =
            if (userInitiated) {
                ChannelFiles.MAX_IMAGE_PREVIEW_BYTES
            } else {
                ChannelFiles.MAX_CHAT_IMAGE_AUTO_PREVIEW_BYTES
            }
        val request = PreviewRequest(automatic = !userInitiated)
        stateHolder(key).value = ChatInlineImageState.Loading
        request.job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val load = suspend { loadThumbnail(file, maxBytes, request) }
                    val outcome =
                        if (request.automatic) {
                            automaticTransfers.withLock {
                                val first = load()
                                if (first == ChatInlineImageState.Failed(ChannelFileFailure.BUSY) &&
                                    key in visibleCards &&
                                    autoPreviewEnabled()
                                ) {
                                    delay(AUTO_BUSY_RETRY_DELAY_MS)
                                    if (key in visibleCards && autoPreviewEnabled()) load() else null
                                } else {
                                    first
                                }
                            }
                        } else {
                            manualTransfers.withLock { load() }
                        }
                    if (jobs[key] !== request) return@launch
                    when {
                        outcome is ChatInlineImageState.Ready -> {
                            cache.put(key, outcome.bitmap)
                            stateHolder(key).value = outcome
                        }
                        outcome == null ||
                            (request.automatic && outcome == ChatInlineImageState.Failed(ChannelFileFailure.BUSY)) ->
                            resetKeyState(key)
                        else -> stateHolder(key).value = outcome
                    }
                } catch (cancelled: CancellationException) {
                    if (jobs[key] === request && keyStates[key]?.value == ChatInlineImageState.Loading) {
                        resetKeyState(key)
                    }
                    throw cancelled
                } finally {
                    if (jobs[key] === request) {
                        jobs.remove(key)
                        pruneKeyStateIfIdle(key)
                    }
                }
            }
        jobs[key] = request
        request.job.start()
    }

    suspend fun stageFullPreview(
        file: ChannelAttachment,
        stage: suspend () -> ChannelFileResult<Path>,
    ): ChannelFileResult<Path> {
        val key = keyOf(file)
        if (!fullPreviewFiles.add(key)) return ChannelFileResult.Failed(ChannelFileFailure.BUSY)
        try {
            jobs[key]?.let { thumbnail ->
                withContext(NonCancellable) {
                    thumbnail.job.cancelAndJoin()
                    // A job cancelled before entering its body never runs its finally block.
                    if (jobs[key] === thumbnail) {
                        jobs.remove(key)
                        resetKeyState(key)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            return stage()
        } finally {
            fullPreviewFiles.remove(key)
            pruneKeyStateIfIdle(key)
        }
    }

    fun clear() {
        jobs.values.toList().forEach { it.job.cancel() }
        jobs.clear()
        visibleCards.clear()
        cache.evictAll()
        keyStates.values.forEach { it.value = ChatInlineImageState.Manual }
        keyStates.clear()
    }

    private fun stateHolder(key: String): MutableState<ChatInlineImageState> =
        keyStates.getOrPut(key) { mutableStateOf(ChatInlineImageState.Manual) }

    private fun resetKeyState(key: String) {
        keyStates[key]?.value = ChatInlineImageState.Manual
        pruneKeyStateIfIdle(key)
    }

    private fun pruneKeyStateIfIdle(key: String) {
        if (key in visibleCards || key in jobs || key in fullPreviewFiles) return
        if (keyStates[key]?.value == ChatInlineImageState.Manual) {
            keyStates.remove(key)
        }
    }

    private suspend fun loadThumbnail(
        file: ChannelAttachment,
        maxBytes: Long,
        request: PreviewRequest,
    ): ChatInlineImageState? {
        val dir =
            withContext(Dispatchers.IO) {
                File(cacheDirectory, "chat_inline_preview").apply { mkdirs() }.toPath()
            }
        if (request.automatic && !autoPreviewEnabled()) return null
        val download = openAttachment(file) ?: return ChatInlineImageState.Failed(ChannelFileFailure.SESSION_CHANGED)
        request.started = true
        val result = if (request.automatic) download.stageAutomatic(dir, maxBytes) else download.stage(dir, maxBytes)
        return when (result) {
            is ChannelFileResult.Failed ->
                when (result.reason) {
                    ChannelFileFailure.TOO_LARGE -> ChatInlineImageState.TooLarge
                    else -> ChatInlineImageState.Failed(result.reason)
                }
            is ChannelFileResult.Success -> {
                val bitmap =
                    try {
                        withContext(Dispatchers.IO) { decodeChatInlineThumbnail(result.value, maxBytes) }
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { removeVerifiedStaging(result.value) }
                    }
                if (bitmap != null) {
                    ChatInlineImageState.Ready(bitmap)
                } else {
                    ChatInlineImageState.Failed(null)
                }
            }
        }
    }

    private fun keyOf(file: ChannelAttachment): String = "${file.channelId}:${file.directory}/${file.fileName}"

    private companion object {
        const val AUTO_BUSY_RETRY_DELAY_MS = 600L
    }
}

internal fun decodeChatInlineThumbnail(
    stagedPath: Path,
    maxBytes: Long = ChannelFiles.MAX_IMAGE_PREVIEW_BYTES,
): Bitmap? =
    try {
        val file = stagedPath.toFile()
        if (!file.isFile || file.length() !in 1..maxBytes) {
            null
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width !in 1..MAX_INLINE_SOURCE_EDGE_PX || height !in 1..MAX_INLINE_SOURCE_EDGE_PX) {
                null
            } else {
                var sampleSize = 1
                while (maxOf(width, height) / sampleSize > MAX_INLINE_THUMBNAIL_EDGE_PX) sampleSize *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val matrix = imageExifMatrix(file.inputStream().use(::readImageExifOrientation))
                val source = BitmapFactory.decodeFile(file.path, options) ?: return null
                if (matrix.isIdentity) {
                    source
                } else {
                    try {
                        Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                    } finally {
                        source.recycle()
                    }
                }
            }
        }
    } catch (_: Exception) {
        null
    }
