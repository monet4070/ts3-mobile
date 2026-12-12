package io.github.ts3mobile.app.identity

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.UiIcon

@Composable
internal fun IdentityProfilesSection(
    state: IdentityProfilesState,
    useState: IdentityUseState,
    otherBusy: Boolean,
    onCreate: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onCopyUid: (String) -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<IdentityProfileSummary?>(null) }
    var deleting by remember { mutableStateOf<IdentityProfileSummary?>(null) }
    val canEdit = useState == IdentityUseState.IDLE && !otherBusy && !state.busy && !state.loading && !state.unreadable

    SettingsSection(
        stringResource(R.string.identity_profiles_title),
        UiIcon.Users,
        infoTitle = stringResource(R.string.identity_profiles_title),
        infoBody = stringResource(R.string.identity_profiles_info),
    ) {
        Text(
            stringResource(R.string.identity_profiles_scope_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.unreadable) {
            Text(
                stringResource(R.string.identity_profiles_unreadable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (state.entries.isEmpty()) {
            Text(
                stringResource(R.string.identity_profiles_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.entries.forEach { profile ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                profile.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                stringResource(R.string.identity_profile_meta, profile.securityLevel, profile.uid),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onCopyUid(profile.uid) }, modifier = Modifier.size(36.dp)) {
                            AppIcon(UiIcon.Copy, stringResource(R.string.identity_copy_uid), Modifier.size(16.dp))
                        }
                        IconButton(onClick = { renaming = profile }, enabled = canEdit, modifier = Modifier.size(36.dp)) {
                            AppIcon(UiIcon.Settings, stringResource(R.string.identity_profile_rename), Modifier.size(16.dp))
                        }
                        IconButton(onClick = { deleting = profile }, enabled = canEdit, modifier = Modifier.size(36.dp)) {
                            AppIcon(
                                UiIcon.Trash,
                                stringResource(R.string.identity_profile_delete),
                                Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
        if (!state.unreadable) {
            state.lastFailure?.let { failure ->
                val message =
                    when (failure) {
                        IdentityFailure.BUSY -> R.string.identity_profiles_busy
                        IdentityFailure.PROFILE_LIMIT_REACHED -> R.string.identity_profiles_limit
                        IdentityFailure.INVALID_MATERIAL -> R.string.identity_profiles_invalid_name
                        IdentityFailure.EMPTY -> R.string.identity_profiles_missing
                        else -> R.string.identity_store_failed
                    }
                Text(stringResource(message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        OutlinedButton(
            onClick = { creating = true },
            enabled = canEdit && state.entries.size < IdentityProfileStore.MAX_EXTRA_PROFILES,
            modifier = Modifier.fillMaxWidth(),
        ) {
            IdentityActionLabel(UiIcon.Add, R.string.identity_profiles_add)
        }
    }

    if (creating) {
        ProfileNameDialog(
            titleRes = R.string.identity_profiles_add,
            initialName = "",
            onConfirm = { name ->
                creating = false
                onCreate(name)
            },
            onDismiss = { creating = false },
        )
    }

    renaming?.let { profile ->
        ProfileNameDialog(
            titleRes = R.string.identity_profile_rename,
            initialName = profile.name,
            onConfirm = { name ->
                renaming = null
                onRename(profile.id, name)
            },
            onDismiss = { renaming = null },
        )
    }

    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.identity_profile_delete_title)) },
            text = { Text(stringResource(R.string.identity_profile_delete_hint, profile.name)) },
            confirmButton = {
                Button(
                    onClick = {
                        deleting = null
                        onDelete(profile.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.identity_profile_delete)) }
            },
            dismissButton = { OutlinedButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun ProfileNameDialog(
    titleRes: Int,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val valid = IdentityProfileStore.normalizeName(name) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= IdentityProfileStore.MAX_NAME_LENGTH) name = it },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.identity_profile_name_label)) },
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(name) }, enabled = valid) {
                Text(stringResource(R.string.bookmark_save))
            }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
