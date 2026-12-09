package io.github.ts3mobile.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.Base64

class OwnAvatarUploadTest {
    @Test fun reportsRejectedFlagWithoutPublishingAndClearsWithEmptyFlag() =
        runBlocking {
            val replies = Ts3jChannelFileReplies()
            val uid = Base64.getEncoder().encodeToString(ByteArray(20))
            val payload = byteArrayOf(4, 2, 7)
            val expected = checkNotNull(ServerImage.avatar(uid, payload))
            val attemptedFlags = mutableListOf<String>()
            val published = mutableListOf<ServerImage.Avatar?>()
            ServerSocket(0, 1, fixtureIpv4Loopback).use { server ->
                val receiver =
                    async(Dispatchers.IO) {
                        server.soTimeout = 3_000
                        server.accept().use { socket ->
                            socket.soTimeout = 3_000
                            socket.getInputStream().readBytes()
                        }
                    }
                val files =
                    Ts3jChannelFiles(replies, { fixtureIpv4Loopback }, { command, _, _ ->
                        assertEquals("0", command.get("cid").value)
                        assertEquals(expected.path, command.get("name").value)
                        assertEquals("1", command.get("overwrite").value)
                        replies.accept(
                            "notifystartupload",
                            mapOf(
                                "clientftfid" to command.get("clientftfid").value,
                                "serverftfid" to "3",
                                "port" to server.localPort.toString(),
                                "ftkey" to "key",
                                "seekpos" to "0",
                            ),
                        )
                        TextSendOutcome.Accepted
                    })
                var current = true
                val control =
                    BoundOwnAvatar(files, uid, { current }, { flag, _ ->
                        attemptedFlags += flag
                        if (flag.isEmpty()) TextSendOutcome.Accepted else TextSendOutcome.Rejected(TextRejection.SERVER, 1536)
                    }, published::add)

                assertEquals(
                    ChannelFileResult.Failed(ChannelFileFailure.TOO_LARGE),
                    control.uploadAvatar(ByteArray(OwnAvatarControl.MAX_UPLOAD_BYTES + 1)),
                )
                assertEquals(ChannelFileResult.Failed(ChannelFileFailure.AVATAR_UPDATE_FAILED), control.uploadAvatar(payload))
                assertTrue(published.isEmpty())
                assertArrayEquals("key".toByteArray() + payload, receiver.await())
                assertEquals(ChannelFileResult.Success(Unit), control.clearAvatar())
                current = false
                assertEquals(ChannelFileResult.Failed(ChannelFileFailure.SESSION_CHANGED), control.clearAvatar())
                assertEquals(listOf(expected.version, ""), attemptedFlags)
                assertEquals(listOf<ServerImage.Avatar?>(null), published)
            }
        }
}
