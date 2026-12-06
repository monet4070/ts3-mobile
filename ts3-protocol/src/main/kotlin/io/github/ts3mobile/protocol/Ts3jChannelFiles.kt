package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.command.CommandProcessException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

internal class Ts3jChannelFiles(
    private val socket: StateAwareTeamspeakClientSocket,
    private val sessionHost: String,
    private val transferMutex: Mutex,
    private val isSessionCurrent: () -> Boolean,
) {
    private val nextClientFtId = AtomicInteger(1)

    suspend fun listDirectory(
        channelId: Int,
        channelPassword: String,
        directory: String,
        isCurrent: () -> Boolean,
    ): ChannelFileResult<List<ChannelFileEntry>> {
        val normalized =
            ChannelAttachment.normalizeDirectory(directory)
                ?: return ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE)
        if (!isCurrent() || !isSessionCurrent()) return ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
        if (!transferMutex.tryLock()) return ChannelFileResult.Failed(ChannelFileFailure.BUSY)
        return try {
            withContext(Dispatchers.IO) {
                if (!isCurrent() || !isSessionCurrent()) {
                    return@withContext ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                }
                val rows =
                    socket.executeSingleCommand(
                        name = "ftgetfilelist",
                        parameters =
                            listOf(
                                "cid" to channelId.toString(),
                                "cpw" to channelPassword,
                                "path" to normalized,
                            ),
                        timeoutMs = COMMAND_TIMEOUT_MS,
                    )
                val entries = ArrayList<ChannelFileEntry>()
                for (row in rows) {
                    val name = row["name"]?.takeIf { ChannelAttachment.isSafeSingleName(it) } ?: continue
                    val type = row["type"]?.toIntOrNull() ?: 1
                    val size = row["size"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val datetime = row["datetime"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    entries.add(
                        ChannelFileEntry(
                            name = name,
                            directory = type == 0,
                            size = size,
                            modifiedSeconds = datetime,
                        ),
                    )
                }
                if (!isCurrent() || !isSessionCurrent()) {
                    ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                } else {
                    ChannelFileResult.Success(entries)
                }
            }
        } catch (error: CommandException) {
            if (error.errorId == TS3_ERROR_DATABASE_EMPTY_RESULT) {
                ChannelFileResult.Success(emptyList())
            } else {
                ChannelFileResult.Failed(mapCommandFailure(error.errorId))
            }
        } catch (error: CommandProcessException) {
            val code = error.serverErrorCode()
            if (code == TS3_ERROR_DATABASE_EMPTY_RESULT) {
                ChannelFileResult.Success(emptyList())
            } else {
                ChannelFileResult.Failed(mapCommandFailure(code))
            }
        } catch (_: TimeoutException) {
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: IOException) {
            ChannelFileResult.Failed(ChannelFileFailure.IO)
        } catch (_: Exception) {
            ChannelFileResult.Failed(ChannelFileFailure.FAILED)
        } finally {
            transferMutex.unlock()
        }
    }

    suspend fun downloadToFile(
        channelId: Int,
        channelPassword: String,
        remotePath: String,
        cacheDirectory: Path,
        maxBytes: Long = MAX_FILE_DOWNLOAD_BYTES,
        isCurrent: () -> Boolean,
    ): ChannelFileResult<Path> {
        if (!isCurrent() || !isSessionCurrent()) return ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
        if (!transferMutex.tryLock()) return ChannelFileResult.Failed(ChannelFileFailure.BUSY)
        var stagedPath: Path? = null
        return try {
            withContext(Dispatchers.IO) {
                if (!isCurrent() || !isSessionCurrent()) {
                    return@withContext ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                }
                val ticket =
                    negotiateDownload(channelId, channelPassword, remotePath)
                        ?: return@withContext ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE)
                if (ticket.status != 0) {
                    return@withContext ChannelFileResult.Failed(mapStatusFailure(ticket.status))
                }
                if (ticket.size < 0L || ticket.size > maxBytes) {
                    return@withContext ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE)
                }
                Files.createDirectories(cacheDirectory)
                val temp = Files.createTempFile(cacheDirectory, "ts3-download-", ".part")
                stagedPath = temp
                streamTcpTransfer(ticket) { input ->
                    Files.newOutputStream(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { out ->
                        copyExactBytes(input, ticket.size, isCurrent) { buffer, count ->
                            out.write(buffer, 0, count)
                        }
                    }
                }
                if (!isCurrent() || !isSessionCurrent()) {
                    Files.deleteIfExists(temp)
                    stagedPath = null
                    ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                } else {
                    stagedPath = null
                    ChannelFileResult.Success(temp)
                }
            }
        } catch (abort: TransferAbortException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(abort.reason)
        } catch (error: CommandException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(mapCommandFailure(error.errorId))
        } catch (error: CommandProcessException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(mapCommandFailure(error.serverErrorCode()))
        } catch (_: SocketTimeoutException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: TimeoutException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: IOException) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(ChannelFileFailure.IO)
        } catch (_: Exception) {
            stagedPath?.let { runCatching { Files.deleteIfExists(it) } }
            ChannelFileResult.Failed(ChannelFileFailure.FAILED)
        } finally {
            transferMutex.unlock()
        }
    }

    suspend fun downloadBytes(
        channelId: Int,
        remotePath: String,
        maxBytes: Int = MAX_IMAGE_DOWNLOAD_BYTES,
        isCurrent: () -> Boolean,
    ): ChannelFileResult<ByteArray> {
        if (!isCurrent() || !isSessionCurrent()) return ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
        if (!transferMutex.tryLock()) return ChannelFileResult.Failed(ChannelFileFailure.BUSY)
        return try {
            withContext(Dispatchers.IO) {
                if (!isCurrent() || !isSessionCurrent()) {
                    return@withContext ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                }
                val ticket =
                    negotiateDownload(channelId, "", remotePath)
                        ?: return@withContext ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE)
                if (ticket.status != 0) {
                    return@withContext ChannelFileResult.Failed(mapStatusFailure(ticket.status))
                }
                if (ticket.size < 0L || ticket.size > maxBytes.toLong()) {
                    return@withContext ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE)
                }
                val target = ByteArray(ticket.size.toInt())
                var writeOffset = 0
                streamTcpTransfer(ticket) { input ->
                    copyExactBytes(input, ticket.size, isCurrent) { buffer, count ->
                        buffer.copyInto(target, destinationOffset = writeOffset, startIndex = 0, endIndex = count)
                        writeOffset += count
                    }
                }
                if (!isCurrent() || !isSessionCurrent()) {
                    ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED)
                } else {
                    ChannelFileResult.Success(target)
                }
            }
        } catch (abort: TransferAbortException) {
            ChannelFileResult.Failed(abort.reason)
        } catch (error: CommandException) {
            ChannelFileResult.Failed(mapCommandFailure(error.errorId))
        } catch (error: CommandProcessException) {
            ChannelFileResult.Failed(mapCommandFailure(error.serverErrorCode()))
        } catch (_: SocketTimeoutException) {
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: TimeoutException) {
            ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
        } catch (_: IOException) {
            ChannelFileResult.Failed(ChannelFileFailure.IO)
        } catch (_: Exception) {
            ChannelFileResult.Failed(ChannelFileFailure.FAILED)
        } finally {
            transferMutex.unlock()
        }
    }

    private fun negotiateDownload(
        channelId: Int,
        channelPassword: String,
        remotePath: String,
    ): DownloadTicket? {
        val clientFtId = nextClientFtId.getAndUpdate { if (it >= 60_000) 1 else it + 1 }
        val rows =
            socket.executeSingleCommand(
                name = "ftinitdownload",
                parameters =
                    listOf(
                        "clientftfid" to clientFtId.toString(),
                        "name" to remotePath,
                        "cid" to channelId.toString(),
                        "cpw" to channelPassword,
                        "seekpos" to "0",
                        "proto" to "0",
                    ),
                timeoutMs = COMMAND_TIMEOUT_MS,
            )
        val first = rows.firstOrNull() ?: return null
        val status = first["status"]?.toIntOrNull() ?: 0
        if (status != 0) {
            return DownloadTicket(host = sessionHost, port = 30033, ftKey = "", size = 0L, status = status)
        }
        val ftKey = first["ftkey"]?.takeIf { it.isNotEmpty() } ?: return null
        val port = first["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val size = first["size"]?.toLongOrNull() ?: return null
        val ipField = first["ip"]?.split(',')?.firstOrNull { it.isNotBlank() }?.trim()
        val resolvedHost = resolveTransferHost(ipField, sessionHost)
        return DownloadTicket(host = resolvedHost, port = port, ftKey = ftKey, size = size, status = 0)
    }

    private fun streamTcpTransfer(
        ticket: DownloadTicket,
        consume: (InputStream) -> Unit,
    ) {
        Socket().use { tcp ->
            tcp.soTimeout = TCP_SO_TIMEOUT_MS
            tcp.connect(InetSocketAddress(ticket.host, ticket.port), TCP_CONNECT_TIMEOUT_MS)
            val out = tcp.getOutputStream()
            out.write(ticket.ftKey.toByteArray(Charsets.UTF_8))
            out.flush()
            consume(tcp.getInputStream())
        }
    }

    private fun copyExactBytes(
        input: InputStream,
        expectedBytes: Long,
        isCurrent: () -> Boolean,
        sink: (ByteArray, Int) -> Unit,
    ) {
        val buffer = ByteArray(8_192)
        var remaining = expectedBytes
        while (remaining > 0L) {
            if (!isCurrent() || !isSessionCurrent()) {
                throw TransferAbortException(ChannelFileFailure.SESSION_CHANGED)
            }
            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read <= 0) {
                throw TransferAbortException(ChannelFileFailure.INVALID_RESPONSE)
            }
            sink(buffer, read)
            remaining -= read.toLong()
        }
    }

    internal fun resolveTransferHost(
        reportedIp: String?,
        fallbackHost: String,
    ): String {
        if (reportedIp.isNullOrBlank()) return fallbackHost
        if (reportedIp == "0.0.0.0" || reportedIp == "::" || reportedIp == "[::]") return fallbackHost
        return runCatching {
            val addr = InetAddress.getByName(reportedIp)
            if (addr.isAnyLocalAddress) fallbackHost else reportedIp
        }.getOrDefault(fallbackHost)
    }

    private fun mapCommandFailure(errorId: Int?): ChannelFileFailure =
        when (errorId) {
            2568, 2050, 2051, 2052, 781 -> ChannelFileFailure.REJECTED
            1797 -> ChannelFileFailure.RECONNECT_REQUIRED
            else -> ChannelFileFailure.FAILED
        }

    private fun mapStatusFailure(status: Int): ChannelFileFailure =
        when (status) {
            2568, 2050, 2051, 2052, 781 -> ChannelFileFailure.REJECTED
            else -> ChannelFileFailure.FAILED
        }

    private data class DownloadTicket(
        val host: String,
        val port: Int,
        val ftKey: String,
        val size: Long,
        val status: Int,
    )

    private class TransferAbortException(val reason: ChannelFileFailure) : IOException()

    private companion object {
        const val COMMAND_TIMEOUT_MS = 6_000L
        const val TCP_CONNECT_TIMEOUT_MS = 5_000
        const val TCP_SO_TIMEOUT_MS = 8_000
        const val MAX_FILE_DOWNLOAD_BYTES = 50L * 1024L * 1024L
        const val MAX_IMAGE_DOWNLOAD_BYTES = 2 * 1024 * 1024
        const val TS3_ERROR_DATABASE_EMPTY_RESULT = 1281
    }
}
