package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.protocol.client.ClientConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class Ts3ProtocolTest {
    @Test
    fun identityRoundTripsThroughGenerateInspectAndDesktopIniNormalization() {
        val generated = Ts3IdentityCodec.generate(targetSecurityLevel = 0)
        val summary = Ts3IdentityCodec.inspect(generated)
        assertTrue(summary.uid.isNotBlank())
        assertTrue(summary.keyOffset >= 0L)

        val bomPrefixed = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + generated.toByteArray(Charsets.UTF_8)
        val normalized = Ts3IdentityCodec.normalizeDesktopIni(bomPrefixed)
        assertEquals(summary.uid, Ts3IdentityCodec.inspect(normalized).uid)
        assertThrows(InvalidIdentityMaterial::class.java) {
            Ts3IdentityCodec.inspect("not-an-identity")
        }
    }

    @Test
    fun boundedTextPreservesMultiByteCodePointsWithinUtf8Budget() {
        val sample = "A中🙂B"
        assertEquals("A", sample.boundedText(2))
        assertEquals("A中", sample.boundedText(4))
        assertEquals("A中", sample.boundedText(7))
        assertEquals("A中🙂", sample.boundedText(8))
        assertEquals(sample, sample.boundedText(16))
    }

    @Test
    fun channelAttachmentRequiresCanonicalServerUidAndSafeSingleFileName() {
        val uid = "AAECAwQFBgcICQoLDA0ODxAREhM="
        val valid =
            ChannelAttachment.parse(
                "ts3file://example.invalid?port=9987&serverUID=$uid&channel=7" +
                    "&path=%2Ffixtures&filename=QA%20%E4%B8%AD%20A%2B100%25.txt&isDir=0",
            )
        assertNotNull(valid)
        assertEquals(VirtualServerUid.parse(uid), valid?.serverUid)
        assertEquals(7, valid?.channelId)
        assertEquals("/fixtures", valid?.directory)
        assertEquals("QA 中 A+100%.txt", valid?.fileName)
        assertEquals("/fixtures/QA 中 A+100%.txt", valid?.remotePath)

        assertNull(ChannelAttachment.parse("ts3file://example.invalid?port=9987&channel=7&path=%2F&filename=a.txt&isDir=0"))
        assertNull(ChannelAttachment.parse("ts3file://example.invalid?serverUID=$uid&channel=7&path=%2F..&filename=a.txt&isDir=0"))
        assertNull(ChannelAttachment.parse("ts3file://example.invalid?serverUID=$uid&channel=7&path=%2F&filename=a%2Fb.txt&isDir=0"))
        assertNull(ChannelAttachment.parse("ts3file://example.invalid?serverUID=$uid&channel=7&path=%2F&filename=a.txt&isDir=1"))
    }

    @Test
    fun channelTreeFlattensPredecessorOrderAndNestedChildren() {
        val channels =
            listOf(
                Ts3Channel(id = 2, parentId = 0, order = 1, name = "Second"),
                Ts3Channel(id = 1, parentId = 0, order = 0, name = "First"),
                Ts3Channel(id = 3, parentId = 1, order = 0, name = "Child"),
            )
        val flattened = ChannelTree.flatten(channels)
        assertEquals(listOf(1 to 0, 3 to 1, 2 to 0), flattened.map { it.channel.id to it.depth })
    }

    @Test
    fun voiceTimingWindowComputesPercentilesAndDrainsCounters() {
        val collector = VoiceTimingCollector()
        collector.recordUdpReadToCallback(1_500_000L)
        collector.recordEncodedToUdpSent(800_000L, sentAtNanos = 10_000_000L)
        collector.recordEncodedToUdpSent(1_800_000L, sentAtNanos = 15_000_000L)
        collector.recordEmptyUplinkRead()

        val window = collector.takeWindow(captureOverflowFrames = 2L)
        assertTrue(window.udpTimestampsAvailable)
        assertEquals(2_000L, window.udpReadToCallback.p95UpperUs)
        assertEquals(1_000L, window.encodedToUdpSent.p50UpperUs)
        assertEquals(2_000L, window.encodedToUdpSent.p95UpperUs)
        assertEquals(1L, window.emptyUplinkReads)
        assertEquals(2L, window.captureOverflowFrames)
        assertEquals(1L, window.sendGapsBelow10Ms)
    }

    @Test
    fun connectionFailureClassifiesClonesAuthNetworkAndRetryability() {
        val clones3329 = CommandException("too many clones already connected", 3329)
        assertEquals(ConnectionFailureCategory.CLONES_LIMIT, clones3329.connectionFailureCategory())
        assertTrue(clones3329.isRetryableConnectionFailure())

        val clones521 = CommandException("client is online", 521)
        assertEquals(ConnectionFailureCategory.CLONES_LIMIT, clones521.connectionFailureCategory())
        assertTrue(clones521.isRetryableConnectionFailure())

        val invalidPassword = CommandException("invalid server password", 783)
        assertEquals(ConnectionFailureCategory.AUTHENTICATION, invalidPassword.connectionFailureCategory())
        assertFalse(invalidPassword.isRetryableConnectionFailure())

        val timeout = SocketTimeoutException("read timed out")
        assertEquals(ConnectionFailureCategory.NETWORK, timeout.connectionFailureCategory())
        assertTrue(timeout.isRetryableConnectionFailure())

        val interrupted = InterruptedException("interrupted")
        assertTrue(interrupted.isRetryableConnectionFailure())
    }

    @Test
    fun nonTrimmingCommandParameterAndStateSocketPreserveProtocolContracts() {
        val param = NonTrimmingCommandParameter("msg", " hello world ")
        assertEquals("msg=\\shello\\sworld\\s", param.toString())

        StateAwareTeamspeakClientSocket().use { socket ->
            assertEquals(
                Ts3jHandshakeReplyHandler::class.java,
                socket.getHandlerClass(ClientConnectionState.RETRIEVING_DATA),
            )
            val ctor = Ts3jHandshakeReplyHandler::class.java.getConstructor(StateAwareTeamspeakClientSocket::class.java)
            assertNotNull(ctor.newInstance(socket))
        }
    }
}
