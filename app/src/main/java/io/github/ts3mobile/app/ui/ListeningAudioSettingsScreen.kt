package io.github.ts3mobile.app.ui

import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.QuickTilePinOutcome
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.requestAddQuickTile
import io.github.ts3mobile.app.settings.ParticipantAudioPreferenceState
import io.github.ts3mobile.app.settings.PlaybackPreferenceState
import io.github.ts3mobile.audio.opus.PlaybackComparison
import io.github.ts3mobile.audio.opus.ReceiveDelayProfile

/**
 * Task-first Listening & Output screen (ADR-0043 revision):
 * Output routing first, followed by listening enhancements, playback delay profile,
 * optional weak-network comparison, and collapsible live device readout at the bottom.
 * Microphone input routing lives in Microphone settings alongside local trial and tuning.
 */
@Composable
internal fun ListeningAudioSettingsScreen(
    session: TeamSpeakServiceState,
    playback: PlaybackPreferenceState,
    onPlaybackSelect: (ReceiveDelayProfile) -> Unit,
    onPlaybackRetry: () -> Unit,
    onComparisonSelected: (PlaybackComparison) -> Unit,
    onOutputSelected: (Int) -> Unit,
    onBack: () -> Unit,
    listeningEnhancements: (@Composable () -> Unit)? = null,
) {
    SettingsPage(R.string.listening_audio_settings_title, onBack) {
        PlaybackOutputSection(session, onOutputSelected)
        listeningEnhancements?.invoke()
        PlaybackProfileSection(playback, onPlaybackSelect, onPlaybackRetry)
        QuickTilePinSection()
        playback.comparison?.let { comparison -> PlaybackComparisonOptions(comparison, !playback.busy, onComparisonSelected) }
        CompactAudioDevicesStrip(session)
    }
}

@Composable
internal fun ListeningEnhancementsSection(
    participantAudio: ParticipantAudioPreferenceState,
    onPersistParticipantAudioChanged: (Boolean) -> Unit,
    onPrioritySpeakerDuckingChanged: (Boolean) -> Unit,
    onReloadParticipantAudio: () -> Unit,
) {
    SettingsSection(stringResource(R.string.listening_enhancements_title), UiIcon.Volume) {
        SettingsToggleRow(
            title = stringResource(R.string.priority_speaker_ducking_title),
            checked = participantAudio.prioritySpeakerDucking,
            onCheckedChange = onPrioritySpeakerDuckingChanged,
            detail = stringResource(R.string.priority_speaker_ducking_summary),
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsToggleRow(
            title = stringResource(R.string.participant_audio_persist_title),
            checked = participantAudio.enabled,
            onCheckedChange = onPersistParticipantAudioChanged,
            enabled = participantAudio.loaded,
            detail =
                if (participantAudio.loaded && participantAudio.entries.isNotEmpty()) {
                    stringResource(R.string.participant_audio_persist_with_count, participantAudio.entries.size)
                } else {
                    stringResource(R.string.participant_audio_persist_summary)
                },
        )
        if (participantAudio.failed) {
            FeatureNotice(UiIcon.Info, stringResource(R.string.participant_audio_failed), error = true)
            FeatureAction(UiIcon.Refresh, stringResource(R.string.action_retry_control), onReloadParticipantAudio)
        }
    }
}

@Composable
internal fun QuickTilePinSection() {
    val context = LocalContext.current
    var outcome by remember { mutableStateOf<QuickTilePinOutcome?>(null) }
    SettingsSection(stringResource(R.string.quick_tile_settings_title), UiIcon.Headphones) {
        Text(
            stringResource(R.string.quick_tile_settings_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            FeatureAction(
                UiIcon.Add,
                stringResource(R.string.quick_tile_add_action),
                onClick = { requestAddQuickTile(context) { outcome = it } },
                modifier = Modifier.fillMaxWidth(),
            )
            when (outcome) {
                QuickTilePinOutcome.ADDED ->
                    FeatureNotice(UiIcon.Check, stringResource(R.string.quick_tile_add_added))
                QuickTilePinOutcome.ALREADY_ADDED ->
                    FeatureNotice(UiIcon.Check, stringResource(R.string.quick_tile_add_already))
                QuickTilePinOutcome.UNAVAILABLE ->
                    FeatureNotice(UiIcon.Info, stringResource(R.string.quick_tile_manual_hint))
                QuickTilePinOutcome.CANCELLED, null -> Unit
            }
        } else {
            Text(
                stringResource(R.string.quick_tile_manual_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SavedParticipantAudioControls(
    preference: ParticipantAudioPreferenceState,
    onResetParticipantAudio: () -> Unit,
    onReloadParticipantAudio: () -> Unit,
) {
    var confirmReset by remember { mutableStateOf(false) }
    when {
        preference.failed -> {
            FeatureNotice(UiIcon.Info, stringResource(R.string.participant_audio_failed), error = true)
            FeatureAction(UiIcon.Refresh, stringResource(R.string.action_retry_control), onReloadParticipantAudio)
        }
        preference.loaded ->
            Text(
                stringResource(R.string.participant_audio_saved_count, preference.entries.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
    if (preference.entries.isNotEmpty() || preference.failed) {
        FeatureAction(
            UiIcon.Trash,
            stringResource(R.string.participant_audio_reset_all),
            { confirmReset = true },
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (confirmReset) {
        InputDialog(
            onDismissRequest = { confirmReset = false },
            title = { FeatureTitle(UiIcon.Trash, stringResource(R.string.participant_audio_reset_confirm_title)) },
            text = { FeatureNotice(UiIcon.Info, stringResource(R.string.participant_audio_reset_confirm_body)) },
            confirmButton = {
                FeatureAction(
                    UiIcon.Trash,
                    stringResource(R.string.participant_audio_reset_confirm_action),
                    {
                        confirmReset = false
                        onResetParticipantAudio()
                    },
                    style = FeatureActionStyle.DESTRUCTIVE,
                )
            },
            dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), { confirmReset = false }) },
        )
    }
}
