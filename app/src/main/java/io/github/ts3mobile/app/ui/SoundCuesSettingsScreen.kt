package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.SoundCueMode
import io.github.ts3mobile.app.settings.SoundCueSettings
import io.github.ts3mobile.app.settings.SoundCueStyle

@Composable
internal fun SoundCuesSettingsScreen(
    settings: SoundCueSettings,
    onModeSelected: (SoundCueMode) -> Unit,
    onStyleSelected: (SoundCueStyle) -> Unit,
    onPttCuesChanged: (Boolean) -> Unit,
    onSafetyMuteCueChanged: (Boolean) -> Unit,
    onReconnectCuesChanged: (Boolean) -> Unit,
    onChannelMemberCuesChanged: (Boolean) -> Unit,
    onPokeCueChanged: (Boolean) -> Unit,
    onPreview: (FeedbackEvent) -> Unit,
    onBack: () -> Unit,
    playbackMuted: Boolean = false,
    safetyMuted: Boolean = false,
) {
    val audioEnabled = settings.mode == SoundCueMode.EARCON_AND_HAPTIC
    val eventsEnabled = settings.mode != SoundCueMode.OFF

    SettingsPage(R.string.sound_cues_title, onBack) {
        if (audioEnabled && (safetyMuted || playbackMuted)) {
            FeatureNotice(
                UiIcon.VolumeOff,
                stringResource(
                    if (safetyMuted) {
                        R.string.sound_cues_preview_safety_muted
                    } else {
                        R.string.sound_cues_preview_playback_muted
                    },
                ),
            )
        }
        SettingsSection(
            title = stringResource(R.string.sound_cues_mode_title),
            icon = UiIcon.Volume,
            infoTitle = stringResource(R.string.sound_cues_mode_title),
            infoBody = stringResource(R.string.sound_cues_mode_and_guardrail_info),
        ) {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsOptionCard(
                    title = stringResource(R.string.sound_cues_mode_both),
                    summary = stringResource(R.string.sound_cues_mode_both_summary),
                    selected = settings.mode == SoundCueMode.EARCON_AND_HAPTIC,
                    onSelect = { onModeSelected(SoundCueMode.EARCON_AND_HAPTIC) },
                )
                SettingsOptionCard(
                    title = stringResource(R.string.sound_cues_mode_haptic),
                    summary = stringResource(R.string.sound_cues_mode_haptic_summary),
                    selected = settings.mode == SoundCueMode.HAPTIC_ONLY,
                    onSelect = { onModeSelected(SoundCueMode.HAPTIC_ONLY) },
                )
                SettingsOptionCard(
                    title = stringResource(R.string.sound_cues_mode_off),
                    summary = stringResource(R.string.sound_cues_mode_off_summary),
                    selected = settings.mode == SoundCueMode.OFF,
                    onSelect = { onModeSelected(SoundCueMode.OFF) },
                )
            }
        }

        if (audioEnabled) {
            SettingsSection(
                title = stringResource(R.string.sound_cues_style_title),
                icon = UiIcon.Audio,
            ) {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsOptionCard(
                        title = stringResource(R.string.sound_cues_style_classic_voice),
                        summary = stringResource(R.string.sound_cues_style_classic_voice_summary),
                        selected = settings.style == SoundCueStyle.CLASSIC_VOICE,
                        trailingAction = {
                            IconButton(
                                onClick = {
                                    onStyleSelected(SoundCueStyle.CLASSIC_VOICE)
                                    onPreview(FeedbackEvent.CONNECTED)
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                AppIcon(
                                    UiIcon.Volume,
                                    stringResource(R.string.sound_cues_preview),
                                    Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        onSelect = { onStyleSelected(SoundCueStyle.CLASSIC_VOICE) },
                    )
                    SettingsOptionCard(
                        title = stringResource(R.string.sound_cues_style_compact_tones),
                        summary = stringResource(R.string.sound_cues_style_compact_tones_summary),
                        selected = settings.style == SoundCueStyle.COMPACT_TONES,
                        trailingAction = {
                            IconButton(
                                onClick = {
                                    onStyleSelected(SoundCueStyle.COMPACT_TONES)
                                    onPreview(FeedbackEvent.CONNECTED)
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                AppIcon(
                                    UiIcon.Volume,
                                    stringResource(R.string.sound_cues_preview),
                                    Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        onSelect = { onStyleSelected(SoundCueStyle.COMPACT_TONES) },
                    )
                }
            }
        }

        if (eventsEnabled) {
            SettingsSection(stringResource(R.string.sound_cues_events_title), UiIcon.Activity) {
                SoundCueEventRow(
                    title = stringResource(R.string.sound_cues_ptt_title),
                    summary = stringResource(R.string.sound_cues_ptt_summary),
                    checked = settings.pttCues,
                    audioEnabled = audioEnabled,
                    onCheckedChange = onPttCuesChanged,
                    onPreview = { onPreview(FeedbackEvent.PTT_START) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SoundCueEventRow(
                    title = stringResource(R.string.sound_cues_safety_title),
                    summary = stringResource(R.string.sound_cues_safety_summary),
                    checked = settings.safetyMuteCue,
                    audioEnabled = false,
                    onCheckedChange = onSafetyMuteCueChanged,
                    onPreview = { onPreview(FeedbackEvent.SAFETY_MUTE) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SoundCueEventRow(
                    title = stringResource(R.string.sound_cues_reconnect_title),
                    summary = stringResource(R.string.sound_cues_reconnect_summary),
                    checked = settings.reconnectCues,
                    audioEnabled = audioEnabled,
                    onCheckedChange = onReconnectCuesChanged,
                    onPreview = { onPreview(FeedbackEvent.CONNECTED) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SoundCueEventRow(
                    title = stringResource(R.string.sound_cues_channel_title),
                    summary = stringResource(R.string.sound_cues_channel_summary),
                    checked = settings.channelMemberCues,
                    audioEnabled = audioEnabled,
                    onCheckedChange = onChannelMemberCuesChanged,
                    onPreview = { onPreview(FeedbackEvent.CHANNEL_MEMBER_LEAVE) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SoundCueEventRow(
                    title = stringResource(R.string.sound_cues_poke_title),
                    summary = stringResource(R.string.sound_cues_poke_summary),
                    checked = settings.pokeCue,
                    audioEnabled = audioEnabled,
                    onCheckedChange = onPokeCueChanged,
                    onPreview = { onPreview(FeedbackEvent.POKE_RECEIVED) },
                )
            }
        } else {
            FeatureNotice(UiIcon.VolumeOff, stringResource(R.string.sound_cues_disabled_notice))
        }
    }
}

@Composable
private fun SoundCueEventRow(
    title: String,
    summary: String,
    checked: Boolean,
    audioEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onPreview: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Column(
            Modifier.weight(1f).toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onPreview, modifier = Modifier.size(48.dp)) {
            AppIcon(
                if (audioEnabled) UiIcon.Volume else UiIcon.Activity,
                stringResource(if (audioEnabled) R.string.sound_cues_preview else R.string.sound_cues_preview_haptic),
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
