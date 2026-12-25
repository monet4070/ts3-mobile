package io.github.ts3mobile.app.chat

import io.github.ts3mobile.app.settings.ChatImagePreviewMode
import io.github.ts3mobile.app.ui.chatImageSampleSize
import io.github.ts3mobile.app.ui.generateChatImageFileName
import io.github.ts3mobile.protocol.MAX_TEXT_INPUT_BYTES
import io.github.ts3mobile.protocol.TextTarget
import io.github.ts3mobile.protocol.isChannelFileName
import io.github.ts3mobile.protocol.isPreviewableImageName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatImageFeatureTest {
    @Test
    fun claimChannelMessagePreservesDraftAndTargetsCurrentChannel() {
        val store = ChatStore()
        store.begin(1L)
        val binding = ChatBinding(scope = 1L, attempt = 1L, ownClientId = 5, channelId = 12)
        store.bind(1L, 1L, binding, switching = false)
        store.updateDraft("unsent text draft")

        val body =
            "[url=ts3file://voice.example.com?port=9987&serverUID=AQIDBAUGBwgJCgsMDQ4PEBESExQ%3D" +
                "&path=%2F&filename=chat.jpg&isDir=0&channel=12]chat.jpg[/url]"
        val submission = store.claimChannelMessage(binding, body)

        assertNotNull(submission)
        assertEquals(ChatConversationKey.Channel, submission?.conversation)
        assertEquals(TextTarget.Channel(12), submission?.target)
        assertEquals(body, submission?.message?.body)
        // User's typed draft must remain intact
        assertEquals("unsent text draft", store.state.value.draft)
    }

    @Test
    fun claimChannelMessageRejectsSwitchingBlankAndOversized() {
        val store = ChatStore()
        store.begin(1L)
        val binding = ChatBinding(scope = 1L, attempt = 1L, ownClientId = 5, channelId = 12)
        store.bind(1L, 1L, binding, switching = true)

        assertNull(store.claimChannelMessage(binding, "hello"))

        store.bind(1L, 1L, binding, switching = false)
        assertNull(store.claimChannelMessage(binding, "   "))
        assertNull(store.claimChannelMessage(binding, "a".repeat(MAX_TEXT_INPUT_BYTES + 1)))
    }

    @Test
    fun generatedChatImageFileNameIsValidAndPreviewable() {
        val name = generateChatImageFileName(nowMs = 1_765_400_000_000L, suffix = "ab12")
        assertTrue(name.startsWith("chat_"))
        assertTrue(name.endsWith("_ab12.jpg"))
        assertTrue(name.isChannelFileName())
        assertTrue(name.isPreviewableImageName())
    }

    @Test
    fun largeImagesAreSampledDownToTheOutputEdgeTarget() {
        assertEquals(2, chatImageSampleSize(4_096, 4_096))
        assertEquals(4, chatImageSampleSize(8_192, 4_096))
        assertEquals(1, chatImageSampleSize(2_048, 2_048))
        assertEquals(1, chatImageSampleSize(0, 100))
    }

    @Test
    fun chatImagePreviewModeParsesKnownAndFallsBackToWifiOnly() {
        assertEquals(ChatImagePreviewMode.ALWAYS, ChatImagePreviewMode.fromStorageKey("always"))
        assertEquals(ChatImagePreviewMode.WIFI_ONLY, ChatImagePreviewMode.fromStorageKey("wifi_only"))
        assertEquals(ChatImagePreviewMode.MANUAL, ChatImagePreviewMode.fromStorageKey("manual"))
        assertEquals(ChatImagePreviewMode.WIFI_ONLY, ChatImagePreviewMode.fromStorageKey(null))
        assertEquals(ChatImagePreviewMode.WIFI_ONLY, ChatImagePreviewMode.fromStorageKey("unknown"))
    }
}
