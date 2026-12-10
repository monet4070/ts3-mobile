package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.isChannelFileName

internal fun ChannelFileFailure.manageFileMessage(): Int =
    when (this) {
        ChannelFileFailure.PERMISSION_DENIED -> R.string.channel_files_manage_permission_denied
        ChannelFileFailure.ALREADY_EXISTS -> R.string.channel_files_new_folder_exists
        ChannelFileFailure.REJECTED -> R.string.channel_files_manage_rejected
        else -> fileMessage()
    }

@Composable
internal fun CreateChannelFolderDialog(
    existingNames: Set<String>,
    busy: Boolean,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var folderName by remember { mutableStateOf("") }
    val trimmed = folderName.trim()
    val validName = trimmed.isChannelFileName()
    val duplicate = trimmed.isNotEmpty() && existingNames.any { it.equals(trimmed, ignoreCase = true) }

    InputDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { FeatureTitle(UiIcon.Folder, stringResource(R.string.channel_files_new_folder_title)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = folderName,
                    onValueChange = { if (it.length <= 255) folderName = it },
                    label = { Text(stringResource(R.string.channel_files_new_folder_label)) },
                    enabled = !busy,
                    isError = trimmed.isNotEmpty() && (!validName || duplicate),
                    singleLine = true,
                    colors = connectionFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (trimmed.isNotEmpty() && !validName) {
                    FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_new_folder_invalid), error = true)
                } else if (duplicate) {
                    FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_new_folder_exists), error = true)
                }
            }
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Folder,
                stringResource(R.string.channel_files_new_folder_create),
                onClick = { onCreate(trimmed) },
                enabled = !busy && validName && !duplicate,
                style = FeatureActionStyle.PRIMARY,
            )
        },
        dismissButton = {
            FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onClick = onDismiss, enabled = !busy)
        },
    )
}

@Composable
internal fun DeleteChannelFileConfirmDialog(
    entryName: String,
    isDirectory: Boolean,
    busy: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    InputDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            FeatureTitle(
                UiIcon.Trash,
                stringResource(
                    if (isDirectory) R.string.channel_files_delete_folder_title else R.string.channel_files_delete_file_title,
                ),
            )
        },
        text = {
            FeatureNotice(
                UiIcon.Info,
                stringResource(R.string.channel_files_delete_confirm_body, entryName),
                error = true,
            )
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Trash,
                stringResource(R.string.action_delete),
                onClick = onConfirm,
                enabled = !busy,
                style = FeatureActionStyle.PRIMARY,
            )
        },
        dismissButton = {
            FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onClick = onDismiss, enabled = !busy)
        },
    )
}
