package io.github.ts3mobile.app.documents

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.isChannelFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

internal class UploadDocumentMetadata(val displayName: String? = null, val size: Long? = null)

internal fun readUploadMetadata(
    resolver: ContentResolver,
    uri: Uri,
): UploadDocumentMetadata =
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
        val size =
            cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }
                ?.let { cursor.getString(it)?.toLongOrNull()?.takeIf { bytes -> bytes >= 0 } }
        UploadDocumentMetadata(name, size)
    } ?: UploadDocumentMetadata()

internal fun sanitizeChannelUploadName(raw: String?): String {
    if (raw != null && raw.isChannelFileName()) return raw
    val clean =
        buildString {
            raw.orEmpty().codePoints().forEach { codePoint ->
                if (codePoint == '/'.code || codePoint == '\\'.code || Character.isISOControl(codePoint) ||
                    Character.getType(codePoint) in setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt())
                ) {
                    append('_')
                } else {
                    appendCodePoint(codePoint)
                }
            }
        }.takeUnless { it.isBlank() || it == "." || it == ".." } ?: return "upload"

    val extensionIndex = clean.lastIndexOf('.')
    val extension =
        clean.substring(extensionIndex.coerceAtLeast(0)).takeIf {
            extensionIndex > 0 && it.toByteArray(Charsets.UTF_8).size <= 64
        }.orEmpty()
    val base = clean.dropLast(extension.length)
    val budget = 255 - extension.toByteArray(Charsets.UTF_8).size
    var end = 0
    var bytes = 0
    while (end < base.length) {
        val count = Character.charCount(base.codePointAt(end))
        bytes += base.substring(end, end + count).toByteArray(Charsets.UTF_8).size
        if (bytes > budget) break
        end += count
    }
    return (base.substring(0, end) + extension).takeIf(String::isChannelFileName) ?: "upload"
}

/** The open source controls the length, regardless of provider metadata. */
internal suspend fun <Value> withStagedUpload(
    privateDirectory: Path,
    current: () -> Boolean,
    open: () -> InputStream?,
    use: suspend (Path) -> ChannelFileResult<Value>,
): ChannelFileResult<Value> {
    var staged: Path? = null
    return try {
        val path =
            runInterruptible(Dispatchers.IO) {
                if (!current()) throw UploadStagingFailure(ChannelFileFailure.SESSION_CHANGED)
                Files.createTempFile(privateDirectory, "ts3-upload-", ".part").also { path ->
                    // Retain ownership before reading so cancellation at the dispatcher boundary still cleans it up.
                    staged = path
                    val source = open() ?: throw IOException()
                    source.use { input ->
                        Files.newOutputStream(path).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                                if (!current()) throw UploadStagingFailure(ChannelFileFailure.SESSION_CHANGED)
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > ChannelFiles.MAX_UPLOAD_BYTES) throw UploadStagingFailure(ChannelFileFailure.TOO_LARGE)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
            }
        if (current()) use(path) else ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
    } catch (error: UploadStagingFailure) {
        ChannelFileResult.Failed(error.reason)
    } catch (_: IOException) {
        ChannelFileResult.Failed(ChannelFileFailure.IO)
    } catch (_: SecurityException) {
        ChannelFileResult.Failed(ChannelFileFailure.IO)
    } finally {
        staged?.let(::removeVerifiedStaging)
    }
}

private class UploadStagingFailure(val reason: ChannelFileFailure) : IOException()
