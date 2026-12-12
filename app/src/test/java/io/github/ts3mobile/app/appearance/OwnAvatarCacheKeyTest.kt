package io.github.ts3mobile.app.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OwnAvatarCacheKeyTest {
    @Test fun keyNormalizesHostAndIsolatesPortsAndIdentities() {
        val defaultKey = ownAvatarCacheKey(" Voice.Example.ORG ", 9987, null)
        val sameKey = ownAvatarCacheKey("voice.example.org", 9987, "")
        val otherPort = ownAvatarCacheKey("voice.example.org", 9988, null)
        val extraIdentity = ownAvatarCacheKey("voice.example.org", 9987, "profile-2")

        assertNotNull(defaultKey)
        assertEquals(defaultKey, sameKey)
        assertNotEquals(defaultKey, otherPort)
        assertNotEquals(defaultKey, extraIdentity)
        // Hash must not expose plaintext hostname.
        assertFalse(defaultKey!!.contains("example", ignoreCase = true))
        assertEquals(64, defaultKey.length)
    }

    @Test fun invalidHostOrPortProducesNoKey() {
        assertNull(ownAvatarCacheKey("   ", 9987, null))
        assertNull(ownAvatarCacheKey("voice.example.org", 0, null))
        assertNull(ownAvatarCacheKey("voice.example.org", 65536, null))
    }
}
