package io.github.ts3mobile.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
    val interactive = state.profile != null && !state.busy
    SettingsSection(
        title = stringResource(R.string.playback_profile_title),
        icon = UiIcon.Headphones,
        infoTitle = stringResource(R.string.playback_profile_title),
        infoBody = stringResource(R.string.playback_profile_info),
    ) {
        SettingsSegmentedChoice(
            options =
                listOf(
                    SettingsSegmentedOption(
                        label = stringResource(R.string.playback_profile_stability),
                        selected = state.profile == ReceiveDelayProfile.STABILITY,
                        enabled = interactive,
                        onSelect = { onSelect(ReceiveDelayProfile.STABILITY) },
                    ),
                    SettingsSegmentedOption(
                        label = stringResource(R.string.playback_profile_balanced),
                        selected = state.profile == ReceiveDelayProfile.BALANCED,
                        enabled = interactive,
                        onSelect = { onSelect(ReceiveDelayProfile.BALANCED) },
                    ),
                ),
            modifier = Modifier.guideAnchor(GuideAnchor.PLAYBACK_PROFILE),
        )
        Text(
            stringResource(R.string.playback_settings_lifetime),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
