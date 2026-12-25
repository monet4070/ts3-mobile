package io.github.ts3mobile.app.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.isPreviewableImageName
import kotlinx.coroutines.launch

@Composable
internal fun ChannelFilesDialog(
    files: ChannelFiles,
    uploadTarget: UploadPickerTarget.Channel? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val pickerState = LocalUploadPicker.current?.state
    val (transfer, chooseDestination) = rememberVerifiedFileTransfer(files, files::isCurrent)
    var directory by remember(files) { mutableStateOf(uploadTarget?.directory ?: "/") }
    var refresh by remember(files) { mutableIntStateOf(0) }
    var entries by remember(files) { mutableStateOf<List<ChannelFileEntry>?>(null) }
    var failure by remember(files) { mutableStateOf<ChannelFileFailure?>(null) }
    var previewEntry by remember(files, directory) { mutableStateOf<ChannelFileEntry?>(null) }
    var creatingFolder by remember(files, directory) { mutableStateOf(false) }
    var deletingEntry by remember(files, directory) { mutableStateOf<ChannelFileEntry?>(null) }
    var manageBusy by remember(files) { mutableStateOf(false) }
    var manageFailure by remember(files, directory) { mutableStateOf<ChannelFileFailure?>(null) }
    val scope = rememberCoroutineScope()
    val currentTarget = uploadTarget?.copy(directory = directory)
    val (upload, chooseUpload) =
        rememberChannelFileUpload(
            files,
            directory,
            currentTarget,
            entries.orEmpty(),
            listingSettled = entries != null || failure != null,
        )
    var seenUploads by remember(files, directory) { mutableIntStateOf(upload.completedCount) }
    LaunchedEffect(upload.completedCount) {
        if (upload.completedCount > seenUploads) {
            seenUploads = upload.completedCount
            refresh++
        }
    }
    val dismiss = {
        transfer.dismiss()
        if (!upload.locked) pickerState?.clearChannelUpload(currentTarget)
        onDismiss()
    }

    fun navigate(nextDirectory: String) {
        pickerState?.clearChannelUpload(currentTarget)
        entries = null
        failure = null
        directory = nextDirectory
    }

    LaunchedEffect(files, directory, refresh) {
        entries = null
        failure = null
        manageFailure = null
        transfer.resetFeedback()
        when (val result = files.list(directory)) {
            is ChannelFileResult.Success ->
                entries = result.value.sortedWith(compareByDescending<ChannelFileEntry> { it.directory }.thenBy { it.name })
            is ChannelFileResult.Failed -> failure = result.reason
        }
    }

    val locked = transfer.locked || upload.locked || manageBusy
    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!transfer.saving && !upload.locked && !manageBusy) dismiss() },
        title = { FeatureTitle(UiIcon.Folder, stringResource(R.string.channel_files_probe_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FeatureNotice(UiIcon.Folder, directory, Modifier.guideAnchor(GuideAnchor.FILE_LIST))
                if (directory != "/" || files.supportsManage) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (directory != "/") {
                            FeatureAction(
                                UiIcon.ParentFolder,
                                stringResource(R.string.channel_files_parent),
                                { navigate(directory.substringBeforeLast('/').ifEmpty { "/" }) },
                                enabled = !locked,
                            )
                        }
                        if (files.supportsManage) {
                            FeatureAction(
                                UiIcon.Folder,
                                stringResource(R.string.channel_files_new_folder_action),
                                {
                                    manageFailure = null
                                    creatingFolder = true
                                },
                                enabled = !locked && files.isCurrent() && entries != null,
                            )
                        }
                    }
                }
                if (entries == null && failure == null) FeatureNotice(UiIcon.Refresh, stringResource(R.string.channel_files_loading))
                FileTransferFeedback(transfer, failure)
                manageFailure?.let {
                    FeatureNotice(UiIcon.Info, stringResource(it.manageFileMessage()), error = true)
                }
                upload.Feedback()
                val listed = entries.orEmpty()
                if (entries?.isEmpty() == true) FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_empty))
                if (listed.isNotEmpty()) {
                    Panel(Modifier.fillMaxWidth()) {
                        LazyColumn(Modifier.heightIn(max = 240.dp)) {
                            itemsIndexed(listed, key = { _, entry -> entry.name }) { index, entry ->
                                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                val folderLabel = stringResource(R.string.channel_files_folder)
                                val guideTarget = if (index == 0) Modifier.guideAnchor(GuideAnchor.FILE_ENTRY) else Modifier
                                val previewableImage =
                                    !entry.directory && entry.name.isPreviewableImageName() &&
                                        entry.size in 1..ChannelFiles.MAX_IMAGE_PREVIEW_BYTES
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    FeatureListRow(
                                        when {
                                            entry.directory -> UiIcon.Folder
                                            previewableImage -> UiIcon.Image
                                            else -> UiIcon.FileText
                                        },
                                        entry.name,
                                        onClick = {
                                            val remotePath = directory.trimEnd('/') + "/" + entry.name
                                            if (entry.directory) {
                                                navigate(remotePath)
                                            } else if (previewableImage) {
                                                failure = null
                                                manageFailure = null
                                                upload.resetFeedback()
                                                previewEntry = entry
                                            } else {
                                                failure = null
                                                manageFailure = null
                                                upload.resetFeedback()
                                                transfer.start(entry.name) { cache -> files.stageDownload(remotePath, cache) }
                                            }
                                        },
                                        modifier =
                                            Modifier.weight(1f).then(
                                                if (entry.directory) {
                                                    guideTarget.semantics { stateDescription = folderLabel }
                                                } else {
                                                    guideTarget
                                                },
                                            ),
                                        enabled = !locked,
                                        trailing =
                                            when {
                                                entry.directory -> UiIcon.ChevronRight
                                                previewableImage -> UiIcon.Eye
                                                else -> UiIcon.Download
                                            },
                                        detail = if (entry.directory) null else Formatter.formatFileSize(context, entry.size),
                                    )
                                    if (files.supportsManage) {
                                        IconButton(
                                            onClick = {
                                                manageFailure = null
                                                deletingEntry = entry
                                            },
                                            enabled = !locked && files.isCurrent(),
                                            modifier = Modifier.size(44.dp),
                                        ) {
                                            AppIcon(
                                                UiIcon.Trash,
                                                stringResource(R.string.channel_files_delete_named, entry.name),
                                                Modifier.size(16.dp),
                                                MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                transfer.canSave ->
                    FeatureAction(
                        UiIcon.Download,
                        stringResource(R.string.channel_files_save),
                        chooseDestination,
                        style = FeatureActionStyle.PRIMARY,
                    )
                failure != null && entries == null ->
                    FeatureAction(
                        UiIcon.Refresh,
                        stringResource(R.string.channel_files_reload),
                        onClick = { refresh++ },
                        enabled = !locked && failure != ChannelFileFailure.RECONNECT_REQUIRED,
                    )
            }
            if (files.supportsUpload && uploadTarget != null && !transfer.locked && !upload.running) {
                FeatureAction(
                    UiIcon.Add,
                    stringResource(R.string.channel_upload_action),
                    chooseUpload,
                    enabled =
                        !locked && files.isCurrent() &&
                            (
                                entries != null || failure != null && failure != ChannelFileFailure.RECONNECT_REQUIRED &&
                                    failure != ChannelFileFailure.SESSION_CHANGED
                            ),
                )
            }
        },
        dismissButton = {
            if (upload.running) {
                FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), upload::cancel)
            } else {
                FeatureAction(
                    UiIcon.Close,
                    stringResource(R.string.action_close),
                    dismiss,
                    enabled = !transfer.saving && !upload.locked && !manageBusy,
                )
            }
        },
    )
    upload.Prompts()
    previewEntry?.let { entry ->
        val remotePath = directory.trimEnd('/') + "/" + entry.name
        ChannelFileImagePreviewDialog(
            files = files,
            entry = entry,
            remotePath = remotePath,
            onSave = {
                failure = null
                manageFailure = null
                upload.resetFeedback()
                transfer.start(entry.name) { cache -> files.stageDownload(remotePath, cache) }
            },
            onDismiss = { previewEntry = null },
        )
    }
    if (creatingFolder) {
        CreateChannelFolderDialog(
            existingNames = entries.orEmpty().mapTo(mutableSetOf()) { it.name },
            busy = manageBusy,
            onCreate = { folderName ->
                val remotePath = directory.trimEnd('/') + "/" + folderName
                manageBusy = true
                manageFailure = null
                scope.launch {
                    val result = files.createDirectory(remotePath)
                    manageBusy = false
                    creatingFolder = false
                    when (result) {
                        is ChannelFileResult.Success -> refresh++
                        is ChannelFileResult.Failed -> manageFailure = result.reason
                    }
                }
            },
            onDismiss = { creatingFolder = false },
        )
    }
    deletingEntry?.let { entry ->
        val remotePath = directory.trimEnd('/') + "/" + entry.name
        DeleteChannelFileConfirmDialog(
            entryName = entry.name,
            isDirectory = entry.directory,
            busy = manageBusy,
            onConfirm = {
                manageBusy = true
                manageFailure = null
                scope.launch {
                    val result = files.delete(remotePath)
                    manageBusy = false
                    deletingEntry = null
                    when (result) {
                        is ChannelFileResult.Success -> refresh++
                        is ChannelFileResult.Failed -> manageFailure = result.reason
                    }
                }
            },
            onDismiss = { deletingEntry = null },
        )
    }
}

@Composable
internal fun FileTransferFeedback(
    transfer: VerifiedFileTransfer,
    listingFailure: ChannelFileFailure? = null,
) {
    val failure = listingFailure ?: transfer.failure
    val saveIssue = transfer.saveIssue
    when {
        saveIssue != null -> FeatureNotice(UiIcon.Info, stringResource(saveIssue.documentMessage()), error = true)
        failure != null -> FeatureNotice(UiIcon.Info, stringResource(failure.fileMessage()), error = true)
        transfer.downloading -> FeatureNotice(UiIcon.Download, stringResource(R.string.channel_files_downloading))
        transfer.saving -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.channel_files_saving))
        transfer.canSave -> FeatureNotice(UiIcon.Check, stringResource(R.string.channel_files_ready))
        transfer.saved -> FeatureNotice(UiIcon.Check, stringResource(R.string.channel_files_saved))
    }
}
