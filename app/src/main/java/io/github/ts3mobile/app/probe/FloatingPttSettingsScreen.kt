package io.github.ts3mobile.app.probe

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.CapsuleSlider
import io.github.ts3mobile.app.ui.GuideAnchor
import io.github.ts3mobile.app.ui.QuickTilePinSection
import io.github.ts3mobile.app.ui.SettingsAction
import io.github.ts3mobile.app.ui.SettingsActionGroup
import io.github.ts3mobile.app.ui.SettingsBadgeTone
import io.github.ts3mobile.app.ui.SettingsScaffold
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.SettingsSegmentedChoice
import io.github.ts3mobile.app.ui.SettingsSegmentedOption
import io.github.ts3mobile.app.ui.SettingsToggleRow
import io.github.ts3mobile.app.ui.UiIcon
import io.github.ts3mobile.app.ui.guideAnchor
import kotlin.math.roundToInt

@Composable
internal fun FloatingPttSettingsScreen(
    overlayAllowed: Boolean,
    channelReady: Boolean,
    onBack: () -> Unit,
    onPermissionSettings: () -> Unit,
    onShow: () -> Unit,
    autoShow: Boolean,
    onAutoShowChanged: (Boolean) -> Unit,
    style: FloatingPttStyle,
    onStyleChanged: (FloatingPttStyle) -> Unit,
    notificationBlock: FloatingPttNotificationBlock?,
    onNotificationSettings: (FloatingPttNotificationBlock) -> Unit,
    edgeSnap: Boolean = true,
    onEdgeSnapChanged: (Boolean) -> Unit = {},
    idleOpacityPercent: Int = FLOATING_PTT_DEFAULT_OPACITY,
    onIdleOpacityChanged: (Int) -> Unit = {},
    micPermissionGranted: Boolean = true,
    onOpenAppSettings: () -> Unit = {},
    isCapturing: Boolean = false,
    channelPaused: Boolean = false,
) {
    val clampedOpacity = idleOpacityPercent.coerceIn(FLOATING_PTT_MIN_OPACITY, FLOATING_PTT_MAX_OPACITY)
    val needsPermissionAttention = !overlayAllowed || !micPermissionGranted || notificationBlock != null
    val permissionActions =
        buildList {
            add(
                SettingsAction(
                    title = R.string.ptt_overlay_permission,
                    icon = UiIcon.Shield,
                    detail = if (overlayAllowed) R.string.ptt_overlay_allowed else R.string.ptt_overlay_needed,
                    badgeText =
                        if (overlayAllowed) {
                            stringResource(R.string.settings_badge_ready)
                        } else {
                            stringResource(R.string.settings_badge_needs_permission)
                        },
                    badgeTone = if (overlayAllowed) SettingsBadgeTone.OK else SettingsBadgeTone.WARNING,
                    external = true,
                    onClick = onPermissionSettings,
                ),
            )
            if (!micPermissionGranted) {
                add(
                    SettingsAction(
                        title = R.string.ptt_mic_permission_title,
                        icon = UiIcon.Mic,
                        detail = R.string.ptt_mic_permission_needed,
                        badgeText = stringResource(R.string.settings_badge_needs_permission),
                        badgeTone = SettingsBadgeTone.WARNING,
                        external = true,
                        onClick = onOpenAppSettings,
                    ),
                )
            }
            if (notificationBlock != null) {
                add(
                    SettingsAction(
                        title = R.string.ptt_open_notification_settings,
                        icon = UiIcon.Settings,
                        detail =
                            when (notificationBlock) {
                                FloatingPttNotificationBlock.App -> R.string.ptt_app_notifications_blocked
                                is FloatingPttNotificationBlock.Channel -> R.string.ptt_connection_notifications_blocked
                            },
                        badgeText = stringResource(R.string.settings_badge_blocked),
                        badgeTone = SettingsBadgeTone.ERROR,
                        external = true,
                        onClick = { onNotificationSettings(notificationBlock) },
                    ),
                )
            }
        }

    BackHandler(onBack = onBack)
    SettingsScaffold(R.string.settings_floating_ptt, onBack) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                // Keep live preview pinned above the scrolling controls so opacity and style edits stay visible.
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FloatingPttLivePreviewCard(
                        style = style,
                        edgeSnap = edgeSnap,
                        idleOpacityPercent = clampedOpacity,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (needsPermissionAttention) {
                        SettingsActionGroup(permissionActions, R.string.ptt_settings_permissions)
                    }
                    SettingsSection(stringResource(R.string.ptt_style_title), UiIcon.FloatingPtt) {
                        SettingsSegmentedChoice(
                            options =
                                FloatingPttStyle.entries.map { candidate ->
                                    val title =
                                        if (candidate == FloatingPttStyle.STANDARD) {
                                            R.string.ptt_standard_style
                                        } else {
                                            R.string.ptt_minimal_style
                                        }
                                    SettingsSegmentedOption(
                                        label = stringResource(title),
                                        selected = style == candidate,
                                        onSelect = { onStyleChanged(candidate) },
                                    )
                                },
                        )
                    }
                    SettingsSection(
                        stringResource(R.string.ptt_settings_display),
                        UiIcon.FloatingPtt,
                        infoTitle = stringResource(R.string.ptt_settings_display),
                        infoBody = stringResource(R.string.ptt_display_info_body),
                    ) {
                        SettingsToggleRow(
                            title = stringResource(R.string.ptt_auto_show),
                            checked = autoShow,
                            onCheckedChange = onAutoShowChanged,
                            detail =
                                if (!overlayAllowed) {
                                    stringResource(R.string.ptt_auto_show_needs_permission_summary)
                                } else {
                                    null
                                },
                            modifier = Modifier.guideAnchor(GuideAnchor.PTT_AUTOSHOW),
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsToggleRow(
                            stringResource(R.string.ptt_edge_snap_title),
                            edgeSnap,
                            onEdgeSnapChanged,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(stringResource(R.string.ptt_idle_opacity_title), style = MaterialTheme.typography.titleSmall)
                                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                                    Text(
                                        stringResource(R.string.ptt_idle_opacity_value, clampedOpacity),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                            CapsuleSlider(
                                value = clampedOpacity.toFloat(),
                                onValueChange = { onIdleOpacityChanged(it.roundToInt()) },
                                valueRange = FLOATING_PTT_MIN_OPACITY.toFloat()..FLOATING_PTT_MAX_OPACITY.toFloat(),
                            )
                        }
                    }
                    SettingsSection(stringResource(R.string.ptt_current_session), UiIcon.Channel) {
                        val blocked = !overlayAllowed || notificationBlock != null || isCapturing
                        Text(
                            stringResource(
                                when {
                                    !overlayAllowed -> R.string.ptt_show_reason_permission
                                    notificationBlock != null -> R.string.ptt_show_reason_notifications
                                    isCapturing -> R.string.ptt_show_reason_capturing
                                    channelPaused -> R.string.voice_channel_paused
                                    !channelReady -> R.string.ptt_session_disconnected
                                    else -> R.string.ptt_session_ready
                                },
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color =
                                if (blocked) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                        )
                        Button(
                            onShow,
                            Modifier.fillMaxWidth().guideAnchor(GuideAnchor.PTT_SHOW),
                            enabled = channelReady && !blocked,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppIcon(UiIcon.FloatingPtt, null, Modifier.size(18.dp))
                                Text(stringResource(R.string.notification_show_floating_ptt))
                            }
                        }
                    }
                    QuickTilePinSection()
                    if (!needsPermissionAttention) {
                        SettingsActionGroup(permissionActions, R.string.ptt_settings_permissions)
                    }
                }
            }
        }
    }
}
