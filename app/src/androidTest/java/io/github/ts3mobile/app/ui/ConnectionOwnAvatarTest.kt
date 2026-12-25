package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.appearance.OwnAvatarCache
import io.github.ts3mobile.app.ui.theme.Ts3MobileTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class ConnectionOwnAvatarTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun ownAvatarCacheSavesDownscalesReadsAndClearsPerServerAndIdentity() =
        runBlocking {
            val dir = File(rule.activity.cacheDir, "own-avatar-cache-test-${System.nanoTime()}")
            try {
                val cache = OwnAvatarCache(dir)
                val source = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
                cache.save("Voice.Example.ORG", 9987, null, source)

                val reloaded = OwnAvatarCache(dir).read("voice.example.org", 9987, null)
                assertNotNull(reloaded)
                assertTrue("Expected downscaled thumbnail", reloaded!!.width <= 128 && reloaded.height <= 128)
                assertNull(OwnAvatarCache(dir).read("voice.example.org", 9987, "extra-id"))
                assertNull(OwnAvatarCache(dir).read("voice.example.org", 9988, null))

                cache.clear("voice.example.org", 9987, null)
                assertNull(OwnAvatarCache(dir).read("voice.example.org", 9987, null))
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test fun concurrentSavesLeaveOneValidThumbnailWithoutTempFiles() =
        runBlocking {
            val dir = File(rule.activity.cacheDir, "own-avatar-concurrent-${System.nanoTime()}")
            try {
                val cache = OwnAvatarCache(dir)
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
                colors.map { color ->
                    async(Dispatchers.IO) {
                        val source = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                        try {
                            cache.save("voice.example.org", 9987, null, source)
                        } finally {
                            source.recycle()
                        }
                    }
                }.awaitAll()
                val reloaded = OwnAvatarCache(dir).read("voice.example.org", 9987, null)
                assertNotNull(reloaded)
                assertTrue(reloaded!!.width <= 128 && reloaded.height <= 128)
                assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
                cache.clear("voice.example.org", 9987, null)
                assertNull(OwnAvatarCache(dir).read("voice.example.org", 9987, null))
                assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
            } finally {
                dir.deleteRecursively()
            }
        }

    @Test fun connectionFieldsRenderCachedOwnAvatarAndFallBackWhenCleared() {
        val sample = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val app = rule.activity.application as? Ts3MobileApplication
        val host = "avatar-ui-fixture.example.invalid"
        if (app != null) {
            runBlocking { app.ownAvatars.save(host, 9987, null, sample) }
        }
        try {
            val fixture = UiFixture(connected = false)
            fixture.form.value = fixture.form.value.copy(host = host, port = "9987")
            rule.setContent { fixture.Render() }
            if (app != null) {
                rule.waitUntil(3_000L) {
                    rule.onAllNodes(androidx.compose.ui.test.hasTestTag("connection_own_avatar")).fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithTag("connection_own_avatar").assertIsDisplayed()
                // Switching to an identity without a cached avatar falls back to DefaultAvatar.
                rule.runOnIdle { fixture.form.value = fixture.form.value.copy(identityProfileId = "other-profile") }
                rule.waitUntil(3_000L) {
                    rule.onAllNodes(androidx.compose.ui.test.hasTestTag("connection_own_avatar")).fetchSemanticsNodes().isEmpty()
                }
                assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("connection_own_avatar")).fetchSemanticsNodes().size)
            }
        } finally {
            if (app != null) {
                runBlocking { app.ownAvatars.clear(host, 9987, null) }
            }
        }
    }

    @Test fun connectionFieldsDirectlyRenderProvidedBitmap() {
        val sample = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        rule.setContent {
            Ts3MobileTheme {
                ConnectionFields(
                    form = ConnectionFormState(host = "voice.example.org", nickname = "Monet"),
                    enabled = true,
                    onHostChanged = {},
                    onPortChanged = {},
                    onNicknameChanged = {},
                    onPasswordChanged = {},
                    passwordVisible = false,
                    onPasswordVisibility = {},
                    ownAvatar = sample,
                )
            }
        }
        rule.onNodeWithTag("connection_own_avatar").assertIsDisplayed()
    }
}
