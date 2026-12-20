package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingState

@Composable
internal fun CarModePicker(
    trigger: CarPttTriggerMode,
    dismiss: () -> Unit,
    select: (CarPttTriggerMode) -> Unit,
) {
    SessionSheet(stringResource(R.string.car_mode_ptt_mode), dismiss) {
        CarPttTriggerMode.entries.forEach { mode ->
            val tap = mode == CarPttTriggerMode.TAP_TO_TOGGLE
            CarChoice(
                label = stringResource(if (tap) R.string.car_mode_tap_to_toggle else R.string.car_mode_hold_to_talk),
                icon = UiIcon.Mic,
                chosen = trigger == mode,
                modifier = Modifier.testTag(if (tap) "car_mode_tap" else "car_mode_hold"),
            ) { select(mode) }
        }
    }
}

internal fun AudioRoutingState.carOutputs(): List<AudioRouteOption> = routes.filter { it.kind != AudioRouteKind.EARPIECE }

internal fun AudioRoutingState.canResumeOn(target: AudioRouteOption): Boolean =
    safetyMuted && !switching && error == null && selectedRouteId == target.id && target in carOutputs()

@Composable
internal fun CarOutputPicker(
    routing: AudioRoutingState,
    select: (Int) -> Unit,
    resume: () -> Unit,
    dismiss: () -> Unit,
) {
    // Never restore the confirmation across a route change, rotation or a new safety mute.
    var pending by remember(routing.safetyMuted) { mutableStateOf<AudioRouteOption?>(null) }
    val target = pending
    LaunchedEffect(routing) {
        if (target != null && !routing.switching && !routing.canResumeOn(target)) pending = null
    }
    SessionSheet(stringResource(R.string.audio_device_output_title), dismiss) {
        if (target != null && routing.canResumeOn(target)) {
            Text(
                stringResource(R.string.car_mode_confirm_output, target.resolveLabel(LocalContext.current)),
                Modifier.padding(12.dp),
            )
            CarChoice(stringResource(R.string.car_mode_confirm_resume), UiIcon.Volume, modifier = Modifier.testTag("car_confirm_resume")) {
                if (routing.canResumeOn(target)) {
                    dismiss()
                    resume()
                }
            }
            CarChoice(stringResource(R.string.car_mode_keep_muted), UiIcon.VolumeOff, onClick = dismiss)
        } else {
            if (routing.safetyMuted) Text(stringResource(R.string.car_mode_output_paused), Modifier.padding(12.dp))
            routing.carOutputs().forEach { route ->
                CarChoice(
                    label = route.resolveLabel(LocalContext.current),
                    icon = route.kind.carIcon(),
                    chosen = route.id == routing.selectedRouteId,
                    enabled = !routing.switching,
                    modifier = Modifier.testTag("car_route_${route.id}"),
                ) {
                    if (routing.safetyMuted) pending = route else dismiss()
                    select(route.id)
                }
            }
        }
    }
}

@Composable
private fun CarChoice(
    label: String,
    icon: UiIcon,
    modifier: Modifier = Modifier,
    chosen: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().semantics { selected = chosen },
        shape = RoundedCornerShape(16.dp),
        color = if (chosen) colors.primaryContainer else colors.surface,
        contentColor = if (chosen) colors.onPrimaryContainer else colors.onSurface,
    ) {
        Row(
            Modifier.heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(icon, null)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (chosen) AppIcon(UiIcon.Check, null)
        }
    }
}
