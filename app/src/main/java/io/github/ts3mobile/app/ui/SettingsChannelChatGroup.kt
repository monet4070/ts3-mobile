package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.ChatImagePreviewMode
import io.github.ts3mobile.app.settings.ChatImagePreviewPreferences
import io.github.ts3mobile.app.settings.ModerationPreferences

@Composable
internal fun SettingsChannelChatGroup(
    chatHistoryEnabled: Boolean,
    onOpenChatHistory: () -> Unit,
    searchTarget: Int? = null,
) {
    val context = LocalContext.current
    val focus = LocalGuideFocus.current
    val interactive = focus == null
    var moderationEnabled by remember { mutableStateOf(ModerationPreferences.isEnabled(context)) }
    var imagePreviewMode by remember { mutableStateOf(ChatImagePreviewPreferences.read(context)) }
    var showModerationInfo by remember { mutableStateOf(false) }
    var showImagePreviewDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(
            stringResource(R.string.settings_channel_and_chat),
            Modifier.padding(start = 4.dp).semantics { heading() },
        )
        Panel(Modifier.fillMaxWidth()) {
            Box(Modifier.searchTarget(searchTarget == R.string.moderation_settings_title)) {
                ModerationInlineToggleRow(
                    checked = moderationEnabled,
                    enabled = interactive,
                    onCheckedChange = {
                        moderationEnabled = it
                        ModerationPreferences.setEnabled(context, it)
                    },
                    onShowInfo = { showModerationInfo = true },
                )
            }
            HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.searchTarget(searchTarget == R.string.chat_image_preview_short_title)) {
                SettingsActionRow(
                    SettingsAction(
                        title = R.string.chat_image_preview_short_title,
                        icon = UiIcon.Image,
                        valueText = stringResource(imagePreviewMode.shortLabelRes()),
                        onClick = if (interactive) ({ showImagePreviewDialog = true }) else null,
                    ),
                )
            }
            HorizontalDivider(Modifier.padding(start = 60.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SettingsActionRow(
                SettingsAction(
                    title = R.string.chat_history_title,
                    icon = UiIcon.History,
                    valueText = stringResource(if (chatHistoryEnabled) R.string.settings_value_on else R.string.settings_value_off),
                    guideTarget = GuideAnchor.SETTINGS_HISTORY,
                    onClick = onOpenChatHistory,
                ),
            )
        }
    }

    if (showModerationInfo) {
        InputDialog(
            onDismissRequest = { showModerationInfo = false },
            title = { FeatureTitle(UiIcon.Shield, stringResource(R.string.moderation_settings_title)) },
            text = {
                Text(
                    stringResource(R.string.moderation_settings_info),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                FeatureAction(UiIcon.Check, stringResource(R.string.settings_info_close), { showModerationInfo = false })
            },
        )
    }

    if (showImagePreviewDialog) {
        ChatImagePreviewPickerDialog(
            selected = imagePreviewMode,
            onSelect = { chosen ->
                imagePreviewMode = chosen
                ChatImagePreviewPreferences.write(context, chosen)
                showImagePreviewDialog = false
            },
            onDismiss = { showImagePreviewDialog = false },
        )
    }
}

@Composable
private fun ModerationInlineToggleRow(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onShowInfo: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.5f
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconTile(UiIcon.Shield, accented = enabled)
        Row(
            Modifier.weight(1f).heightIn(min = 42.dp).toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.moderation_settings_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            )
        }
        IconButton(onClick = onShowInfo, enabled = enabled, modifier = Modifier.size(40.dp)) {
            AppIcon(
                UiIcon.Info,
                stringResource(R.string.settings_info_action),
                Modifier.size(18.dp),
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun ChatImagePreviewPickerDialog(
    selected: ChatImagePreviewMode,
    onSelect: (ChatImagePreviewMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val options =
        listOf(
            ChatImagePreviewMode.ALWAYS to R.string.chat_image_preview_mode_always,
            ChatImagePreviewMode.WIFI_ONLY to R.string.chat_image_preview_mode_wifi,
            ChatImagePreviewMode.MANUAL to R.string.chat_image_preview_mode_manual,
        )
    InputDialog(
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.Image, stringResource(R.string.chat_image_preview_short_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    options.forEach { (option, titleRes) ->
                        SettingsOptionCard(
                            title = stringResource(titleRes),
                            selected = selected == option,
                            onSelect = { onSelect(option) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.chat_image_preview_settings_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onDismiss) },
    )
}

private fun ChatImagePreviewMode.shortLabelRes(): Int =
    when (this) {
        ChatImagePreviewMode.ALWAYS -> R.string.chat_image_preview_value_always
        ChatImagePreviewMode.WIFI_ONLY -> R.string.chat_image_preview_value_wifi
        ChatImagePreviewMode.MANUAL -> R.string.chat_image_preview_value_manual
    }
