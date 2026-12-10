package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path

class ChannelFileManageAndPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun imageEntryOpensPreviewDeletesStagingAndAllowsCreateAndDeleteWithConfirmation() {
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        val fixture = ManageableFakeFiles(pngBytes)
        compose.setContent {
            ApplicationTheme {
                TestVerifiedFileSaveHost {
                    ChannelFilesDialog(fixture) {}
                }
            }
        }

        // 1. Clicking image opens preview dialog and cleans up staged preview temp file
        compose.onNodeWithText("map.png").assertIsDisplayed().performClick()
        compose.onNodeWithText(resources.getString(R.string.channel_files_image_save)).assertIsDisplayed()
        compose.runOnIdle {
            assertFalse("Preview staged file must be deleted after decode", Files.exists(checkNotNull(fixture.lastStaged)))
        }
        compose.onNodeWithContentDescription("map.png").assertIsDisplayed()
        compose.onAllNodesWithText(resources.getString(R.string.action_close)).onLast().performClick()

        // 2. Create folder validates input and refreshes listing
        compose.onNodeWithText(resources.getString(R.string.channel_files_new_folder_action)).performClick()
        compose.onNodeWithText(resources.getString(R.string.channel_files_new_folder_label)).performTextInput("Maps")
        compose.onNodeWithText(resources.getString(R.string.channel_files_new_folder_create)).performClick()
        compose.onNodeWithText("Maps").assertIsDisplayed()
        assertEquals(listOf("/Maps"), fixture.createdDirs)

        // 3. Delete requires explicit confirmation dialog and refreshes listing
        compose.onNodeWithContentDescription(resources.getString(R.string.channel_files_delete_named, "Maps")).performClick()
        compose.onNodeWithText(resources.getString(R.string.channel_files_delete_folder_title)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.action_delete)).performClick()
        compose.onNodeWithText("Maps").assertDoesNotExist()
        assertEquals(listOf("/Maps"), fixture.deletedPaths)
    }

    @Test fun permissionDeniedDeleteShowsClearErrorWithoutRemovingRow() {
        val fixture = ManageableFakeFiles(byteArrayOf(1, 2, 3), deleteFailure = ChannelFileFailure.PERMISSION_DENIED)
        compose.setContent {
            ApplicationTheme {
                TestVerifiedFileSaveHost {
                    ChannelFilesDialog(fixture) {}
                }
            }
        }

        compose.onNodeWithContentDescription(resources.getString(R.string.channel_files_delete_named, "notes.txt")).performClick()
        compose.onNodeWithText(resources.getString(R.string.action_delete)).performClick()
        compose.onNodeWithText(resources.getString(R.string.upload_permission_denied)).assertIsDisplayed()
        compose.onNodeWithText("notes.txt").assertIsDisplayed()
    }

    private class ManageableFakeFiles(
        private val pngBytes: ByteArray,
        private val deleteFailure: ChannelFileFailure? = null,
    ) : ChannelFiles {
        override val supportsManage: Boolean = true
        val entries =
            mutableListOf(
                ChannelFileEntry("map.png", directory = false, size = pngBytes.size.toLong()),
                ChannelFileEntry("notes.txt", directory = false, size = 128L),
            )
        val createdDirs = mutableListOf<String>()
        val deletedPaths = mutableListOf<String>()
        var lastStaged: Path? = null

        override suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>> =
            ChannelFileResult.Success(entries.toList())

        override suspend fun stageDownload(
            remotePath: String,
            privateDirectory: Path,
        ): ChannelFileResult<Path> {
            val staged = Files.createTempFile(privateDirectory, "preview-", ".bin")
            Files.write(staged, pngBytes)
            lastStaged = staged
            return ChannelFileResult.Success(staged)
        }

        override suspend fun createDirectory(remotePath: String): ChannelFileResult<Unit> {
            createdDirs += remotePath
            entries += ChannelFileEntry(remotePath.substringAfterLast('/'), directory = true, size = 0L)
            return ChannelFileResult.Success(Unit)
        }

        override suspend fun delete(remotePath: String): ChannelFileResult<Unit> {
            if (deleteFailure != null) return ChannelFileResult.Failed(deleteFailure)
            deletedPaths += remotePath
            entries.removeAll { it.name == remotePath.substringAfterLast('/') }
            return ChannelFileResult.Success(Unit)
        }
    }
}
