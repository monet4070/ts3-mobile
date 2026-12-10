package io.github.ts3mobile.app.bookmarks

import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.ts3mobile.app.identity.documents.AndroidBackupDocument

/** Bridges SAF document pickers to [BookmarkBackupController] without bloating MainActivity. */
internal class BookmarkBackupDocumentBridge(
    private val activity: ComponentActivity,
    private val controller: () -> BookmarkBackupController,
) {
    private val createDocument =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            controller().onExportDocumentPicked(uri?.let { AndroidBackupDocument(activity.contentResolver, it) })
        }

    private val openDocument =
        activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            controller().onImportDocumentPicked(uri?.let { AndroidBackupDocument(activity.contentResolver, it) })
        }

    fun launchExport(token: Long) {
        val active = controller()
        if (!active.claimCreateDocumentRequest(token)) return
        try {
            createDocument.launch(BookmarkBackupCodec.DEFAULT_FILE_NAME)
        } catch (_: Exception) {
            active.onExportPickerUnavailable()
        }
    }

    fun launchImport(token: Long) {
        val active = controller()
        if (!active.claimOpenDocumentRequest(token)) return
        try {
            openDocument.launch(arrayOf("*/*"))
        } catch (_: Exception) {
            active.onImportPickerUnavailable()
        }
    }
}
