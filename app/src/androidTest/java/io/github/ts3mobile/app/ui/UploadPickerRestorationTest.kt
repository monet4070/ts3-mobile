package io.github.ts3mobile.app.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import io.github.ts3mobile.app.bookmarks.BookmarkConnection
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.OwnAvatarControl
import io.github.ts3mobile.protocol.ServerImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Path

class UploadPickerRestorationTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun channelSelectionWaitsForServiceRebindAndReturnsToTheOriginalFolder() = channelSelection(invalidateVisit = false)

    @Test fun channelSelectionForARetiredVisitIsDiscardedEvenWhenTheChannelIdMatches() = channelSelection(invalidateVisit = true)

    private fun channelSelection(invalidateVisit: Boolean) {
        val fixture = connectedFixture()
        val picker = DelayedPicker(photo = false)
        val retained = UploadPickerState(SavedStateHandle())
        val bound = mutableStateOf(true)
        var current = true
        var uploadedPath: String? = null
        val files =
            object : ChannelFiles {
                override val supportsUpload = true

                override fun isCurrent() = current

                override suspend fun list(directory: String) =
                    ChannelFileResult.Success(if (directory == "/") listOf(ChannelFileEntry("Folder", true, 0)) else emptyList())

                override suspend fun stageDownload(
                    remotePath: String,
                    privateDirectory: Path,
                ): ChannelFileResult<Path> = error("Download not requested")

                override suspend fun upload(
                    remotePath: String,
                    stagedFile: Path,
                    overwrite: Boolean,
                    onProgress: (Long, Long) -> Unit,
                ): ChannelFileResult<Unit> {
                    uploadedPath = remotePath
                    return ChannelFileResult.Success(Unit)
                }
            }
        val resolver = rule.activity.contentResolver
        val uri = uploadTestDocument(resolver, byteArrayOf(1)).buildUpon().appendQueryParameter("reportedBytes", "1").build()
        try {
            val restore = StateRestorationTester(rule)
            restore.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    UploadPickerHost(retained) { fixture.Render(openChannelFiles = if (bound.value) ({ files }) else null) }
                }
            }
            rule.onNodeWithContentDescription("More options").performClick()
            rule.onNodeWithText("Channel files").performClick()
            rule.onNodeWithText("Folder").performClick()
            rule.onNodeWithText("/Folder").assertIsDisplayed()
            rule.onNodeWithText("Upload file").performClick()
            val connected = fixture.state.value
            rule.runOnIdle {
                bound.value = false
                fixture.state.value = TeamSpeakServiceState()
            }
            restore.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                val choice = checkNotNull(retained.pending)
                assertEquals("/Folder", (choice.target as UploadPickerTarget.Channel).directory)
                if (invalidateVisit) current = false
                picker.returnResult(uri)
                if (invalidateVisit) assertNull(retained.pending) else assertTrue(checkNotNull(retained.pending).ready)
                bound.value = true
            }
            rule.waitForIdle()
            rule.runOnIdle {
                if (!invalidateVisit) assertTrue(checkNotNull(retained.pending).ready)
                fixture.state.value = connected
            }
            if (invalidateVisit) {
                rule.onNodeWithText("/Folder").assertDoesNotExist()
                rule.runOnIdle { assertNull(uploadedPath) }
            } else {
                rule.onNodeWithText("File uploaded").assertIsDisplayed()
                rule.onNodeWithText("/Folder").assertIsDisplayed()
                rule.runOnIdle { assertEquals("/Folder/fixture-video.mp4", uploadedPath) }
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun avatarSelectionBeforeServiceRebindIsPreparedAfterRecreation() {
        val fixture = connectedFixture()
        val picker = DelayedPicker(photo = true)
        val retained = UploadPickerState(SavedStateHandle())
        val bound = mutableStateOf(true)
        var uploadedSize = 0
        val control =
            object : OwnAvatarControl {
                override suspend fun uploadAvatar(imageBytes: ByteArray): ChannelFileResult<ServerImage.Avatar> {
                    uploadedSize = imageBytes.size
                    return ChannelFileResult.Success(checkNotNull(ServerImage.avatar(UID, imageBytes)))
                }

                override suspend fun clearAvatar(): ChannelFileResult<Unit> = error("Clear not requested")
            }
        val resolver = rule.activity.contentResolver
        val uri = uploadTestDocument(resolver, previewPng(80))
        try {
            val restore = StateRestorationTester(rule)
            restore.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    UploadPickerHost(retained) { fixture.Render(openOwnAvatar = if (bound.value) ({ _ -> control }) else null) }
                }
            }
            rule.onNodeWithContentDescription("More options").performClick()
            rule.onNodeWithText("My avatar").performClick()
            rule.onNodeWithText("Choose image").performClick()
            rule.runOnIdle { bound.value = false }
            restore.emulateSavedInstanceStateRestore()
            rule.runOnIdle {
                picker.returnResult(uri)
                assertNotNull(retained.pending?.uri)
                bound.value = true
            }
            rule.onNodeWithContentDescription("Preview avatar").assertIsDisplayed()
            rule.onNodeWithText("Upload avatar").performClick()
            rule.runOnIdle { assertTrue(uploadedSize > 0) }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun activeChannelUploadContinuesAcrossRotationAndCompletes() {
        val fixture = connectedFixture()
        val picker = DelayedPicker(photo = false)
        val retainedScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val retained = UploadPickerState(SavedStateHandle(), retainedScope)
        val finishUpload = CompletableDeferred<Unit>()
        var uploadedPath: String? = null
        val files =
            object : ChannelFiles {
                override val supportsUpload = true

                override suspend fun list(directory: String) = ChannelFileResult.Success(emptyList<ChannelFileEntry>())

                override suspend fun stageDownload(
                    remotePath: String,
                    privateDirectory: Path,
                ): ChannelFileResult<Path> = error("Download not requested")

                override suspend fun upload(
                    remotePath: String,
                    stagedFile: Path,
                    overwrite: Boolean,
                    onProgress: (Long, Long) -> Unit,
                ): ChannelFileResult<Unit> {
                    onProgress(5, 10)
                    finishUpload.await()
                    uploadedPath = remotePath
                    return ChannelFileResult.Success(Unit)
                }
            }
        val resolver = rule.activity.contentResolver
        val uri = uploadTestDocument(resolver, byteArrayOf(1, 2, 3)).buildUpon().appendQueryParameter("reportedBytes", "3").build()
        try {
            val restore = StateRestorationTester(rule)
            restore.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    UploadPickerHost(retained) { fixture.Render(openChannelFiles = { files }) }
                }
            }
            rule.onNodeWithContentDescription("More options").performClick()
            rule.onNodeWithText("Channel files").performClick()
            rule.onNodeWithText("Upload file").performClick()
            rule.runOnIdle { picker.returnResult(uri) }
            rule.onNodeWithText("Uploading · 50%").assertIsDisplayed()

            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithText("Uploading · 50%").assertIsDisplayed()
            finishUpload.complete(Unit)
            rule.onNodeWithText("File uploaded").assertIsDisplayed()
            rule.runOnIdle { assertEquals("/fixture-video.mp4", uploadedPath) }
        } finally {
            finishUpload.complete(Unit)
            retainedScope.cancel()
            resolver.delete(uri, null, null)
        }
    }

    @Test fun preparedAvatarPreviewSurvivesRotationBeforeUpload() {
        val fixture = connectedFixture()
        val picker = DelayedPicker(photo = true)
        val retainedScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val retained = UploadPickerState(SavedStateHandle(), retainedScope)
        var uploadedSize = 0
        val control =
            object : OwnAvatarControl {
                override suspend fun uploadAvatar(imageBytes: ByteArray): ChannelFileResult<ServerImage.Avatar> {
                    uploadedSize = imageBytes.size
                    return ChannelFileResult.Success(checkNotNull(ServerImage.avatar(UID, imageBytes)))
                }

                override suspend fun clearAvatar(): ChannelFileResult<Unit> = error("Clear not requested")
            }
        val resolver = rule.activity.contentResolver
        val uri = uploadTestDocument(resolver, previewPng(80))
        try {
            val restore = StateRestorationTester(rule)
            restore.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                    UploadPickerHost(retained) { fixture.Render(openOwnAvatar = { _ -> control }) }
                }
            }
            rule.onNodeWithContentDescription("More options").performClick()
            rule.onNodeWithText("My avatar").performClick()
            rule.onNodeWithText("Choose image").performClick()
            rule.runOnIdle { picker.returnResult(uri) }
            rule.onNodeWithContentDescription("Preview avatar").assertIsDisplayed()

            restore.emulateSavedInstanceStateRestore()
            rule.onNodeWithContentDescription("Preview avatar").assertIsDisplayed()
            rule.onNodeWithText("Upload avatar").performClick()
            rule.runOnIdle { assertTrue(uploadedSize > 0) }
        } finally {
            retainedScope.cancel()
            resolver.delete(uri, null, null)
        }
    }

    private fun connectedFixture() =
        UiFixture(connected = true).apply {
            val initial = state.value
            state.value =
                initial.copy(
                    bookmarkConnection = BookmarkConnection("picker-session", "fixture.invalid", 9987, "Fixture"),
                    snapshot =
                        initial.snapshot.copy(
                            participants =
                                initial.snapshot.participants.map {
                                    if (it.id == initial.snapshot.ownClientId) it.copy(uniqueIdentifier = UID) else it
                                },
                        ),
                )
        }

    private class DelayedPicker(private val photo: Boolean) : ActivityResultRegistryOwner {
        private var pendingCode: Int? = null
        override val activityResultRegistry =
            object : ActivityResultRegistry() {
                override fun <Input, Output> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<Input, Output>,
                    input: Input,
                    options: ActivityOptionsCompat?,
                ) {
                    val expected =
                        if (photo) contract is ActivityResultContracts.PickVisualMedia else contract is ActivityResultContracts.OpenDocument
                    assertTrue(expected)
                    pendingCode = requestCode
                }
            }

        fun returnResult(uri: Uri) {
            assertTrue(activityResultRegistry.dispatchResult(checkNotNull(pendingCode), Activity.RESULT_OK, Intent().setData(uri)))
            pendingCode = null
        }
    }

    private companion object {
        const val UID = "AAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
}
