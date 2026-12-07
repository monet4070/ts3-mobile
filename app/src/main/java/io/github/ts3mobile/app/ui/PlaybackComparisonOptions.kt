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
import io.github.ts3mobile.audio.opus.PlaybackComparison

@Composable
internal fun PlaybackComparisonOptions(
    selected: PlaybackComparison,
    enabled: Boolean,
    onSelect: (PlaybackComparison) -> Unit,
) {
    SettingsSection(stringResource(R.string.playback_comparison_title), UiIcon.Headphones) {
        Text(
            stringResource(R.string.playback_comparison_lifetime),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PlaybackComparison.entries.forEach { option ->
                val (title, summary) = comparisonLabels(option)
                PlaybackRadioOption(title, summary, selected == option, enabled) { onSelect(option) }
            }
        }
    }
}

private fun comparisonLabels(option: PlaybackComparison): Pair<Int, Int> =
    when (option) {
        PlaybackComparison.BASELINE -> R.string.playback_comparison_baseline to R.string.playback_comparison_baseline_summary
        PlaybackComparison.DYNAMIC -> R.string.playback_comparison_dynamic to R.string.playback_comparison_dynamic_summary
        PlaybackComparison.FIXED_130 -> R.string.playback_comparison_fixed to R.string.playback_comparison_fixed_summary
        PlaybackComparison.PREFILL_20 -> R.string.playback_comparison_prefill to R.string.playback_comparison_prefill_summary
        PlaybackComparison.STANDARD_BLUETOOTH -> R.string.playback_comparison_bluetooth to R.string.playback_comparison_bluetooth_summary
    }
