package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.SingleCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

class Ts3jChannelFileUploadTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun streamsExactBytesAndIgnoresUnrelatedStatus() =
        runBlocking {
            val payload = ByteArray(65_537) { it.toByte() }
            val replies = Ts3jChannelFileReplies()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val worker =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            val bytes = socket.getInputStream().readBytes()
                            replies.accept("notifystatusfiletransfer", mapOf("serverftfid" to "99", "status" to "2050"))
                            replies.accept("notifystatusfiletransfer", mapOf("serverftfid" to "81", "status" to "0"))
                            bytes
                        }
                    }
                val transport =
                    transport(replies) { command ->
                        assertEquals("ftinitupload", command.name)
                        assertEquals("/folder/file name", command.get("name").value)
                        assertTrue(command.build().contains("name=\\/folder\\/file\\sname"))
                        assertEquals("7", command.get("cid").value)
                        assertEquals("", command.get("cpw").value)
                        assertEquals("0", command.get("overwrite").value)
                        assertEquals("0", command.get("resume").value)
                        assertEquals(payload.size.toString(), command.get("size").value)
                        val fields = offer(command, server.localPort)
                        replies.accept("notifystartupload", fields + ("clientftfid" to "65535"))
                        replies.accept("notifystartupload", fields)
                        TextSendOutcome.Accepted
                    }
                val progress = mutableListOf<Long>()
                val result =
                    BoundChannelFiles(transport, 7, supportsUpload = true) { true }
                        .upload("/folder/file name", staged(payload)) { sent, total ->
                            assertEquals(payload.size.toLong(), total)
                            progress += sent
                        }
                assertEquals(ChannelFileResult.Success(Unit), result)
                assertArrayEquals(KEY.toByteArray(Charsets.US_ASCII) + payload, worker.await())
                assertEquals(listOf(0L, 16_384L, 32_768L, 49_152L, 65_536L, 65_537L), progress)
            }
        }

    @Test fun mapsNegotiationErrorsAndRejectsUnusableOffers() {
        val staged = staged(byteArrayOf(42))
        val errors =
            mapOf(
                2_050 to ChannelFileFailure.ALREADY_EXISTS,
                2_568 to ChannelFileFailure.PERMISSION_DENIED,
                2_068 to ChannelFileFailure.QUOTA_EXCEEDED,
                2_069 to ChannelFileFailure.QUOTA_EXCEEDED,
                2_062 to ChannelFileFailure.TIMED_OUT,
                2_061 to ChannelFileFailure.TOO_LARGE,
                2_073 to ChannelFileFailure.TOO_LARGE,
                781 to ChannelFileFailure.INVALID_CHANNEL_PASSWORD,
                519 to ChannelFileFailure.REJECTED,
            )
        for ((code, reason) in errors) {
            val transport = transport(Ts3jChannelFileReplies()) { TextSendOutcome.Rejected(TextRejection.SERVER, code) }
            assertEquals(ChannelFileResult.Failed(reason), upload(transport, staged))
        }
        val invalidOffers =
            listOf("ip" to "localhost", "ip" to fixtureAlternateIpv4Loopback.hostAddress, "seekpos" to "1", "serverftfid" to "0")
        for (invalid in invalidOffers) {
            val replies = Ts3jChannelFileReplies()
            val transport =
                transport(replies) { command ->
                    replies.accept("notifystartupload", offer(command, 1) + invalid)
                    TextSendOutcome.Accepted
                }
            assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE), upload(transport, staged))
        }
        val replies = Ts3jChannelFileReplies()
        val transport =
            transport(replies) { command ->
                replies.accept("notifystatusfiletransfer", mapOf("clientftfid" to command.get("clientftfid").value, "status" to "2050"))
                TextSendOutcome.Accepted
            }
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.ALREADY_EXISTS), upload(transport, staged))
        val noCommands = transport(replies) { error("Invalid upload reached the server") }
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.INVALID_PATH), upload(noCommands, staged, "/../file"))
        RandomAccessFile(staged.toFile(), "rw").use { it.setLength(ChannelFiles.MAX_UPLOAD_BYTES + 1) }
        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE), upload(noCommands, staged))
    }

    @Test fun rejectsMatchingTransferFailureAndUncleanPeerResponse() =
        runBlocking {
            val failures: List<Pair<String?, ChannelFileFailure>> =
                listOf(
                    "2069" to ChannelFileFailure.QUOTA_EXCEEDED,
                    "2568" to ChannelFileFailure.PERMISSION_DENIED,
                    null to ChannelFileFailure.INVALID_RESPONSE,
                )
            for ((status, reason) in failures) {
                val replies = Ts3jChannelFileReplies()
                ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                    val worker =
                        async(Dispatchers.IO) {
                            server.soTimeout = 3_000
                            server.accept().use { socket ->
                                socket.soTimeout = 3_000
                                socket.getInputStream().readBytes()
                                if (status == null) {
                                    socket.getOutputStream().write(1)
                                } else {
                                    replies.accept("notifystatusfiletransfer", mapOf("serverftfid" to "81", "status" to status))
                                }
                            }
                        }
                    val deleted = mutableListOf<String>()
                    val transport =
                        transport(replies) { command ->
                            if (command.name == "ftdeletefile") {
                                deleted += command.get("name").value
                                TextSendOutcome.Accepted
                            } else {
                                replies.accept("notifystartupload", offer(command, server.localPort))
                                TextSendOutcome.Accepted
                            }
                        }
                    assertEquals(
                        ChannelFileResult.Failed(reason),
                        runInterruptible(Dispatchers.IO) { upload(transport, staged(byteArrayOf(1))) },
                    )
                    assertEquals(if (status == null) listOf("/file") else emptyList(), deleted)
                    worker.await()
                }
            }
        }

    @Test fun delayedRejectionAfterTcpFinIsReportedAsFailure() =
        runBlocking {
            val replies = Ts3jChannelFileReplies()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val worker =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            socket.getInputStream().readBytes()
                        }
                        delay(15)
                        replies.accept("notifystatusfiletransfer", mapOf("serverftfid" to "81", "status" to "2068"))
                    }
                val transport =
                    transport(replies) { command ->
                        replies.accept("notifystartupload", offer(command, server.localPort))
                        TextSendOutcome.Accepted
                    }
                val result = runInterruptible(Dispatchers.IO) { upload(transport, staged(byteArrayOf(1, 2, 3))) }
                worker.await()
                assertEquals(ChannelFileResult.Failed(ChannelFileFailure.QUOTA_EXCEEDED), result)
            }
        }

    @Test fun connectFailureBeforeAnyPayloadWriteDoesNotDeleteTheTarget() =
        runBlocking {
            val port = ServerSocket(0, 1, fixtureIpv4Loopback).use { it.localPort }
            val replies = Ts3jChannelFileReplies()
            val deleted = mutableListOf<String>()
            val transport =
                transport(replies) { command ->
                    if (command.name == "ftdeletefile") {
                        deleted += command.get("name").value
                        TextSendOutcome.Accepted
                    } else {
                        replies.accept("notifystartupload", offer(command, port))
                        TextSendOutcome.Accepted
                    }
                }
            assertEquals(
                ChannelFileResult.Failed(ChannelFileFailure.IO),
                upload(transport, staged(byteArrayOf(1, 2, 3))),
            )
            assertTrue(deleted.isEmpty())
        }

    @Test fun cancellationBeforePayloadWriteDoesNotDeleteTheTarget() =
        runBlocking {
            val replies = Ts3jChannelFileReplies()
            val deleted = mutableListOf<String>()
            val gate = CompletableDeferred<Unit>()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val worker =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            assertEquals(KEY, String(socket.getInputStream().readNBytes(KEY.length), Charsets.US_ASCII))
                            gate.await()
                        }
                    }
                val active = AtomicBoolean(true)
                val files =
                    Ts3jChannelFiles(
                        replies,
                        { fixtureIpv4Loopback },
                        { command, _, _ ->
                            if (command.name == "ftdeletefile") {
                                deleted += command.get("name").value
                                TextSendOutcome.Accepted
                            } else {
                                replies.accept("notifystartupload", offer(command, server.localPort))
                                TextSendOutcome.Accepted
                            }
                        },
                        commandTimeoutMs = 700,
                    )
                try {
                    val result =
                        runInterruptible(Dispatchers.IO) {
                            files.upload(
                                7,
                                "/file",
                                staged(byteArrayOf(1, 2)),
                                overwrite = false,
                                current = active::get,
                            ) { sent, _ ->
                                if (sent == 0L) active.set(false)
                            }
                        }
                    assertEquals(ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED), result)
                    assertTrue(deleted.isEmpty())
                } finally {
                    gate.complete(Unit)
                }
                worker.await()
            }
        }

    @Test fun partialPayloadWriteThenIoFailureDeletesTheIncompleteTarget() =
        runBlocking {
            val payload = ByteArray(4 * 1024 * 1024) { it.toByte() }
            val replies = Ts3jChannelFileReplies()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val worker =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            socket.setSoLinger(true, 0)
                            val input = socket.getInputStream()
                            assertEquals(KEY, String(input.readNBytes(KEY.length), Charsets.US_ASCII))
                            assertEquals(1_024, input.readNBytes(1_024).size)
                        }
                    }
                val deleted = mutableListOf<String>()
                val files =
                    Ts3jChannelFiles(
                        replies,
                        { fixtureIpv4Loopback },
                        { command, _, _ ->
                            if (command.name == "ftdeletefile") {
                                deleted += command.get("name").value
                                TextSendOutcome.Accepted
                            } else {
                                replies.accept("notifystartupload", offer(command, server.localPort))
                                TextSendOutcome.Accepted
                            }
                        },
                        commandTimeoutMs = 700,
                    )
                assertEquals(
                    ChannelFileResult.Failed(ChannelFileFailure.IO),
                    runInterruptible(Dispatchers.IO) { upload(files, staged(payload)) },
                )
                assertEquals(listOf("/file"), deleted)
                worker.await()
            }
        }

    @Test fun channelChangeOrCancellationClosesAStalledWriter() =
        runBlocking {
            for (cancel in listOf(false, true)) {
                val current = AtomicBoolean(true)
                val started = CompletableDeferred<Unit>()
                val drain = CompletableDeferred<Unit>()
                val replies = Ts3jChannelFileReplies()
                val staged = staged(byteArrayOf())
                RandomAccessFile(staged.toFile(), "rw").use { it.setLength(ChannelFiles.MAX_UPLOAD_BYTES) }
                ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                    server.receiveBufferSize = 4_096
                    server.soTimeout = 3_000
                    val worker =
                        async(Dispatchers.IO) {
                            server.accept().use { socket ->
                                socket.soTimeout = 3_000
                                val source = socket.getInputStream()
                                assertEquals(KEY, String(source.readNBytes(KEY.length), Charsets.US_ASCII))
                                assertTrue(source.read() >= 0)
                                started.complete(Unit)
                                drain.await()
                                val buffer = ByteArray(16_384)
                                var received = 0L
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count == -1) break
                                    received += count
                                }
                                assertTrue(received < ChannelFiles.MAX_UPLOAD_BYTES)
                            }
                        }
                    val deleted = mutableListOf<String>()
                    val transport =
                        transport(replies) { command ->
                            if (command.name == "ftdeletefile") {
                                deleted += command.get("name").value
                                TextSendOutcome.Accepted
                            } else {
                                replies.accept("notifystartupload", offer(command, server.localPort))
                                TextSendOutcome.Accepted
                            }
                        }
                    val handle = BoundChannelFiles(transport, 7, supportsUpload = true, current = current::get)
                    val sending = async { handle.upload("/file", staged) }
                    try {
                        withTimeout(3_000) {
                            started.await()
                            assertFalse(sending.isCompleted)
                            if (cancel) {
                                sending.cancelAndJoin()
                                assertEquals(listOf("/file"), deleted)
                            } else {
                                current.set(false)
                                assertEquals(ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED), sending.await())
                                assertTrue(deleted.isEmpty())
                            }
                        }
                    } finally {
                        drain.complete(Unit)
                    }
                    withTimeout(3_000) { worker.await() }
                }
            }
        }

    @Test fun waitsForPeerCompletionWithinTheTransferBudget() =
        runBlocking {
            for (acknowledged in listOf(false, true)) {
                val replies = Ts3jChannelFileReplies()
                val release = CompletableDeferred<Unit>()
                val staged = staged(byteArrayOf(1, 2))
                ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                    val worker =
                        async(Dispatchers.IO) {
                            server.soTimeout = 3_000
                            server.accept().use { socket ->
                                socket.soTimeout = 3_000
                                socket.getInputStream().readBytes()
                                if (acknowledged) {
                                    replies.accept("notifystatusfiletransfer", mapOf("serverftfid" to "81", "status" to "2065"))
                                }
                                release.await()
                            }
                        }
                    val deleted = mutableListOf<String>()
                    val files =
                        Ts3jChannelFiles(replies, { fixtureIpv4Loopback }, { command, _, _ ->
                            if (command.name == "ftdeletefile") {
                                deleted += command.get("name").value
                                TextSendOutcome.Accepted
                            } else {
                                replies.accept("notifystartupload", offer(command, server.localPort))
                                TextSendOutcome.Accepted
                            }
                        }, transfer = Ts3jChannelFileTcp(uploadTimeouts = UploadTimeouts(confirmationMs = 700)))
                    try {
                        val expected =
                            if (acknowledged) {
                                ChannelFileResult.Success(
                                    Unit,
                                )
                            } else {
                                ChannelFileResult.Failed(ChannelFileFailure.TIMED_OUT)
                            }
                        assertEquals(expected, runInterruptible(Dispatchers.IO) { upload(files, staged) })
                        assertEquals(if (acknowledged) emptyList() else listOf("/file"), deleted)
                    } finally {
                        release.complete(Unit)
                    }
                    worker.await()
                }
            }
        }

    @Test fun slowButAdvancingWritesOutliveTheIdleBudget() =
        runBlocking {
            val bytes = ByteArray(16_384 * 8) { it.toByte() }
            val staged = staged(bytes)
            val replies = Ts3jChannelFileReplies()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val receiver =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            socket.getInputStream().readBytes()
                        }
                    }
                val tcp = Ts3jChannelFileTcp(timeoutMs = 400, uploadTimeouts = UploadTimeouts(idleWriteMs = 400, totalMs = 3_000))
                val files =
                    Ts3jChannelFiles(replies, { fixtureIpv4Loopback }, { command, _, _ ->
                        replies.accept("notifystartupload", offer(command, server.localPort))
                        TextSendOutcome.Accepted
                    }, transfer = tcp)
                val result =
                    runInterruptible(Dispatchers.IO) {
                        files.upload(7, "/file", staged, overwrite = false, current = { true }) { sent, total ->
                            if (sent in 1 until total) Thread.sleep(75)
                        }
                    }
                assertEquals(ChannelFileResult.Success(Unit), result)
                assertArrayEquals(KEY.toByteArray(Charsets.US_ASCII) + bytes, receiver.await())
            }
        }

    private fun upload(
        files: Ts3jChannelFiles,
        path: Path,
        remote: String = "/file",
    ) = files.upload(7, remote, path, overwrite = false, current = { true }) { _, _ -> }

    private fun staged(bytes: ByteArray): Path = Files.write(temporary.newFile().toPath(), bytes)

    private fun transport(
        replies: Ts3jChannelFileReplies,
        execute: (SingleCommand) -> TextSendOutcome,
    ) = Ts3jChannelFiles(replies, { fixtureIpv4Loopback }, { command, _, _ -> execute(command) }, commandTimeoutMs = 700)

    private fun offer(
        command: SingleCommand,
        port: Int,
    ) = mapOf(
        "clientftfid" to command.get("clientftfid").value,
        "serverftfid" to "81",
        "port" to port.toString(),
        "ftkey" to KEY,
        "seekpos" to "0",
    )

    private companion object {
        const val KEY = "test-key"
    }
}
