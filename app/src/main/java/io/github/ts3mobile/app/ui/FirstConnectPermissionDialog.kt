package io.github.ts3mobile.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.ts3mobile.app.R

internal enum class SetupPermissionStep {
    MICROPHONE,
    BACKGROUND,
    OVERLAY,
}

internal data class FirstConnectPermissionStatus(
    val microphoneGranted: Boolean,
    val backgroundExempt: Boolean,
    val overlayGranted: Boolean,
) {
    val allGranted: Boolean
        get() = microphoneGranted && backgroundExempt && overlayGranted

    val nextPending: SetupPermissionStep?
        get() =
            when {
                !microphoneGranted -> SetupPermissionStep.MICROPHONE
                !backgroundExempt -> SetupPermissionStep.BACKGROUND
                !overlayGranted -> SetupPermissionStep.OVERLAY
                else -> null
            }
}

internal object FirstConnectPermissionPrefs {
    private const val PREFS_NAME = "first_connect_permissions"
    private const val KEY_COMPLETED = "completed"

    fun isCompleted(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_COMPLETED, false)

    fun markCompleted(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_COMPLETED, true)
            .apply()
    }

    fun shouldShow(
        completed: Boolean,
        status: FirstConnectPermissionStatus,
    ): Boolean = !completed && !status.allGranted

    fun readStatus(
        context: Context,
        backgroundExemptOverride: Boolean? = null,
    ): FirstConnectPermissionStatus {
        val mic =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        val background =
            backgroundExemptOverride
                ?: context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
                ?: false
        val overlay = Settings.canDrawOverlays(context)
        return FirstConnectPermissionStatus(
            microphoneGranted = mic,
            backgroundExempt = background,
            overlayGranted = overlay,
        )
    }
}

@Composable
internal fun FirstConnectPermissionDialog(
    status: FirstConnectPermissionStatus,
    onRequestMicrophone: () -> Unit,
    onOpenBackgroundSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val nextStep = status.nextPending
    val primaryAction: () -> Unit =
        when (nextStep) {
            SetupPermissionStep.MICROPHONE -> onRequestMicrophone
            SetupPermissionStep.BACKGROUND -> onOpenBackgroundSettings
            SetupPermissionStep.OVERLAY -> onOpenOverlaySettings
            null -> onDismiss
        }
    val primaryLabel =
        when (nextStep) {
            SetupPermissionStep.MICROPHONE -> R.string.first_connect_perm_next_mic
            SetupPermissionStep.BACKGROUND -> R.string.first_connect_perm_next_background
            SetupPermissionStep.OVERLAY -> R.string.first_connect_perm_next_overlay
            null -> R.string.first_connect_perm_done
        }

    InputDialog(
        scrollable = false,
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.Shield, stringResource(R.string.first_connect_perm_title)) },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text =
                        stringResource(
                            if (status.allGranted) {
                                R.string.first_connect_perm_all_ready
                            } else {
                                R.string.first_connect_perm_subtitle
                            },
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PermissionGuideRow(
                    icon = UiIcon.Mic,
                    title = stringResource(R.string.first_connect_perm_mic_title),
                    summary = stringResource(R.string.first_connect_perm_mic_summary),
                    granted = status.microphoneGranted,
                    actionLabel = stringResource(R.string.first_connect_perm_action_grant),
                    onAction = onRequestMicrophone,
                    actionTag = "first_connect_perm_mic",
                )
                PermissionGuideRow(
                    icon = UiIcon.Battery,
                    title = stringResource(R.string.first_connect_perm_bg_title),
                    summary = stringResource(R.string.first_connect_perm_bg_summary),
                    granted = status.backgroundExempt,
                    actionLabel = stringResource(R.string.first_connect_perm_action_settings),
                    onAction = onOpenBackgroundSettings,
                    actionTag = "first_connect_perm_bg",
                    secondaryActionLabel =
                        if (status.backgroundExempt) null else stringResource(R.string.background_open_app_settings),
                    onSecondaryAction = if (status.backgroundExempt) null else onOpenAppSettings,
                )
                PermissionGuideRow(
                    icon = UiIcon.FloatingPtt,
                    title = stringResource(R.string.first_connect_perm_overlay_title),
                    summary = stringResource(R.string.first_connect_perm_overlay_summary),
                    granted = status.overlayGranted,
                    actionLabel = stringResource(R.string.first_connect_perm_action_settings),
                    onAction = onOpenOverlaySettings,
                    actionTag = "first_connect_perm_overlay",
                )
            }
        },
        dismissButton = {
            if (!status.allGranted) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.testTag("first_connect_listen_first")) {
                    Text(stringResource(R.string.first_connect_perm_later))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = primaryAction,
                modifier = Modifier.testTag("first_connect_perm_primary"),
            ) {
                Text(stringResource(primaryLabel))
            }
        },
    )
}

@Composable
private fun PermissionGuideRow(
    icon: UiIcon,
    title: String,
    summary: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    actionTag: String,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (granted) colors.surfaceContainerLow else colors.surfaceContainer,
        border = BorderStroke(1.dp, if (granted) colors.outlineVariant.copy(alpha = 0.6f) else colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(
                    icon = if (granted) UiIcon.Check else icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (granted) colors.primary else colors.onSurfaceVariant,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (granted) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.primaryContainer,
                        contentColor = colors.primary,
                    ) {
                        Text(
                            text = stringResource(R.string.first_connect_perm_ready_badge),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else {
                    FilledTonalButton(
                        onClick = onAction,
                        modifier = Modifier.testTag(actionTag),
                    ) {
                        Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(secondaryActionLabel, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
