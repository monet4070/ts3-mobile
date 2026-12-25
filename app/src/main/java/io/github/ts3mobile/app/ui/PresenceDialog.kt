package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.boundedText

@Composable
internal fun PresenceDialog(
    state: TeamSpeakServiceState,
    onAway: (Boolean, String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val currentlyAway = state.presence.away
    var message by remember(currentlyAway, state.presence.awayMessage) {
        mutableStateOf(if (currentlyAway) state.presence.awayMessage else "")
    }
    val syncFailed =
        state.presence.outcome != null &&
            state.presence.outcome.status != ControlStatus.ACCEPTED &&
            !state.presence.pending

    InputDialog(
        scrollable = false,
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (currentlyAway) R.string.presence_away_active_title else R.string.presence_away,
                ),
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it.boundedText(256) },
                    label = { Text(stringResource(R.string.presence_message_optional)) },
                    modifier = Modifier.testTag("presence_message"),
                    maxLines = 3,
                )
                if (currentlyAway && message != state.presence.awayMessage) {
                    OutlinedButton(
                        onClick = {
                            onAway(true, message)
                            onDismiss()
                        },
                    ) {
                        Text(stringResource(R.string.presence_update_message))
                    }
                }
                if (syncFailed) {
                    Text(
                        stringResource(R.string.presence_unconfirmed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = onRetry) {
                        Text(stringResource(R.string.action_retry_control))
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(
                modifier = Modifier.testTag("presence_confirm"),
                onClick = {
                    if (currentlyAway) {
                        onAway(false, "")
                    } else {
                        onAway(true, message)
                    }
                    onDismiss()
                },
            ) {
                Text(
                    stringResource(
                        if (currentlyAway) R.string.presence_return_online else R.string.presence_set_away,
                    ),
                )
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}
