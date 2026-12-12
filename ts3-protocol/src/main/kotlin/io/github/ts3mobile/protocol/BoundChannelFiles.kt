package io.github.ts3mobile.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference

internal class BoundChannelFiles(
    private val transport: Ts3jChannelFiles,
    private val channelId: Int,
    override val supportsUpload: Boolean = false,
    override val supportsManage: Boolean = supportsUpload,
    private val passwordHash: String = "",
    private val current: () -> Boolean,
) : ChannelFiles {
    override fun isCurrent(): Boolean = current()

    override suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>> {
        val result = runInterruptible(Dispatchers.IO) { transport.list(channelId, directory, passwordHash, current) }
        return if (current()) result else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    }

    override suspend fun upload(
        remotePath: String,
        stagedFile: Path,
        overwrite: Boolean,
        onProgress: (Long, Long) -> Unit,
    ): ChannelFileResult<Unit> {
        if (!supportsUpload) return ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)
        val result =
            withContext(Dispatchers.IO) {
                // Cancel transfer promptly, while the bounded commit/rollback can still use this live session.
                transport.upload(channelId, remotePath, stagedFile, overwrite, passwordHash, current, { isActive && current() }, onProgress)
            }
        return if (current()) result else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    }

    override suspend fun createDirectory(remotePath: String): ChannelFileResult<Unit> {
        if (!supportsManage) return ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)
        val result = runInterruptible(Dispatchers.IO) { transport.createDirectory(channelId, remotePath, passwordHash, current) }
        return if (current()) result else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    }

    override suspend fun delete(remotePath: String): ChannelFileResult<Unit> {
        if (!supportsManage) return ChannelFileResult.Failed(ChannelFileFailure.UNSUPPORTED)
        val result = runInterruptible(Dispatchers.IO) { transport.delete(channelId, remotePath, passwordHash, current) }
        return if (current()) result else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    }

    override suspend fun stageDownload(
        remotePath: String,
        privateDirectory: Path,
    ): ChannelFileResult<Path> = stageDownload(remotePath, privateDirectory, ChannelFiles.MAX_UPLOAD_BYTES)

    override suspend fun stageDownload(
        remotePath: String,
        privateDirectory: Path,
        maxBytes: Long,
    ): ChannelFileResult<Path> = stageDownload(remotePath, privateDirectory, maxBytes, automatic = false)

    suspend fun stageDownload(
        remotePath: String,
        privateDirectory: Path,
        maxBytes: Long,
        automatic: Boolean,
    ): ChannelFileResult<Path> {
        val staged = AtomicReference<Path?>()
        try {
            val result =
                runInterruptible(Dispatchers.IO) {
                    transport.download(channelId, remotePath, privateDirectory, passwordHash, maxBytes, automatic, current).also {
                        if (it is ChannelFileResult.Success) staged.set(it.value)
                    }
                }
            if (!current()) return ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
            staged.set(null)
            return result
        } finally {
            staged.get()?.let {
                try {
                    Files.deleteIfExists(it)
                } catch (_: IOException) {
                    System.err.println("TS3_FILE: discarding a staged download failed")
                }
            }
        }
    }
}
