package io.github.ts3mobile.app.probe

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.ui.AppIcon
import io.github.ts3mobile.app.ui.SpeakingWaveIcon
import io.github.ts3mobile.app.ui.UiIcon

/**
 * Pixel-faithful Compose preview of [ProbeOverlayCard] across Standard, Minimal, and Expanded states.
 * Keeps the exact shell corners (22 dp collapsed / 20 dp expanded), 1 dp outlineVariant border,
 * 6-dot drag grip, primaryContainer idle mic button, speaker strip, and mode/mute footer.
 */
@Composable
internal fun FloatingPttLivePreviewCard(
    style: FloatingPttStyle,
    edgeSnap: Boolean,
    idleOpacityPercent: Int,
) {
    var expanded by rememberSaveable(style) { mutableStateOf(false) }
    var previewMuted by rememberSaveable { mutableStateOf(false) }
    var previewMode by rememberSaveable { mutableStateOf(MicrophoneMode.PUSH_TO_TALK) }
    val pillAlpha by animateFloatAsState(
        targetValue = if (expanded) 1f else idleOpacityPercent / 100f,
        label = "floating_ptt_preview_alpha",
    )
    val palette = MaterialTheme.colorScheme
    val iconOnly = style == FloatingPttStyle.MINIMAL && !expanded
    val cardShape = RoundedCornerShape(if (expanded) 20.dp else 22.dp)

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
                    .heightIn(min = 104.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF2D3748), Color(0xFF1A202C), Color(0xFF2C241B)),
                        ),
                    )
                    .animateContentSize(),
            ) {
                Text(
                    stringResource(R.string.ptt_live_preview_backdrop),
                    Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.48f),
                )
                val pillModifier =
                    Modifier
                        .align(if (edgeSnap) Alignment.CenterEnd else Alignment.Center)
                        .padding(
                            top = 26.dp,
                            bottom = 14.dp,
                            start = 10.dp,
                            end = 10.dp,
                        )
                        .alpha(pillAlpha)
                        .let { base ->
                            when {
                                expanded -> base.widthIn(max = 286.dp).fillMaxWidth()
                                iconOnly -> base.width(104.dp)
                                else -> base.width(216.dp)
                            }
                        }
                        .testTag(FLOATING_PTT_LIVE_PREVIEW_PILL_TAG)
                Surface(
                    modifier = pillModifier,
                    shape = cardShape,
                    color = palette.surface,
                    contentColor = palette.onSurface,
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, palette.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        PreviewOverlayHeader(
                            iconOnly = iconOnly,
                            expanded = expanded,
                            mode = previewMode,
                            onToggleExpand = { expanded = !expanded },
                        )
                        AnimatedVisibility(visible = expanded) {
                            PreviewOverlayBody(
                                mode = previewMode,
                                muted = previewMuted,
                                onSelectMode = { previewMode = it },
                                onToggleMute = { previewMuted = !previewMuted },
                                onCollapse = { expanded = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewOverlayHeader(
    iconOnly: Boolean,
    expanded: Boolean,
    mode: MicrophoneMode,
    onToggleExpand: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(role = Role.Button, onClick = onToggleExpand)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            if (iconOnly) {
                Icon(
                    painter = painterResource(R.drawable.ic_ptt_grip),
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_ptt_grip),
                        contentDescription = null,
                        tint = palette.onSurfaceVariant,
                        modifier = Modifier.size(width = 12.dp, height = 16.dp),
                    )
                    Column(
                        Modifier.weight(1f).padding(horizontal = 3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.ptt_overlay_channel),
                            fontSize = 14.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        Row(
                            Modifier.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "3",
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                color = palette.onSurfaceVariant,
                                maxLines = 1,
                            )
                            if (!expanded) {
                                SpeakingWaveIcon(
                                    contentDescription = null,
                                    tint = palette.onPrimaryContainer,
                                    modifier = Modifier.padding(start = 3.dp, end = 2.dp).size(10.dp),
                                )
                                Text(
                                    text = stringResource(R.string.ptt_live_preview_sample_speaker),
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    AppIcon(
                        UiIcon.ChevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp).rotate(if (expanded) 180f else 0f),
                        tint = palette.onSurfaceVariant,
                    )
                }
            }
        }
        PreviewMicPill(iconOnly = iconOnly, mode = mode)
    }
}

@Composable
private fun PreviewMicPill(
    iconOnly: Boolean,
    mode: MicrophoneMode,
) {
    val palette = MaterialTheme.colorScheme
    val hold = mode == MicrophoneMode.PUSH_TO_TALK
    val fill = if (hold) palette.primaryContainer else palette.surfaceContainerLow
    val tint = if (hold) palette.onPrimaryContainer else palette.onSurfaceVariant
    val labelRes =
        when (mode) {
            MicrophoneMode.PUSH_TO_TALK -> R.string.ptt_overlay_hold_action
            MicrophoneMode.OFF -> R.string.ptt_overlay_mic_disabled
            MicrophoneMode.CONTINUOUS -> R.string.microphone_mode_continuous
            MicrophoneMode.VOLUME_GATE -> R.string.ptt_overlay_gate_waiting
        }
    val micIcon = if (mode == MicrophoneMode.CONTINUOUS || mode == MicrophoneMode.VOLUME_GATE) UiIcon.Mic else UiIcon.MicOff

    Surface(
        modifier = Modifier.width(if (iconOnly) 48.dp else 96.dp).fillMaxHeight(),
        shape = RoundedCornerShape(13.dp),
        color = fill,
        contentColor = tint,
    ) {
        Row(
            Modifier.padding(horizontal = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            AppIcon(micIcon, null, Modifier.size(18.dp), tint = tint)
            if (!iconOnly) {
                Text(
                    text = stringResource(labelRes),
                    modifier = Modifier.padding(start = 4.dp),
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = tint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun PreviewOverlayBody(
    mode: MicrophoneMode,
    muted: Boolean,
    onSelectMode: (MicrophoneMode) -> Unit,
    onToggleMute: () -> Unit,
    onCollapse: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(13.dp),
            color = palette.surfaceContainerHigh,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Surface(
                    modifier = Modifier.size(28.dp),
                    shape = RoundedCornerShape(8.dp),
                    color = palette.primaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        SpeakingWaveIcon(
                            contentDescription = null,
                            tint = palette.onPrimaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.surface,
                ) {
                    Text(
                        text = stringResource(R.string.ptt_live_preview_sample_speaker),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().height(46.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MicrophoneMode.entries.forEach { option ->
                val selected = option == mode
                val label =
                    when (option) {
                        MicrophoneMode.OFF -> R.string.microphone_mode_off
                        MicrophoneMode.PUSH_TO_TALK -> R.string.microphone_mode_push_to_talk
                        MicrophoneMode.CONTINUOUS -> R.string.microphone_mode_continuous
                        MicrophoneMode.VOLUME_GATE -> R.string.ptt_overlay_gate_short
                    }
                Surface(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    shape = RoundedCornerShape(9.dp),
                    color = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                    contentColor = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant,
                    border = if (selected) BorderStroke(1.dp, palette.primary) else null,
                ) {
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight().clickable(role = Role.Button) { onSelectMode(option) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(label),
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .testTag(FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG)
                    .clickable(role = Role.Button, onClick = onToggleMute),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    if (muted) UiIcon.VolumeOff else UiIcon.Volume,
                    stringResource(R.string.ptt_live_preview_mute_desc),
                    Modifier.size(20.dp),
                    tint = if (muted) palette.error else palette.onSurfaceVariant,
                )
            }
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .clickable(role = Role.Button, onClick = onCollapse),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    UiIcon.Close,
                    stringResource(R.string.ptt_overlay_close),
                    Modifier.size(18.dp),
                    tint = palette.onSurfaceVariant,
                )
            }
        }
    }
}

internal const val FLOATING_PTT_LIVE_PREVIEW_PILL_TAG = "floating_ptt_live_preview_pill"
internal const val FLOATING_PTT_LIVE_PREVIEW_MUTE_TAG = "floating_ptt_live_preview_mute"
