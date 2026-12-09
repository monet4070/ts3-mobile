package io.github.ts3mobile.app.ui

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.OwnAvatarControl
import io.github.ts3mobile.protocol.ServerImage
import io.github.ts3mobile.protocol.ServerImages
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OwnAvatarDialogTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun stageAvatarOpensPickerAndPublishesThePreparedImage() {
        val fixture = fixture()
        val resolver = rule.activity.contentResolver
        val document = uploadTestDocument(resolver, previewPng(600))
        val confirmed = CompletableDeferred<Unit>()
        try {
            val picker = uploadPicker(document, photo = true)
            val control = Control(fixture) { confirmed.await() }
            val images =
                object : ServerImages {
                    var downloads = 0

                    override suspend fun download(image: ServerImage): ChannelFileResult<ByteArray> {
                        downloads++
                        return ChannelFileResult.Failed(ChannelFileFailure.BUSY)
                    }
                }
            rule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    UploadPickerHost(remember { UploadPickerState(SavedStateHandle()) }) {
                        fixture.Render(openServerImages = { images }, openOwnAvatar = { token ->
                            check(token == "upload-ui")
                            control
                        })
                    }
                }
            }
            rule.onNodeWithContentDescription("Me").assertIsDisplayed()
            rule.onNodeWithContentDescription("More options").performClick()
            rule.onNodeWithText("My avatar").performClick()
            rule.onNodeWithText("Choose image").performClick()
            rule.onNodeWithContentDescription("Preview avatar").assertIsDisplayed()
            rule.onNodeWithText("Upload avatar").performClick()
            rule.onNodeWithText("Updating avatar…").assertIsDisplayed()
            rule.runOnIdle {
                assertTrue(fixture.state.value.snapshot.participants.any { it.id == 1 && it.avatar != null })
                assertEquals(0, images.downloads)
            }
            confirmed.complete(Unit)
            rule.onNodeWithText("My avatar").assertDoesNotExist()
            rule.runOnIdle {
                val bytes = checkNotNull(control.bytes)
                assertTrue(bytes.size in 1..OwnAvatarControl.MAX_UPLOAD_BYTES)
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                assertEquals(bitmap.width, bitmap.height)
                assertTrue(bitmap.width <= 300)
            }
        } finally {
            confirmed.complete(Unit)
            resolver.delete(document, null, null)
        }
    }

    @Test fun menuCanClearCurrentAvatarAtLargeFontInDarkMode() {
        val fixture = fixture()
        val control = Control(fixture)
        control.setAvatar(ServerImage.avatar(UID, "0".repeat(32)))
        rule.setContent { fixture.Render(dark = true, fontScale = 1.8f, openOwnAvatar = { control }) }
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("My avatar").performClick()
        rule.onNodeWithText("Remove avatar").performClick()
        rule.onNodeWithText("Your avatar will no longer appear on this server.").assertIsDisplayed()
        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("My avatar").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, control.clears) }
    }

    private fun fixture() =
        UiFixture(connected = true).apply {
            val initial = state.value
            val snapshot = initial.snapshot
            state.value =
                initial.copy(
                    bookmarkConnection = BookmarkConnection("upload-ui", "fixture.invalid", 9987, "Alex"),
                    snapshot =
                        snapshot.copy(
                            participants =
                                snapshot.participants.map {
                                    if (it.id == snapshot.ownClientId) it.copy(uniqueIdentifier = UID) else it
                                },
                        ),
                )
        }

    private class Control(private val fixture: UiFixture, private val beforeReturn: suspend () -> Unit = {}) : OwnAvatarControl {
        var bytes: ByteArray? = null
        var clears = 0

        override suspend fun uploadAvatar(imageBytes: ByteArray): ChannelFileResult<ServerImage.Avatar> {
            bytes = imageBytes
            val avatar = checkNotNull(ServerImage.avatar(UID, imageBytes))
            setAvatar(avatar)
            beforeReturn()
            return ChannelFileResult.Success(avatar)
        }

        override suspend fun clearAvatar(): ChannelFileResult<Unit> {
            clears++
            setAvatar(null)
            return ChannelFileResult.Success(Unit)
        }

        fun setAvatar(avatar: ServerImage.Avatar?) {
            val state = fixture.state.value
            val snapshot = state.snapshot
            fixture.state.value =
                state.copy(
                    snapshot =
                        snapshot.copy(
                            participants =
                                snapshot.participants.map {
                                    if (it.id == snapshot.ownClientId) it.copy(avatar = avatar) else it
                                },
                        ),
                )
        }
    }

    private companion object {
        const val UID = "AAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
}
