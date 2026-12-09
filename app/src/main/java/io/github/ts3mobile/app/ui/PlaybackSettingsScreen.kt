package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.PlaybackPreferenceState
import io.github.ts3mobile.audio.opus.PlaybackComparison
import io.github.ts3mobile.audio.opus.ReceiveDelayProfile

@Composable
internal fun PlaybackSettingsScreen(
    state: PlaybackPreferenceState,
    onSelect: (ReceiveDelayProfile) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    session: TeamSpeakServiceState = TeamSpeakServiceState(),
    onComparisonSelected: (PlaybackComparison) -> Unit = {},
) {
    SettingsPage(R.string.playback_settings_title, onBack) {
        PlaybackProfileSection(state, onSelect, onRetry)
        state.comparison?.let { comparison -> PlaybackComparisonOptions(comparison, !state.busy, onComparisonSelected) }
        ActualAudioDevicesPanel(session)
    }
}

@Composable
internal fun PlaybackProfileSection(
    state: PlaybackPreferenceState,
    onSelect: (ReceiveDelayProfile) -> Unit,
    onRetry: () -> Unit,
) {
    SettingsSection(
        stringResource(R.string.playback_profile_title),
        UiIcon.Headphones,
    ) {
        Text(
            stringResource(R.string.playback_settings_lifetime),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.selectableGroup().guideAnchor(GuideAnchor.PLAYBACK_PROFILE), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlaybackProfileOption(
                R.string.playback_profile_stability,
                R.string.playback_profile_stability_summary,
                state,
                ReceiveDelayProfile.STABILITY,
                onSelect,
            )
            PlaybackProfileOption(
                R.string.playback_profile_balanced,
                R.string.playback_profile_balanced_summary,
                state,
                ReceiveDelayProfile.BALANCED,
                onSelect,
            )
        }
        when {
            state.busy ->
                FeatureNotice(
                    UiIcon.Refresh,
                    stringResource(if (state.profile == null) R.string.playback_loading else R.string.playback_saving),
                )
            state.failed && state.profile == null -> {
                FeatureNotice(UiIcon.Info, stringResource(R.string.playback_read_failed), error = true)
                FeatureAction(UiIcon.Refresh, stringResource(R.string.action_retry_control), onRetry)
            }
            state.failed -> FeatureNotice(UiIcon.Info, stringResource(R.string.playback_write_failed), error = true)
        }
    }
}

@Composable
private fun PlaybackProfileOption(
    title: Int,
    summary: Int,
    state: PlaybackPreferenceState,
    profile: ReceiveDelayProfile,
    onSelect: (ReceiveDelayProfile) -> Unit,
) {
    PlaybackRadioOption(title, summary, state.profile == profile, state.profile != null && !state.busy) { onSelect(profile) }
}

@Composable
internal fun PlaybackRadioOption(
    title: Int,
    summary: Int,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    SettingsOptionCard(
        title = stringResource(title),
        summary = stringResource(summary),
        selected = selected,
        enabled = enabled,
        onSelect = onSelect,
    )
}
