package io.github.ts3mobile.app.identity

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.identity.backup.isBackupPassphraseValid
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.GuideAnchor
import io.github.ts3mobile.app.ui.SettingsPage
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.UiIcon
import io.github.ts3mobile.app.ui.connectionFieldColors
import io.github.ts3mobile.app.ui.guideAnchor
import io.github.ts3mobile.protocol.Ts3IdentitySummary
import kotlinx.coroutines.launch

@Composable
internal fun IdentityManagementScreen(
    state: IdentityExportState,
    useState: IdentityUseState,
    onExport: (CharArray, CharArray) -> Unit,
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    restoreActive: Boolean = false,
    securityContent: (@Composable () -> Unit)? = null,
    restoreContent: (@Composable () -> Unit)? = null,
    profilesContent: (@Composable ((String) -> Unit) -> Unit)? = null,
    onDisconnect: (() -> Unit)? = null,
) {
    var creatingBackup by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val copiedLabel = stringResource(R.string.identity_uid_copied)
    val idle = !state.working && !state.pickerOutstanding && !restoreActive
    val canExport =
        idle && useState == IdentityUseState.IDLE &&
            state.status != IdentityExportStatus.IDENTITY_UNAVAILABLE &&
            state.snapshot?.active != null && !state.snapshot.unreadable

    val copyUid: (String) -> Unit = { uid ->
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("TeamSpeak UID", uid))
        scope.launch { snackbar.showSnackbar(copiedLabel) }
    }

    SettingsPage(R.string.identity_title, onBack = onClose, snackbar = snackbar) {
        if (useState == IdentityUseState.CONNECTION) {
            IdentityConnectedBanner(onDisconnect)
        }
        CurrentIdentitySection(
            snapshot = state.snapshot,
            idle = idle,
            onRefresh = onRefresh,
            onCopyUid = copyUid,
        )
        securityContent?.invoke()
        SettingsSection(
            stringResource(R.string.identity_operations),
            UiIcon.Lock,
            Modifier.guideAnchor(GuideAnchor.IDENTITY_OPERATIONS),
        ) {
            Text(
                stringResource(R.string.identity_backup_primary_only_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (useState == IdentityUseState.CONNECTION) {
                IdentityStatusLine(R.string.identity_disconnect_first, UiIcon.Info)
            }
            Button(onClick = { creatingBackup = true }, enabled = canExport, modifier = Modifier.fillMaxWidth()) {
                IdentityActionLabel(UiIcon.Download, R.string.identity_export)
            }
            val loading = state.status == IdentityExportStatus.LOADING
            if (!loading && state.status != IdentityExportStatus.READY) {
                val verified = state.status == IdentityExportStatus.VERIFIED
                IdentityStatusLine(state.status.label(), if (verified) UiIcon.Check else UiIcon.Info)
            }
            if (!loading && (state.working || state.pickerOutstanding)) {
                OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
            }
            restoreContent?.invoke()
        }
        profilesContent?.invoke(copyUid)
    }
    if (creatingBackup) {
        CreateBackupDialog(canExport, onDismiss = { creatingBackup = false }, onExport = { secret, repeated ->
            creatingBackup = false
            onExport(secret, repeated)
        })
    }
}

@Composable
private fun IdentityConnectedBanner(onDisconnect: (() -> Unit)?) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IdentityStatusLine(R.string.identity_disconnect_to_modify, UiIcon.Info)
            if (onDisconnect != null) {
                OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_disconnect))
                }
            }
        }
    }
}

@Composable
private fun CreateBackupDialog(
    enabled: Boolean,
    onDismiss: () -> Unit,
    onExport: (CharArray, CharArray) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val passwordValid = isBackupPassphraseValid(password)
    val passwordsMatch = password.isNotEmpty() && password == confirmation
    val title = stringResource(R.string.identity_new_backup_password)
    val passwordLabel = stringResource(R.string.identity_password)
    val confirmationLabel = stringResource(R.string.identity_password_confirm)
    val saveLabel = stringResource(R.string.identity_choose_backup_location)
    val cancelLabel = stringResource(R.string.action_cancel)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackupPasswordField(
                    value = password,
                    label = passwordLabel,
                    enabled = enabled,
                    isError = password.isNotEmpty() && !passwordValid,
                    onValue = { password = it },
                )
                if (password.isNotEmpty() && !passwordValid) {
                    Text(
                        stringResource(R.string.identity_invalid_password),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                BackupPasswordField(
                    value = confirmation,
                    label = confirmationLabel,
                    enabled = enabled,
                    isError = confirmation.isNotEmpty() && !passwordsMatch,
                    onValue = { confirmation = it },
                )
                if (confirmation.isNotEmpty() && !passwordsMatch) {
                    Text(
                        stringResource(R.string.identity_password_mismatch),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val secret = password.toCharArray()
                    val repeated = confirmation.toCharArray()
                    password = ""
                    confirmation = ""
                    onExport(secret, repeated)
                },
                enabled = enabled && passwordValid && passwordsMatch,
            ) { Text(saveLabel) }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text(cancelLabel) } },
    )
}

