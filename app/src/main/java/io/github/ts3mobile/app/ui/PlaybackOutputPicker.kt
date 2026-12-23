package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.audio.opus.AudioRoutingState

internal val AudioRoutingState.showsPlaybackSafetyNotice: Boolean
    get() =
        safetyMuted &&
            when (error?.kind) {
                AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST, AudioRoutingErrorKind.DEVICE_DISCONNECTED -> true
                else -> false
            }

@Composable
internal fun PlaybackRecoveryAction(
    onReview: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onReview,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().testTag("playback_review"),
        shape = RoundedCornerShape(16.dp),
        color = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(UiIcon.VolumeOff, null)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.car_mode_safety), style = MaterialTheme.typography.labelMedium)
                Text(
                    stringResource(R.string.car_mode_choose_output),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            AppIcon(UiIcon.ChevronRight, null)
        }
    }
}

internal fun AudioRoutingState.carOutputs(): List<AudioRouteOption> = routes.filter { it.kind != AudioRouteKind.EARPIECE }

internal fun AudioRoutingState.canResumeOn(target: AudioRouteOption): Boolean =
    safetyMuted && !switching && error == null && selectedRouteId == target.id && target in routes

@Composable
internal fun PlaybackOutputPicker(
    routing: AudioRoutingState,
    select: (Int) -> Unit,
    resume: () -> Unit,
    dismiss: () -> Unit,
    carMode: Boolean = false,
) {
    val prefix = if (carMode) "car" else "playback"
    val outputs = if (carMode) routing.carOutputs() else routing.routes
    // Never restore the confirmation across a route change, rotation or a new safety mute.
    var pending by remember(routing.safetyMuted) { mutableStateOf<AudioRouteOption?>(null) }
    val target = pending
    LaunchedEffect(routing) {
        if (target != null && !routing.switching && !routing.canResumeOn(target)) pending = null
    }
    SessionSheet(stringResource(R.string.audio_device_output_title), dismiss) {
        if (target != null && routing.canResumeOn(target)) {
            Text(
                if (target.kind == AudioRouteKind.SYSTEM) {
                    stringResource(R.string.playback_confirm_automatic)
                } else {
                    stringResource(R.string.car_mode_confirm_output, target.resolveLabel(LocalContext.current))
                },
                Modifier.padding(12.dp),
            )
            SheetChoice(
                stringResource(R.string.car_mode_confirm_resume),
                UiIcon.Volume,
                modifier = Modifier.testTag("${prefix}_confirm_resume"),
            ) {
                if (routing.canResumeOn(target)) {
                    dismiss()
                    resume()
                }
            }
            SheetChoice(stringResource(R.string.car_mode_keep_muted), UiIcon.VolumeOff, onClick = dismiss)
        } else {
            if (routing.safetyMuted) {
                val failure = routing.error?.takeUnless { routing.showsPlaybackSafetyNotice }
                Text(
                    failure?.resolve(LocalContext.current) ?: stringResource(R.string.car_mode_output_paused),
                    Modifier.padding(12.dp),
                    color = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            outputs.forEach { route ->
                SheetChoice(
                    label = route.resolveLabel(LocalContext.current),
                    icon = route.kind.outputIcon(),
                    chosen = route.id == routing.selectedRouteId,
                    enabled = !routing.switching,
                    modifier = Modifier.testTag("${prefix}_route_${route.id}"),
                ) {
                    if (routing.safetyMuted) pending = route else dismiss()
                    select(route.id)
                }
            }
        }
    }
}

internal fun AudioRouteKind.outputIcon(): UiIcon =
    when (this) {
        AudioRouteKind.BLUETOOTH -> UiIcon.Bluetooth
        AudioRouteKind.SPEAKER -> UiIcon.Volume
        else -> UiIcon.Headphones
    }
