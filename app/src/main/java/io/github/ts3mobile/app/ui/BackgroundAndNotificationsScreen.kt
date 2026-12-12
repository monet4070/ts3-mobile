package io.github.ts3mobile.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.BackgroundRuntimeState

/**
 * Unified Background Keep-Alive & Notifications health page.
 * Leads with a clear conclusion card and semantic action rows, folding low-level OS readouts.
 */
@Composable
internal fun BackgroundAndNotificationsScreen(
    background: BackgroundRuntimeState,
    snackbar: SnackbarHostState,
    onKeepCpuAwakeChanged: (Boolean) -> Unit,
    onBatterySettings: () -> Unit,
    onAppSettings: () -> Unit,
    onOpenPrivateMessageChannel: () -> Unit,
    onBack: () -> Unit,
    searchTarget: Int? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationStatus by remember { mutableStateOf(context.readNotificationChannelStatus()) }
    var showTechDetails by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    notificationStatus = context.readNotificationChannelStatus()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val batteryNeedsAttention = !background.batteryOptimizationExempt
    val notifNeedsAttention = !notificationStatus.appEnabled || notificationStatus.disabledCount > 0
    val issueCount = (if (batteryNeedsAttention) 1 else 0) + (if (notifNeedsAttention) 1 else 0)

    SettingsPage(R.string.background_and_notifications_title, onBack, snackbar) {
        HealthConclusionCard(issueCount = issueCount)

        SettingsSection(
            title = stringResource(R.string.background_keep_alive_section),
            icon = UiIcon.Battery,
            infoTitle = stringResource(R.string.background_vendor_info_title),
            infoBody = stringResource(R.string.background_vendor_note),
        ) {
            Box(Modifier.searchTarget(searchTarget == R.string.background_battery_exempt)) {
                HealthActionRow(
                    title = stringResource(R.string.background_battery_exempt),
                    detail = stringResource(R.string.background_battery_exempt_detail),
                    ready = background.batteryOptimizationExempt,
                    readyText = stringResource(R.string.settings_badge_ready),
                    actionText = stringResource(R.string.first_connect_perm_action_settings),
                    onClick = onBatterySettings,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            HealthActionRow(
                title = stringResource(R.string.background_open_app_settings),
                detail = stringResource(R.string.background_app_settings_detail),
                ready = null,
                readyText = "",
                actionText = stringResource(R.string.notifications_open_system),
                onClick = onAppSettings,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.searchTarget(searchTarget == R.string.background_keep_cpu_awake)) {
                SettingsToggleRow(
                    title = stringResource(R.string.background_keep_cpu_awake),
                    checked = background.keepCpuAwake,
                    onCheckedChange = onKeepCpuAwakeChanged,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { showTechDetails = !showTechDetails }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.background_tech_details_toggle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(if (showTechDetails) R.string.audio_device_hide_details else R.string.audio_device_show_details),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (showTechDetails) {
                SettingsReadout(
                    stringResource(R.string.background_power_save),
                    stringResource(if (background.powerSaveMode) R.string.background_active_warning else R.string.background_normal),
                )
                SettingsReadout(
                    stringResource(R.string.background_device_idle),
                    stringResource(if (background.deviceIdle) R.string.background_active_warning else R.string.background_normal),
                )
                SettingsReadout(
                    stringResource(R.string.background_cpu_lock),
                    stringResource(if (background.cpuLockHeld) R.string.background_yes else R.string.background_no),
                )
                Text(
                    stringResource(R.string.background_cpu_lock_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Box(Modifier.searchTarget(searchTarget == R.string.private_message_notification_settings)) {
            NotificationChannelsSection(notificationStatus, onOpenPrivateMessageChannel)
        }
    }
}

@Composable
private fun HealthConclusionCard(issueCount: Int) {
    val colors = MaterialTheme.colorScheme
    val allReady = issueCount == 0
    val container = if (allReady) colors.secondaryContainer else colors.tertiaryContainer
    val content = if (allReady) colors.onSecondaryContainer else colors.onTertiaryContainer
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = container, contentColor = content) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(if (allReady) UiIcon.Check else UiIcon.Info, null, Modifier.size(20.dp), tint = content)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (allReady) {
                        stringResource(R.string.health_all_ready_title)
                    } else {
                        pluralStringResource(R.plurals.health_issues_title, issueCount, issueCount)
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (!allReady) {
                    Text(
                        stringResource(R.string.health_issues_body),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun HealthActionRow(
    title: String,
    detail: String,
    ready: Boolean?,
    readyText: String,
    actionText: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        when (ready) {
            true -> SettingsStatusBadge(readyText, SettingsBadgeTone.OK)
            false -> SettingsStatusBadge(actionText, SettingsBadgeTone.WARNING)
            null -> AppIcon(UiIcon.ExternalLink, actionText, Modifier.size(16.dp), colors.onSurfaceVariant)
        }
    }
}
