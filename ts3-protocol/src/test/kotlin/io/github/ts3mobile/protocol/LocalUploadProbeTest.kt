package io.github.ts3mobile.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.Base64
import java.util.UUID

class LocalUploadProbeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun uploadsFilesAndPublishesAvatarOnAnExplicitLocalServer(): Unit =
        runBlocking {
            val configured = System.getProperty("ts3.fileProbePort")
            assumeTrue("An isolated server on IPv4 loopback is required", configured != null)
            val port = checkNotNull(configured?.toIntOrNull()).also { require(it in 1024..65_535) }
            val writer = Listener()
            val reader = Listener()
            Ts3jSessionClient().use { session ->
                Ts3jSessionClient().use { peer ->
                    connect(session, writer, port, "Upload Fixture")
                    connect(peer, reader, port, "Upload Observer")
                    val clientId = checkNotNull(writer.snapshot.ownClientId)
                    val files = checkNotNull(session.channelFiles(checkNotNull(writer.snapshot.currentChannelId)))
                    val source = temporary.newFile().toPath()
                    val directory = temporary.newFolder().toPath()
                    val filename = "upload fixture ${UUID.randomUUID()}.txt"
                    Files.write(source, byteArrayOf(1, 2, 3))
                    success(files.upload("/$filename", source))
                    assertTrue(success(files.list("/")).any { it.name == filename && it.size == 3L })
                    assertEquals(ChannelFileResult.Failed(ChannelFileFailure.ALREADY_EXISTS), files.upload("/$filename", source))
                    Files.write(source, ByteArray(4 * 1024 * 1024))
                    coroutineScope {
                        val uploading =
                            launch {
                                val operation = currentCoroutineContext().job
                                files.upload("/$filename", source, overwrite = true) { sent, _ ->
                                    if (sent >= 128 * 1024) operation.cancel()
                                }
                            }
                        uploading.join()
                        assertTrue(uploading.isCancelled)
                    }
                    assertArrayEquals(byteArrayOf(1, 2, 3), Files.readAllBytes(success(files.stageDownload("/$filename", directory))))
                    val replacement = byteArrayOf(4, 5, 6, 7)
                    Files.write(source, replacement)
                    success(files.upload("/$filename", source, overwrite = true))
                    assertArrayEquals(replacement, Files.readAllBytes(success(files.stageDownload("/$filename", directory))))

                    val control = checkNotNull(session.ownAvatarControl())
                    val image = Base64.getDecoder().decode(serverImageFixture().getProperty("png"))
                    val avatar = success(control.uploadAvatar(image))
                    withTimeout(5_000) { while (reader.snapshot.participants.none { it.id == clientId && it.avatar == avatar }) delay(25) }
                    assertArrayEquals(image, success(checkNotNull(peer.serverImages()).download(avatar)))
                    success(control.clearAvatar())
                    withTimeout(5_000) { while (reader.snapshot.participants.any { it.id == clientId && it.avatar != null }) delay(25) }
                    assertEquals(null, writer.snapshot.participants.single { it.id == clientId }.avatar)

                    val password = System.getenv("TS3_LOCAL_UPLOAD_PASSWORD")
                    if (password != null) {
                        val locked = writer.snapshot.channels.single { it.name == "Upload Locked Fixture" }
                        join(session, writer, locked.id, password)
                        assertEquals(ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED), files.upload("/$filename", source))
                        val withoutPassword = checkNotNull(session.channelFiles(locked.id))
                        assertEquals(
                            ChannelFileResult.Failed(ChannelFileFailure.INVALID_CHANNEL_PASSWORD),
                            withoutPassword.upload("/$filename", source),
                        )
                        val protectedFiles = checkNotNull(session.channelFiles(locked.id, password))
                        success(protectedFiles.upload("/$filename", source))
                        assertTrue(success(protectedFiles.list("/")).any { it.name == filename })
                        assertArrayEquals(replacement, Files.readAllBytes(success(protectedFiles.stageDownload("/$filename", directory))))
                        Files.write(source, byteArrayOf(9))
                        success(protectedFiles.upload("/$filename", source, overwrite = true))
                        assertArrayEquals(
                            byteArrayOf(9),
                            Files.readAllBytes(success(protectedFiles.stageDownload("/$filename", directory))),
                        )
                        val denied = writer.snapshot.channels.single { it.name == "Upload Denied Fixture" }
                        join(session, writer, denied.id, "")
                        assertEquals(
                            ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED),
                            protectedFiles.upload("/$filename", source),
                        )
                        assertEquals(
                            ChannelFileResult.Failed(ChannelFileFailure.PERMISSION_DENIED),
                            checkNotNull(session.channelFiles(denied.id)).upload("/$filename", source),
                        )
                    }
                    writer.snapshot.channels.singleOrNull { it.name == "Upload Rename Denied Fixture" }?.let { denied ->
                        join(session, writer, denied.id, "")
                        val target = checkNotNull(session.channelFiles(denied.id))
                        val previous = byteArrayOf(11, 22)
                        Files.write(source, previous)
                        success(target.upload("/$filename", source))
                        Files.write(source, byteArrayOf(33))
                        assertEquals(
                            ChannelFileResult.Failed(ChannelFileFailure.PERMISSION_DENIED),
                            target.upload("/$filename", source, overwrite = true),
                        )
                        assertArrayEquals(previous, Files.readAllBytes(success(target.stageDownload("/$filename", directory))))
                        assertEquals(
                            listOf(filename),
                            success(target.list("/")).map { it.name }.filter { it == filename || it.startsWith(".ts3m-") },
                        )
                    }
                }
            }
        }

    @Test fun protectedChannelAttachmentsUseTheKnownChannelPassword(): Unit =
        runBlocking {
            val port = System.getProperty("ts3.fileProbePort")?.toIntOrNull()
            val password = System.getenv("TS3_LOCAL_UPLOAD_PASSWORD")
            assumeTrue("An isolated loopback server with a protected channel is required", port != null && password != null)
            val fixturePort = checkNotNull(port).also { require(it in 1024..65_535) }
            val fixturePassword = checkNotNull(password)
            val writer = Listener()
            val factory = Ts3jClientSocketFactory { LocalTeamspeakClientSocketAdapter(verifyAttachmentIdentity = true) }
            Ts3jSessionClient(factory).use { session ->
                connect(session, writer, fixturePort, "Protected Attachment Fixture")
                val locked = writer.snapshot.channels.single { it.name == "Upload Locked Fixture" }
                join(session, writer, locked.id, fixturePassword)
                val files = checkNotNull(session.channelFiles(locked.id, fixturePassword))
                val fileName = "attachment-${UUID.randomUUID()}.txt"
                val bytes = byteArrayOf(1, 2, 3, 4)
                val source = Files.write(temporary.newFile().toPath(), bytes)
                success(files.upload("/$fileName", source))
                val link =
                    checkNotNull(
                        ChannelAttachmentFormatter.formatChannelMessage(
                            fixtureIpv4Loopback.hostAddress,
                            fixturePort,
                            checkNotNull(writer.snapshot.serverUid),
                            locked.id,
                            "/",
                            fileName,
                        ),
                    )
                val attachment = checkNotNull(ChannelAttachment.parse(link.substringAfter("[url=").substringBefore(']')))
                val destination = temporary.newFolder().toPath()
                val noPassword = checkNotNull(session.attachmentDownload(attachment))
                assertTrue(noPassword.stage(destination) is ChannelFileResult.Failed)
                val protected = checkNotNull(session.attachmentDownload(attachment, fixturePassword) { true })
                assertArrayEquals(bytes, Files.readAllBytes(success(protected.stage(destination))))
            }
        }

    private suspend fun connect(
        session: Ts3SessionClient,
        listener: Listener,
        port: Int,
        name: String,
    ) {
        withTimeout(20_000) {
            runInterruptible(Dispatchers.IO) {
                session.connect(ServerConfig(fixtureIpv4Loopback.hostAddress, port, name), Ts3IdentityCodec.generate(), listener)
            }
        }
        withTimeout(5_000) { while (listener.snapshot.currentChannelId == null) delay(25) }
    }

    private suspend fun join(
        session: Ts3SessionClient,
        listener: Listener,
        id: Int,
        password: String,
    ) {
        withTimeout(6_000) { runInterruptible(Dispatchers.IO) { session.joinChannel(id, password) } }
        withTimeout(5_000) { while (listener.snapshot.currentChannelId != id) delay(25) }
    }

    private fun <Value> success(result: ChannelFileResult<Value>): Value =
        (result as? ChannelFileResult.Success)?.value ?: error("Upload probe failed: $result")

    private class Listener : Ts3SessionListener {
        @Volatile var snapshot = SessionSnapshot.Empty

        override fun onSnapshotChanged(snapshot: SessionSnapshot) {
            this.snapshot = snapshot
        }

        override fun onStatusChanged(status: ConnectionStatus) = Unit

        override fun onVoiceFrame(frame: VoiceFrame) = Unit
    }
}
