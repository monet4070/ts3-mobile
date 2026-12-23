package io.github.ts3mobile.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.github.ts3mobile.app.R

@Composable
internal fun CarModePicker(
    trigger: CarPttTriggerMode,
    dismiss: () -> Unit,
    select: (CarPttTriggerMode) -> Unit,
) {
    SessionSheet(stringResource(R.string.car_mode_ptt_mode), dismiss) {
        CarPttTriggerMode.entries.forEach { mode ->
            val tap = mode == CarPttTriggerMode.TAP_TO_TOGGLE
            SheetChoice(
                label = stringResource(if (tap) R.string.car_mode_tap_to_toggle else R.string.car_mode_hold_to_talk),
                icon = UiIcon.Mic,
                chosen = trigger == mode,
                modifier = Modifier.testTag(if (tap) "car_mode_tap" else "car_mode_hold"),
            ) { select(mode) }
        }
    }
}
