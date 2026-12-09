package io.github.ts3mobile.app.probe

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.GuideAnchor
import io.github.ts3mobile.app.ui.SettingsAction
import io.github.ts3mobile.app.ui.SettingsActionGroup
import io.github.ts3mobile.app.ui.SettingsBadgeTone
import io.github.ts3mobile.app.ui.SettingsOptionCard
import io.github.ts3mobile.app.ui.SettingsScaffold
import io.github.ts3mobile.app.ui.SettingsSection
import io.github.ts3mobile.app.ui.SettingsToggleRow
import io.github.ts3mobile.app.ui.SpeakingWaveIcon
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
) {
    val clampedOpacity = idleOpacityPercent.coerceIn(FLOATING_PTT_MIN_OPACITY, FLOATING_PTT_MAX_OPACITY)
    val needsPermissionAttention = !overlayAllowed || notificationBlock != null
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
                        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FloatingPttStyle.entries.forEach { candidate ->
                                val title =
                                    if (candidate == FloatingPttStyle.STANDARD) {
                                        R.string.ptt_standard_style
                                    } else {
                                        R.string.ptt_minimal_style
                                    }
                                val summary =
                                    if (candidate == FloatingPttStyle.STANDARD) {
                                        R.string.ptt_standard_style_summary
                                    } else {
                                        R.string.ptt_minimal_style_summary
                                    }
                                SettingsOptionCard(
                                    title = stringResource(title),
                                    summary = stringResource(summary),
                                    selected = style == candidate,
                                    onSelect = { onStyleChanged(candidate) },
                                )
                            }
                        }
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
                                stringResource(
                                    if (overlayAllowed) {
                                        R.string.ptt_auto_show_summary
                                    } else {
                                        R.string.ptt_auto_show_needs_permission_summary
                                    },
                                ),
                            modifier = Modifier.guideAnchor(GuideAnchor.PTT_AUTOSHOW),
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingsToggleRow(
                            stringResource(R.string.ptt_edge_snap_title),
                            edgeSnap,
                            onEdgeSnapChanged,
                            detail = stringResource(R.string.ptt_edge_snap_summary),
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(stringResource(R.string.ptt_idle_opacity_title), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(R.string.ptt_idle_opacity_value, clampedOpacity),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = clampedOpacity.toFloat(),
                                onValueChange = { onIdleOpacityChanged(it.roundToInt()) },
                                valueRange = FLOATING_PTT_MIN_OPACITY.toFloat()..FLOATING_PTT_MAX_OPACITY.toFloat(),
                            )
                        }
                    }
                    SettingsSection(stringResource(R.string.ptt_current_session), UiIcon.Channel) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                stringResource(
                                    when {
                                        !overlayAllowed -> R.string.ptt_show_reason_permission
                                        !channelReady -> R.string.ptt_session_disconnected
                                        else -> R.string.ptt_session_ready
                                    },
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                color =
                                    if (!overlayAllowed) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                            )
                            Text(
                                stringResource(R.string.ptt_settings_behavior),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(
                            onShow,
                            Modifier.fillMaxWidth().guideAnchor(GuideAnchor.PTT_SHOW),
                            enabled = channelReady && overlayAllowed,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AppIcon(UiIcon.FloatingPtt, null, Modifier.size(18.dp))
                                Text(stringResource(R.string.notification_show_floating_ptt))
                            }
                        }
                    }
                    if (!needsPermissionAttention) {
                        SettingsActionGroup(permissionActions, R.string.ptt_settings_permissions)
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingPttLivePreviewCard(
    style: FloatingPttStyle,
    edgeSnap: Boolean,
    idleOpacityPercent: Int,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var previewMuted by rememberSaveable { mutableStateOf(false) }
    val pillAlpha by animateFloatAsState(
        targetValue = if (expanded) 1f else idleOpacityPercent / 100f,
        label = "floating_ptt_preview_alpha",
    )
    val palette = MaterialTheme.colorScheme
    val pillShape =
        if (edgeSnap) {
            RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp, topEnd = 0.dp, bottomEnd = 0.dp)
        } else {
            RoundedCornerShape(16.dp)
        }

    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = palette.surface,
        border = BorderStroke(1.dp, palette.outlineVariant),
    ) {
        Column(
            Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.ptt_live_preview_title),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.onSurface,
                )
                Text(
                    if (expanded) {
                        stringResource(R.string.ptt_live_preview_expanded)
                    } else {
                        stringResource(R.string.ptt_live_preview_opacity, idleOpacityPercent)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF2D3748), Color(0xFF1A202C), Color(0xFF2C241B)),
                        ),
                    ),
            ) {
                Text(
                    stringResource(R.string.ptt_live_preview_backdrop),
                    Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.48f),
                )
                Surface(
                    modifier =
                        Modifier
                            .align(if (edgeSnap) Alignment.CenterEnd else Alignment.Center)
                            .alpha(pillAlpha)
                            .testTag(FLOATING_PTT_LIVE_PREVIEW_PILL_TAG),
                    shape = pillShape,
                    color = palette.surface,
                    contentColor = palette.onSurface,
                    shadowElevation = 6.dp,
                    border = BorderStroke(1.5.dp, palette.primary),
                ) {
                    Row(
                        Modifier
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (style == FloatingPttStyle.STANDARD) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                SpeakingWaveIcon(
                                    contentDescription = null,
                                    tint = Color(0xFF16A34A),
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    stringResource(R.string.ptt_live_preview_sample_speaker),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color(0xFF16A34A),
                                )
                            }
                        }
                        AnimatedVisibility(visible = expanded) {
                            Surface(
                                modifier =
                                    Modifier
                                        .size(30.dp)
                                        .testTag(FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG)
                                        .clickable(role = Role.Button) { previewMuted = !previewMuted },
                                shape = RoundedCornerShape(9.dp),
                                color = if (previewMuted) palette.error else palette.surfaceVariant,
                                contentColor = if (previewMuted) palette.onError else palette.onSurfaceVariant,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    AppIcon(
                                        if (previewMuted) UiIcon.VolumeOff else UiIcon.Volume,
                                        stringResource(R.string.ptt_live_preview_mute_desc),
                                        Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                        Surface(
                            modifier = Modifier.size(30.dp),
                            shape = RoundedCornerShape(9.dp),
                            color = palette.primary,
                            contentColor = palette.onPrimary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                AppIcon(UiIcon.Mic, null, Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

internal const val FLOATING_PTT_LIVE_PREVIEW_PILL_TAG = "floating_ptt_live_preview_pill"
internal const val FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG = "floating_ptt_live_preview_mute"
