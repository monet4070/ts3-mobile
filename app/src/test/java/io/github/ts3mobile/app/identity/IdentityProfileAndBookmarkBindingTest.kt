package io.github.ts3mobile.app.identity

import io.github.ts3mobile.app.bookmarks.BookmarkCodec
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream

class IdentityProfileAndBookmarkBindingTest {
    @Test
    fun profileCodecRoundTripsAndRedactsMaterial() {
        val material = Ts3IdentityCodec.generate()
        val entry = StoredIdentityProfile(id = "alt-1", name = "Public Alt", material = material)
        assertFalse(entry.toString().contains("identity="))

        val encoded = IdentityProfileStore.encodeProfiles(listOf(entry))
        val decoded = IdentityProfileStore.decodeProfiles(encoded)

        assertEquals(listOf(entry), decoded)
        val summary = decoded.single().toSummary()
        assertEquals("alt-1", summary.id)
        assertEquals("Public Alt", summary.name)
        assertTrue(summary.uid.isNotBlank())
    }

    @Test(expected = IllegalArgumentException::class)
    fun profileCodecRejectsInvalidIdentityMaterial() {
        IdentityProfileStore.encodeProfiles(
            listOf(StoredIdentityProfile(id = "bad-1", name = "Broken", material = "not-an-identity")),
        )
    }

    @Test
    fun bookmarkCodecKeepsV1FormatWhenUnboundAndUsesV2WhenBound() {
        val unbound =
            ServerBookmark(
                id = "bm-1",
                revision = 1,
                name = "Home",
                host = "voice.example.com",
                port = 9987,
                nickname = "Alex",
            )
        val v1Bytes = BookmarkCodec.encode(listOf(unbound))
        assertEquals(1, DataInputStream(ByteArrayInputStream(v1Bytes)).readInt())
        val decodedV1 = BookmarkCodec.decode(v1Bytes)
        assertEquals(listOf(unbound), decodedV1)
        assertNull(decodedV1.single().identityProfileId)

        val bound = unbound.copy(id = "bm-2", identityProfileId = "alt-profile-1")
        val v2Bytes = BookmarkCodec.encode(listOf(unbound, bound))
        assertEquals(2, DataInputStream(ByteArrayInputStream(v2Bytes)).readInt())
        val decodedV2 = BookmarkCodec.decode(v2Bytes)
        assertEquals(listOf(unbound, bound), decodedV2)
        assertNull(decodedV2[0].identityProfileId)
        assertEquals("alt-profile-1", decodedV2[1].identityProfileId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun bookmarkRejectsMalformedIdentityProfileId() {
        ServerBookmark(
            id = "bm-bad",
            name = "Home",
            host = "voice.example.com",
            port = 9987,
            nickname = "Alex",
            identityProfileId = "../bad id",
        ).validate()
    }
}
