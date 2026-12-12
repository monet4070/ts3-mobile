package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.TalkPowerRequest
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.launch

@Composable
internal fun TalkPowerBanner(
    neededTalkPower: Int,
    alreadyRequested: Boolean,
    onOpenDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppIcon(
                icon = UiIcon.Mic,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text =
                    if (alreadyRequested) {
                        stringResource(R.string.talk_power_banner_requested)
                    } else {
                        stringResource(R.string.talk_power_banner_required, neededTalkPower)
                    },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            OutlinedButton(onClick = onOpenDialog) {
                Text(
                    stringResource(
                        if (alreadyRequested) R.string.talk_power_action_manage else R.string.talk_power_action_request_short,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun TalkPowerRequestDialog(
    channelName: String,
    neededTalkPower: Int,
    currentlyRequested: Boolean,
    currentMessage: String,
    onSubmit: suspend (requested: Boolean, message: String) -> ControlOutcome,
    onDismiss: () -> Unit,
) {
    var message by remember(currentlyRequested, currentMessage) { mutableStateOf(currentMessage) }
    var submitting by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<ControlOutcome?>(null) }
    val scope = rememberCoroutineScope()
    val byteLength = message.trim().toByteArray(Charsets.UTF_8).size
    val messageTooLong = byteLength > TalkPowerRequest.MAX_MESSAGE_BYTES

    InputDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { FeatureTitle(UiIcon.Mic, stringResource(R.string.talk_power_dialog_title)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text =
                        if (neededTalkPower > 0) {
                            stringResource(R.string.talk_power_dialog_channel_needed, channelName, neededTalkPower)
                        } else {
                            stringResource(R.string.talk_power_dialog_channel_open, channelName)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (currentlyRequested) {
                    FeatureNotice(UiIcon.Check, stringResource(R.string.talk_power_status_requested))
                    val note = currentMessage.trim()
                    if (note.isNotEmpty()) {
                        Text(
                            stringResource(R.string.talk_power_status_reason, note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = message,
                        onValueChange = { if (it.length <= 256) message = it },
                        label = { Text(stringResource(R.string.talk_power_reason_label)) },
                        placeholder = { Text(stringResource(R.string.talk_power_reason_placeholder)) },
                        enabled = !submitting,
                        isError = messageTooLong,
                        singleLine = true,
                        colors = connectionFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (messageTooLong) {
                        FeatureNotice(UiIcon.Info, stringResource(R.string.talk_power_reason_too_long), error = true)
                    }
                }
                if (submitting) {
                    FeatureNotice(UiIcon.Refresh, stringResource(R.string.talk_power_submitting))
                } else {
                    outcome?.let { result ->
                        when (result.status) {
                            ControlStatus.ACCEPTED ->
                                FeatureNotice(
                                    UiIcon.Check,
                                    stringResource(
                                        if (currentlyRequested) R.string.talk_power_cancelled_ok else R.string.talk_power_requested_ok,
                                    ),
                                )
                            ControlStatus.REJECTED ->
                                FeatureNotice(UiIcon.Info, stringResource(R.string.talk_power_rejected), error = true)
                            else ->
                                FeatureNotice(UiIcon.Info, stringResource(R.string.talk_power_failed), error = true)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (currentlyRequested) {
                FeatureAction(
                    UiIcon.Close,
                    stringResource(R.string.talk_power_action_cancel_request),
                    onClick = {
                        if (!submitting) {
                            submitting = true
                            outcome = null
                            scope.launch {
                                val result = onSubmit(false, "")
                                submitting = false
                                outcome = result
                                if (result.status == ControlStatus.ACCEPTED) onDismiss()
                            }
                        }
                    },
                    enabled = !submitting,
                    style = FeatureActionStyle.PRIMARY,
                )
            } else {
                FeatureAction(
                    UiIcon.Mic,
                    stringResource(R.string.talk_power_action_request),
                    onClick = {
                        if (!submitting && !messageTooLong) {
                            submitting = true
                            outcome = null
                            scope.launch {
                                val result = onSubmit(true, message)
                                submitting = false
                                outcome = result
                                if (result.status == ControlStatus.ACCEPTED) onDismiss()
                            }
                        }
                    },
                    enabled = !submitting && !messageTooLong,
                    style = FeatureActionStyle.PRIMARY,
                )
            }
        },
        dismissButton = {
            FeatureAction(
                UiIcon.Close,
                stringResource(R.string.action_close),
                onClick = onDismiss,
                enabled = !submitting,
            )
        },
    )
}

@Composable
internal fun ParticipantTalkRequestNotice(participant: Ts3Participant) {
    if (!participant.talkRequest) return
    val reason = participant.talkRequestMessage.trim()
    val text =
        if (reason.isNotEmpty()) {
            stringResource(R.string.member_details_talk_request_with_msg, reason)
        } else {
            stringResource(R.string.member_details_talk_request)
        }
    FeatureNotice(UiIcon.Mic, text)
}
