package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToInt

/** Only this subtree collects the scalar flow. No per-frame accessibility announcement. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MicrophoneLevelIndicator(
    levels: Flow<MicrophoneLevel?>,
    isCapturing: Boolean,
    isTransmitting: Boolean,
    gateThresholdDb: Int? = null,
    onThresholdChange: (Int) -> Unit = {},
    onThresholdCommit: () -> Unit = {},
) {
    val latest by levels.collectAsStateWithLifecycle(initialValue = null)
    val level = latest.takeIf { isCapturing }
    val stateText =
        stringResource(
            when {
                !isCapturing -> R.string.microphone_level_off
                level == null -> R.string.microphone_level_waiting
                level.transmitting && isTransmitting -> R.string.microphone_level_sending
                level.gateEnabled && !level.gateOpen -> R.string.microphone_level_gate_closed
                else -> R.string.microphone_level_capturing
            },
        )
    val colors = MaterialTheme.colorScheme
    val active = isCapturing && level != null
    val statusContainer = if (active) colors.primaryContainer else colors.surfaceVariant
    val statusContent = if (active) colors.primary else colors.onSurfaceVariant

    Surface(
        modifier = Modifier.fillMaxWidth().testTag("microphone_level"),
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = stateText },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(shape = CircleShape, color = statusContainer) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(statusContent))
                        Text(stateText, style = MaterialTheme.typography.labelMedium, color = statusContent)
                    }
                }
                Text(
                    level?.let { stringResource(R.string.microphone_level_value, it.rmsDb.roundToInt()) }
                        ?: stringResource(R.string.microphone_level_no_sample),
                    modifier = Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurface,
                )
            }
            if (level?.gateEnabled == true && level.gateOpen) {
                Text(
                    stringResource(R.string.microphone_level_gate_open),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
            }
            if (gateThresholdDb == null) {
                LinearProgressIndicator(
                    progress = { ((level?.rmsDb?.toFloat() ?: -96f) + 96f) / 96f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                )
            } else {
                val trackColor = colors.outlineVariant
                val levelColor = if (level?.gateOpen == true) colors.primary else colors.secondary
                val thresholdLabel = stringResource(R.string.microphone_gate_threshold)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CapsuleSlider(
                        value = gateThresholdDb.toFloat(),
                        onValueChange = { onThresholdChange(it.roundToInt().coerceIn(-60, -15)) },
                        onValueChangeFinished = onThresholdCommit,
                        valueRange = -60f..-15f,
                        modifier =
                            Modifier.fillMaxWidth().testTag("microphone_gate_slider").semantics {
                                contentDescription = thresholdLabel
                            },
                        customTrack = {
                            // The custom track occupies the Slider's own track bounds, so the live
                            // fill and thumb use exactly the same -60..-15 dBFS scale.
                            val fraction = (((level?.rmsDb ?: -96.0) + 60.0) / 45.0).toFloat().coerceIn(0f, 1f)
                            Canvas(Modifier.fillMaxWidth().height(10.dp).testTag("microphone_gate_track")) {
                                val radius = CornerRadius(size.height / 2f)
                                drawRoundRect(trackColor, cornerRadius = radius)
                                if (fraction > 0f) {
                                    val start = if (layoutDirection == LayoutDirection.Rtl) size.width * (1f - fraction) else 0f
                                    drawRoundRect(
                                        levelColor,
                                        topLeft = Offset(start, 0f),
                                        size = Size(size.width * fraction, size.height),
                                        cornerRadius = radius,
                                    )
                                }
                            }
                        },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("−60", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        Text("−15 dBFS", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                Surface(shape = CircleShape, color = colors.primaryContainer) {
                    Text(
                        stringResource(R.string.microphone_gate_value, gateThresholdDb),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onPrimaryContainer,
                    )
                }
            }
        }
    }
}
