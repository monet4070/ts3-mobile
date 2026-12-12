package io.github.ts3mobile.protocol

import java.nio.file.Path

/** Transport for the current channel; a staged file belongs to its caller. */
interface ChannelFiles {
    fun isCurrent(): Boolean = true

    val supportsUpload: Boolean get() = false

    val supportsManage: Boolean get() = false

    suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>>

    suspend fun stageDownload(
        remotePath: String,
        privateDirectory: Path,
    ): ChannelFileResult<Path>

    suspend fun stageDownload(
        remotePath: String,
        privateDirectory: Path,
        maxBytes: Long,
    ): ChannelFileResult<Path> = stageDownload(remotePath, privateDirectory)

    /** Progress is reported on the transfer thread. The caller keeps the staged file stable until this returns. */
    suspend fun upload(
        remotePath: String,
        stagedFile: Path,
        overwrite: Boolean = false,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): ChannelFileResult<Unit> = ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)

    suspend fun createDirectory(remotePath: String): ChannelFileResult<Unit> = ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)

    suspend fun delete(remotePath: String): ChannelFileResult<Unit> = ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)

    companion object {
        const val MAX_UPLOAD_BYTES = 20L * 1024 * 1024
        const val MAX_IMAGE_PREVIEW_BYTES = 10L * 1024 * 1024
        const val MAX_CHAT_IMAGE_UPLOAD_BYTES = 4L * 1024 * 1024
        const val MAX_CHAT_IMAGE_AUTO_PREVIEW_BYTES = 4L * 1024 * 1024
    }
}

data class ChannelFileEntry(val name: String, val directory: Boolean, val size: Long) {
    override fun toString(): String = "ChannelFileEntry(directory=$directory, size=$size)"
}

sealed interface ChannelFileResult<out Value> {
    data class Success<Value>(val value: Value) : ChannelFileResult<Value> {
        override fun toString(): String = "ChannelFileResult.Success(<redacted>)"
    }

    data class Failed(val reason: ChannelFileFailure) : ChannelFileResult<Nothing>
}

enum class ChannelFileFailure {
    INVALID_PATH,
    SESSION_CHANGED,
    BUSY,
    REJECTED,
    TIMED_OUT,
    RECONNECT_REQUIRED,
    INVALID_RESPONSE,
    TOO_LARGE,
    IO,
    ALREADY_EXISTS,
    PERMISSION_DENIED,
    QUOTA_EXCEEDED,
    UNSUPPORTED,
    AVATAR_UPDATE_FAILED,
    INVALID_CHANNEL_PASSWORD,
    REPLACEMENT_UNCONFIRMED,
}

fun String.isChannelFileName(): Boolean =
    isNotBlank() && this != "." && this != ".." && length <= 255 && toByteArray(Charsets.UTF_8).size <= 255 &&
        codePoints().noneMatch {
            it == '/'.code || it == '\\'.code || Character.isISOControl(it) ||
                Character.getType(it) == Character.FORMAT.toInt() || Character.getType(it) == Character.SURROGATE.toInt()
        }

fun String.isChannelFilePath(allowRoot: Boolean): Boolean {
    if (this == "/") return allowRoot
    if (!startsWith('/') || length > 1_024 || toByteArray(Charsets.UTF_8).size > 1_024) return false
    val parts = drop(1).split('/')
    return parts.size <= 32 && parts.all { it.isChannelFileName() }
}

private val PREVIEWABLE_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")

fun String.isPreviewableImageName(): Boolean {
    if (!isChannelFileName()) return false
    val ext = substringAfterLast('.', "").lowercase()
    return ext in PREVIEWABLE_IMAGE_EXTENSIONS
}
