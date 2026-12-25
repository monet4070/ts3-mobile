package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.bookmarks.BookmarkBackupState
import io.github.ts3mobile.app.bookmarks.BookmarkBackupStatus
import io.github.ts3mobile.app.bookmarks.BookmarkImportPreview
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.identity.backup.isBackupPassphraseValid

internal enum class BookmarkBackupMode { EXPORT, IMPORT }

@Composable
internal fun BookmarkBackupDialog(
    bookmarkState: BookmarkState,
    backupState: BookmarkBackupState,
    onExport: (includePasswords: Boolean, passphrase: CharArray, confirmation: CharArray) -> Unit,
    onImport: (passphrase: CharArray) -> Unit,
    onConfirmImport: () -> Unit,
    onCancel: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by rememberSaveable {
        mutableStateOf(
            if (bookmarkState.entries.isEmpty() || backupState.status.isImport) {
                BookmarkBackupMode.IMPORT
            } else {
                BookmarkBackupMode.EXPORT
            },
        )
    }
    var includePasswords by rememberSaveable { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf("") }
    var exportConfirm by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }
    var showExportPassphrase by remember { mutableStateOf(false) }
    var showImportPassphrase by remember { mutableStateOf(false) }

    val busy = backupState.working || backupState.pickerOutstanding
    val exportValid = remember(exportPassphrase) { isBackupPassphraseValid(exportPassphrase) }
    val importValid = remember(importPassphrase) { isBackupPassphraseValid(importPassphrase) }
    val exportMatches = exportPassphrase == exportConfirm
    val clearPassphrases = {
        exportPassphrase = ""
        exportConfirm = ""
        importPassphrase = ""
        showExportPassphrase = false
        showImportPassphrase = false
    }
    val closeDialog = {
        clearPassphrases()
        onReset()
        onDismiss()
    }
    val cancelOperation = {
        clearPassphrases()
        onCancel()
    }
    val savedPasswordsCount =
        bookmarkState.entries.count { it.rememberPasswords && (it.password.isNotEmpty() || it.channelPassword.isNotEmpty()) }

    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!busy) closeDialog() },
        title = { FeatureTitle(UiIcon.Archive, stringResource(R.string.bookmark_backup_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BookmarkBackupModeRow(
                    selected = mode,
                    enabled = !busy && backupState.status != BookmarkBackupStatus.PREVIEW_READY,
                    onSelect = {
                        mode = it
                        onReset()
                    },
                )
                BookmarkBackupStatusBanner(backupState)
                when (mode) {
                    BookmarkBackupMode.EXPORT -> {
                        Text(
                            stringResource(R.string.bookmark_backup_export_summary, bookmarkState.entries.size, savedPasswordsCount),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SettingsToggleRow(
                            title = stringResource(R.string.bookmark_backup_include_passwords),
                            checked = includePasswords,
                            onCheckedChange = { includePasswords = it },
                            enabled = !busy && bookmarkState.entries.isNotEmpty(),
                        )
                        Text(
                            stringResource(
                                if (includePasswords) {
                                    R.string.bookmark_backup_include_passwords_hint
                                } else {
                                    R.string.bookmark_backup_exclude_passwords_hint
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        BookmarkPassphraseField(
                            value = exportPassphrase,
                            onValueChange = { exportPassphrase = it },
                            label = stringResource(R.string.bookmark_backup_passphrase),
                            visible = showExportPassphrase,
                            onToggleVisibility = { showExportPassphrase = !showExportPassphrase },
                            enabled = !busy && bookmarkState.entries.isNotEmpty(),
                            error = passphraseError(exportPassphrase, exportValid),
                        )
                        BookmarkPassphraseField(
                            value = exportConfirm,
                            onValueChange = { exportConfirm = it },
                            label = stringResource(R.string.bookmark_backup_passphrase_confirm),
                            visible = showExportPassphrase,
                            onToggleVisibility = { showExportPassphrase = !showExportPassphrase },
                            enabled = !busy && bookmarkState.entries.isNotEmpty(),
                            error =
                                if (exportConfirm.isNotEmpty() && !exportMatches) {
                                    stringResource(R.string.bookmark_backup_passphrase_mismatch)
                                } else {
                                    null
                                },
                        )
                        Text(
                            stringResource(R.string.bookmark_backup_passphrase_rule),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BookmarkBackupMode.IMPORT -> {
                        val preview = backupState.preview
                        if (backupState.status == BookmarkBackupStatus.PREVIEW_READY && preview != null) {
                            BookmarkImportPreviewCard(preview)
                        } else {
                            Text(
                                stringResource(R.string.bookmark_backup_import_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            BookmarkPassphraseField(
                                value = importPassphrase,
                                onValueChange = { importPassphrase = it },
                                label = stringResource(R.string.bookmark_backup_passphrase),
                                visible = showImportPassphrase,
                                onToggleVisibility = { showImportPassphrase = !showImportPassphrase },
                                enabled = !busy,
                                error = passphraseError(importPassphrase, importValid),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                busy -> {
                    FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), cancelOperation)
                }
                mode == BookmarkBackupMode.EXPORT -> {
                    FeatureAction(
                        UiIcon.Archive,
                        stringResource(R.string.bookmark_backup_export_action),
                        onClick = {
                            val pass = exportPassphrase.toCharArray()
                            val conf = exportConfirm.toCharArray()
                            clearPassphrases()
                            onExport(includePasswords, pass, conf)
                        },
                        enabled = !bookmarkState.loading && bookmarkState.entries.isNotEmpty() && exportValid && exportMatches,
                        style = FeatureActionStyle.PRIMARY,
                    )
                }
                backupState.status == BookmarkBackupStatus.PREVIEW_READY && backupState.preview != null -> {
                    FeatureAction(
                        UiIcon.Check,
                        stringResource(R.string.bookmark_backup_import_confirm),
                        onClick = onConfirmImport,
                        style = FeatureActionStyle.PRIMARY,
                    )
                }
                else -> {
                    FeatureAction(
                        UiIcon.Download,
                        stringResource(R.string.bookmark_backup_import_action),
                        onClick = {
                            val pass = importPassphrase.toCharArray()
                            clearPassphrases()
                            onImport(pass)
                        },
                        enabled = importValid,
                        style = FeatureActionStyle.PRIMARY,
                    )
                }
            }
        },
        dismissButton = {
            if (backupState.status == BookmarkBackupStatus.PREVIEW_READY) {
                FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), cancelOperation)
            } else {
                FeatureAction(
                    UiIcon.Close,
                    stringResource(R.string.action_close),
                    onClick = closeDialog,
                    enabled = !busy,
                )
            }
        },
    )
}

private val BookmarkBackupStatus.isImport: Boolean
    get() =
        when (this) {
            BookmarkBackupStatus.SELECTING_IMPORT,
            BookmarkBackupStatus.READING_IMPORT,
            BookmarkBackupStatus.PREVIEW_READY,
            BookmarkBackupStatus.IMPORTING,
            BookmarkBackupStatus.IMPORTED,
            -> true
            else -> false
        }

@Composable
private fun passphraseError(
    value: String,
    valid: Boolean,
): String? = if (value.isNotEmpty() && !valid) stringResource(R.string.bookmark_backup_invalid_passphrase) else null

@Composable
private fun BookmarkBackupModeRow(
    selected: BookmarkBackupMode,
    enabled: Boolean,
    onSelect: (BookmarkBackupMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BookmarkBackupMode.entries.forEach { option ->
            val isSelected = option == selected
            val label =
                stringResource(
                    if (option == BookmarkBackupMode.EXPORT) R.string.bookmark_backup_tab_export else R.string.bookmark_backup_tab_import,
                )
            Surface(
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.medium,
                color = if (isSelected) colors.primaryContainer else colors.surface,
                contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) colors.primary else colors.outlineVariant),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = isSelected, enabled = enabled, role = Role.Tab) { onSelect(option) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun BookmarkPassphraseField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    enabled: Boolean,
    error: String?,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = {
            IconButton(onClick = onToggleVisibility, enabled = enabled) {
                AppIcon(
                    if (visible) UiIcon.EyeOff else UiIcon.Eye,
                    stringResource(if (visible) R.string.action_hide_password else R.string.action_show_password),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun BookmarkImportPreviewCard(preview: BookmarkImportPreview) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.bookmark_backup_preview_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(
                    R.string.bookmark_backup_preview_counts,
                    preview.incomingCount,
                    preview.addedCount,
                    preview.updatedCount,
                    preview.skippedCount,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (preview.incomingWithPasswordsCount > 0) {
                Text(
                    stringResource(R.string.bookmark_backup_preview_passwords, preview.incomingWithPasswordsCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (preview.addedCount > 0) {
                Text(
                    stringResource(R.string.bookmark_backup_preview_default_identity),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (preview.overflowCount > 0) {
                Text(
                    stringResource(R.string.bookmark_backup_preview_overflow, preview.overflowCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun BookmarkBackupStatusBanner(state: BookmarkBackupState) {
    val (message, isError) =
        when (state.status) {
            BookmarkBackupStatus.IDLE, BookmarkBackupStatus.PREVIEW_READY -> return
            BookmarkBackupStatus.PREPARING_EXPORT -> stringResource(R.string.bookmark_backup_preparing) to false
            BookmarkBackupStatus.SELECTING_EXPORT -> stringResource(R.string.bookmark_backup_choose_save) to false
            BookmarkBackupStatus.WRITING_EXPORT -> stringResource(R.string.bookmark_backup_writing) to false
            BookmarkBackupStatus.EXPORT_VERIFIED ->
                stringResource(R.string.bookmark_backup_export_verified, state.exportedCount ?: 0) to false
            BookmarkBackupStatus.EXPORT_UNVERIFIED -> stringResource(R.string.bookmark_backup_export_unverified) to true
            BookmarkBackupStatus.SELECTING_IMPORT -> stringResource(R.string.bookmark_backup_choose_open) to false
            BookmarkBackupStatus.READING_IMPORT -> stringResource(R.string.bookmark_backup_reading) to false
            BookmarkBackupStatus.IMPORTING -> stringResource(R.string.bookmark_backup_importing) to false
            BookmarkBackupStatus.IMPORTED -> {
                val summary = state.importedSummary
                if (summary != null) {
                    stringResource(
                        R.string.bookmark_backup_imported_summary,
                        summary.addedCount,
                        summary.updatedCount,
                        summary.skippedCount,
                    ) to false
                } else {
                    stringResource(R.string.bookmark_backup_imported) to false
                }
            }
            BookmarkBackupStatus.CANCELLED -> stringResource(R.string.bookmark_backup_cancelled) to false
            BookmarkBackupStatus.EMPTY_BOOKMARKS -> stringResource(R.string.bookmark_backup_empty) to true
            BookmarkBackupStatus.INVALID_PASSPHRASE -> stringResource(R.string.bookmark_backup_invalid_passphrase) to true
            BookmarkBackupStatus.PASSPHRASE_MISMATCH -> stringResource(R.string.bookmark_backup_passphrase_mismatch) to true
            BookmarkBackupStatus.WRONG_FILE_IDENTITY_BACKUP -> stringResource(R.string.bookmark_backup_wrong_file_identity) to true
            BookmarkBackupStatus.INVALID_FORMAT -> stringResource(R.string.bookmark_backup_invalid_format) to true
            BookmarkBackupStatus.UNSUPPORTED_VERSION -> stringResource(R.string.bookmark_backup_unsupported_version) to true
            BookmarkBackupStatus.AUTHENTICATION_FAILED -> stringResource(R.string.bookmark_backup_auth_failed) to true
            BookmarkBackupStatus.RESOURCE_LIMIT -> stringResource(R.string.bookmark_backup_too_large) to true
            BookmarkBackupStatus.PICKER_UNAVAILABLE -> stringResource(R.string.bookmark_backup_picker_unavailable) to true
            BookmarkBackupStatus.STORAGE_UNREADABLE -> stringResource(R.string.bookmark_backup_storage_unreadable) to true
            BookmarkBackupStatus.FAILED -> stringResource(R.string.bookmark_backup_failed) to true
        }
    FeatureNotice(if (isError) UiIcon.Info else UiIcon.Check, message, error = isError)
}
