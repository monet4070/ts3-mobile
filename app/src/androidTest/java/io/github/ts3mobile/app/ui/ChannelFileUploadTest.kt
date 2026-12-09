package io.github.ts3mobile.app.ui

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ChannelFileUploadTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun serverConflictNeedsConfirmationAndSuccessRefreshesTheList() {
        val bytes = byteArrayOf(1, 8, 7)
        val fixture =
            UploadFiles { overwrite ->
                if (overwrite) ChannelFileResult.Success(Unit) else ChannelFileResult.Failed(ChannelFileFailure.ALREADY_EXISTS)
            }
        val resolver = rule.activity.contentResolver
        val document = uploadTestDocument(resolver, bytes)
        try {
            show(fixture, document)
            selectFile()
            rule.onNodeWithText("Replace existing file?").assertIsDisplayed()
            rule.runOnIdle { assertEquals(listOf(false), fixture.overwrites) }
            rule.onNodeWithText("Replace").performClick()
            rule.onNodeWithText("File uploaded").assertIsDisplayed()
            rule.onNodeWithText("sample.txt").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(listOf(false, true), fixture.overwrites)
                assertEquals(2, fixture.listings)
                assertArrayEquals(bytes, fixture.bytes)
                assertFalse(Files.exists(checkNotNull(fixture.staged)))
            }
        } finally {
            resolver.delete(document, null, null)
        }
    }

    @Test fun whileUploadingEntriesAreLockedAndPermissionErrorIsVisible() {
        val finish = CompletableDeferred<Unit>()
        val fixture =
            UploadFiles(listed = listOf(ChannelFileEntry("Subfolder", true, 0))) {
                finish.await()
                ChannelFileResult.Failed(ChannelFileFailure.PERMISSION_DENIED)
            }
        val resolver = rule.activity.contentResolver
        val document = uploadTestDocument(resolver, ByteArray(1_024))
        try {
            show(fixture, document)
            selectFile()
            rule.onNodeWithText("Uploading · 50%").assertIsDisplayed()
            rule.onNodeWithText("Subfolder").assertIsNotEnabled()
            finish.complete(Unit)
            rule.onNodeWithText("The server did not grant permission", substring = true).assertIsDisplayed()
            rule.onNodeWithText("File uploaded").assertDoesNotExist()
            rule.runOnIdle { assertFalse(Files.exists(checkNotNull(fixture.staged))) }
        } finally {
            finish.complete(Unit)
            resolver.delete(document, null, null)
        }
    }

    @Test fun ignoresFileUriReturnedByChooser() {
        val fixture = UploadFiles { error("The app must only open a content-provider URI") }
        show(fixture, Uri.parse("file:///private-test-document.txt"))
        rule.onNodeWithText("Upload file").performClick()
        rule.onNodeWithText("Could not complete the file operation.").assertIsDisplayed()
        rule.runOnIdle { assertTrue(fixture.overwrites.isEmpty()) }
    }

    @Test fun rejectsReportedOversizeBeforeReadingTheDocument() {
        val fixture = UploadFiles { error("Oversized selection must never reach the server") }
        val resolver = rule.activity.contentResolver
        val uri =
            uploadTestDocument(resolver, byteArrayOf(1)).buildUpon()
                .appendQueryParameter("reportedBytes", (500L * 1024 * 1024).toString())
                .appendQueryParameter("denyRead", "true").build()
        try {
            show(fixture, uri)
            rule.onNodeWithText("Upload file").performClick()
            rule.onNodeWithText("The file exceeds the 20 MiB limit", substring = true).assertIsDisplayed()
            rule.runOnIdle { assertTrue(fixture.overwrites.isEmpty()) }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun disablesUploadForExpiredListing() {
        val fixture = UploadFiles(listFailure = ChannelFileFailure.RECONNECT_REQUIRED) { error("Listing is expired") }
        show(fixture, Uri.parse("content://unused.invalid"))
        rule.onNodeWithText("Upload file").assertIsNotEnabled()
    }

    private fun show(
        fixture: ChannelFiles,
        uri: Uri,
    ) {
        val picker = uploadPicker(uri, photo = false)
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                UploadPickerHost(remember { UploadPickerState(SavedStateHandle()) }) {
                    TestVerifiedFileSaveHost { ChannelFilesDialog(fixture, UploadPickerTarget.Channel("fixture", 1L, 7)) {} }
                }
            }
        }
    }

    private fun selectFile() {
        rule.onNodeWithText("Upload file").performClick()
        rule.onNodeWithText("upload").performTextReplacement("sample.txt")
        rule.onNodeWithText("Upload file").performClick()
    }

    private class UploadFiles(
        private val listed: List<ChannelFileEntry> = emptyList(),
        private val listFailure: ChannelFileFailure? = null,
        private val result: suspend (Boolean) -> ChannelFileResult<Unit>,
    ) : ChannelFiles {
        override val supportsUpload = true
        var listings = 0
        val overwrites = mutableListOf<Boolean>()
        var staged: Path? = null
        var bytes: ByteArray? = null
        private var completed = false

        override suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>> {
            listings++
            if (listFailure != null) return ChannelFileResult.Failed(listFailure)
            return ChannelFileResult.Success(listed + if (completed) listOf(ChannelFileEntry("sample.txt", false, 3)) else emptyList())
        }

        override suspend fun stageDownload(
            remotePath: String,
            privateDirectory: Path,
        ): ChannelFileResult<Path> =
            error(
                "Unexpected download",
            )

        override suspend fun upload(
            remotePath: String,
            stagedFile: Path,
            overwrite: Boolean,
            onProgress: (Long, Long) -> Unit,
        ): ChannelFileResult<Unit> {
            assertEquals("/sample.txt", remotePath)
            staged = stagedFile
            bytes = Files.readAllBytes(stagedFile)
            overwrites += overwrite
            onProgress(5, 10)
            return result(overwrite).also { completed = it is ChannelFileResult.Success }
        }
    }
}

internal fun uploadTestDocument(
    resolver: ContentResolver,
    bytes: ByteArray,
): Uri {
    val packageName = InstrumentationRegistry.getInstrumentation().context.packageName
    val uri = Uri.parse("content://$packageName.backup-documents/${UUID.randomUUID()}")
    checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
    return uri
}

internal fun uploadPicker(
    uri: Uri,
    photo: Boolean,
): ActivityResultRegistryOwner =
    object : ActivityResultRegistryOwner {
        override val activityResultRegistry =
            object : ActivityResultRegistry() {
                override fun <Input, Output> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<Input, Output>,
                    input: Input,
                    options: ActivityOptionsCompat?,
                ) {
                    val expectedPicker =
                        if (photo) contract is ActivityResultContracts.PickVisualMedia else contract is ActivityResultContracts.OpenDocument
                    assertTrue(expectedPicker)
                    assertTrue(dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri)))
                }
            }
    }