@Composable
private fun CurrentIdentitySection(
    snapshot: IdentitySnapshot?,
    idle: Boolean,
    onRefresh: () -> Unit,
    onCopyUid: (String) -> Unit,
) {
    val summary = snapshot?.active
    SettingsSection(stringResource(R.string.identity_current), UiIcon.Shield) {
        when {
            snapshot == null && !idle -> IdentityStatusLine(R.string.identity_loading, UiIcon.Info)
            snapshot == null || snapshot.unreadable -> {
                IdentityStatusLine(R.string.identity_unreadable, UiIcon.Info, error = true)
                OutlinedButton(onClick = onRefresh, enabled = idle) { IdentityActionLabel(UiIcon.Refresh, R.string.identity_refresh) }
            }
            summary != null -> {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.identity_uid, summary.uid),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                IconButton(onClick = { onCopyUid(summary.uid) }, modifier = Modifier.size(40.dp)) {
                                    AppIcon(
                                        UiIcon.Copy,
                                        stringResource(R.string.identity_copy_uid),
                                        Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                stringResource(R.string.identity_security, summary.keyOffset, summary.securityLevel),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }
            else -> Text(stringResource(R.string.identity_empty), style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
internal fun IdentitySummaryView(summary: Ts3IdentitySummary) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.identity_uid, summary.uid),
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            stringResource(R.string.identity_security, summary.keyOffset, summary.securityLevel),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun IdentityActionLabel(
    icon: UiIcon,
    label: Int,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppIcon(icon, null, Modifier.size(16.dp))
        Text(stringResource(label))
    }
}

@Composable
internal fun IdentityStatusLine(
    label: Int,
    icon: UiIcon,
    error: Boolean = false,
) {
    val tint = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppIcon(icon, null, Modifier.size(16.dp), tint)
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall, color = tint)
    }
}

@Composable
internal fun BackupPasswordField(
    value: String,
    label: String,
    enabled: Boolean,
    isError: Boolean = false,
    onValue: (String) -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 2_048) onValue(it) },
        label = { Text(label) },
        enabled = enabled,
        isError = isError,
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
                AppIcon(
                    if (visible) UiIcon.EyeOff else UiIcon.Eye,
                    stringResource(if (visible) R.string.action_hide_password else R.string.action_show_password),
                    Modifier.size(18.dp),
                )
            }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        colors = connectionFieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun IdentityExportStatus.label(): Int =
    when (this) {
        IdentityExportStatus.READY -> R.string.identity_ready
        IdentityExportStatus.LOADING -> R.string.identity_loading
        IdentityExportStatus.PREPARING -> R.string.identity_preparing
        IdentityExportStatus.SELECTING -> R.string.identity_selecting
        IdentityExportStatus.WRITING -> R.string.identity_writing
        IdentityExportStatus.VERIFIED -> R.string.identity_verified
        IdentityExportStatus.UNVERIFIED -> R.string.identity_unverified
        IdentityExportStatus.CANCELLED -> R.string.identity_cancelled
        IdentityExportStatus.PICKER_UNAVAILABLE -> R.string.identity_picker_unavailable
        IdentityExportStatus.INVALID_PASSWORD -> R.string.identity_invalid_password
        IdentityExportStatus.PASSWORD_MISMATCH -> R.string.identity_password_mismatch
        IdentityExportStatus.CONNECTION_BUSY -> R.string.identity_disconnect_first
        IdentityExportStatus.IDENTITY_UNAVAILABLE -> R.string.identity_unreadable
        IdentityExportStatus.FAILED -> R.string.identity_failed
    }
