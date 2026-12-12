package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ChannelAttachmentFormatterTest {
    private val serverUid = requireNotNull(VirtualServerUid.parse("AQIDBAUGBwgJCgsMDQ4PEBESExQ="))

    @Test
    fun formatsStandardAttachmentAndRoundTrips() {
        val message =
            ChannelAttachmentFormatter.formatChannelMessage(
                host = "voice.example.com",
                port = 9987,
                serverUid = serverUid,
                channelId = 42,
                directory = "/",
                fileName = "chat_20261210_215500_a1b2.jpg",
            )
        assertNotNull(message)
        val body = checkNotNull(message)
        assertTrue(body.startsWith("[url=ts3file://voice.example.com?"))
        assertTrue(body.endsWith("]chat_20261210_215500_a1b2.jpg[/url]"))
        val url = body.substringAfter("[url=").substringBefore("]")
        val parsed = ChannelAttachment.parse(url)
        assertNotNull(parsed)
        assertEquals(serverUid, parsed?.serverUid)
        assertEquals(42, parsed?.channelId)
        assertEquals("/", parsed?.directory)
        assertEquals("chat_20261210_215500_a1b2.jpg", parsed?.fileName)
        assertEquals("/chat_20261210_215500_a1b2.jpg", parsed?.remotePath)
    }

    @Test
    fun formatsIpv6HostAndSubdirectoryWithSpacesAndUnicode() {
        val message =
            ChannelAttachmentFormatter.formatChannelMessage(
                host = "2001:db8::1",
                port = 9988,
                serverUid = serverUid,
                channelId = 7,
                directory = "/raid plans/",
                fileName = "地图 截图.png",
            )
        assertNotNull(message)
        val url = checkNotNull(message)
        assertTrue(url.startsWith("ts3file://[2001:db8::1]?"))
        val parsed = ChannelAttachment.parse(url)
        assertNotNull(parsed)
        assertEquals(7, parsed?.channelId)
        assertEquals("/raid plans", parsed?.directory)
        assertEquals("地图 截图.png", parsed?.fileName)
    }

    @Test
    fun rejectsInvalidHostPortBracketsOrOversizedMessage() {
        assertNull(ChannelAttachmentFormatter.formatChannelMessage("", 9987, serverUid, 1, "/", "a.jpg"))
        assertNull(ChannelAttachmentFormatter.formatChannelMessage("voice.example.com", 0, serverUid, 1, "/", "a.jpg"))
        assertNull(ChannelAttachmentFormatter.formatChannelMessage("voice.example.com", 9987, serverUid, 0, "/", "a.jpg"))
        assertNull(ChannelAttachmentFormatter.formatChannelMessage("voice.example.com", 9987, serverUid, 1, "/", "bad[1].jpg"))
        val longDir = "/" + "a".repeat(200) + "/" + "b".repeat(200) + "/" + "c".repeat(200) + "/" + "d".repeat(200)
        assertNull(
            ChannelAttachmentFormatter.formatChannelMessage(
                host = "voice.example.com",
                port = 9987,
                serverUid = serverUid,
                channelId = 1,
                directory = longDir,
                fileName = "x".repeat(240) + ".jpg",
            ),
        )
    }

    @Test
    fun validateSizeEnforcesCustomMaxBytesLimit() {
        val download = ChannelFileDownload(ChannelFiles.MAX_UPLOAD_BYTES)
        download.validateSize(1024L, limitBytes = 2048L)
        var failure: ChannelFileReadFailure? = null
        try {
            download.validateSize(4096L, limitBytes = 2048L)
        } catch (error: ChannelFileReadException) {
            failure = error.reason
        }
        assertEquals(ChannelFileReadFailure.TOO_LARGE, failure)
    }

    @Test
    fun stageRejectsOversizedOfferBeforeOpeningSocket() {
        val tcp = Ts3jChannelFileTcp(maximumBytes = ChannelFiles.MAX_UPLOAD_BYTES)
        val dir = Files.createTempDirectory("ts3-maxbytes-test")
        try {
            val offer = Ts3jDownloadOffer(address = "", port = 1, key = "k", size = 5L * 1024 * 1024)
            var failure: ChannelFileReadFailure? = null
            try {
                tcp.stage(
                    peer = java.net.InetAddress.getLoopbackAddress(),
                    offer = offer,
                    directory = dir,
                    current = { true },
                    maxBytes = ChannelFiles.MAX_CHAT_IMAGE_AUTO_PREVIEW_BYTES,
                )
            } catch (error: ChannelFileReadException) {
                failure = error.reason
            }
            assertEquals(ChannelFileReadFailure.TOO_LARGE, failure)
        } finally {
            Files.deleteIfExists(dir)
        }
    }
}
