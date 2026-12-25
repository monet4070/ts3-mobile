package io.github.ts3mobile.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ControlOutcome
import io.github.ts3mobile.protocol.ControlStatus
import io.github.ts3mobile.protocol.CreateChannelRequest
import io.github.ts3mobile.protocol.KickClientRequest
import io.github.ts3mobile.protocol.KickScope
import io.github.ts3mobile.protocol.MoveClientRequest
import io.github.ts3mobile.protocol.TalkerGrantRequest
import io.github.ts3mobile.protocol.Ts3ModerationErrors
import io.github.ts3mobile.protocol.Ts3Participant
import kotlinx.coroutines.launch

data class ModerationCallbacks(
    val moveClient: suspend (MoveClientRequest) -> ControlOutcome,
    val setClientTalker: suspend (TalkerGrantRequest) -> ControlOutcome,
    val kickClient: suspend (KickClientRequest) -> ControlOutcome,
    val createTemporaryChannel: suspend (CreateChannelRequest) -> ControlOutcome,
)

internal fun ControlOutcome.moderationFeedbackRes(successRes: Int): Int =
    when (status) {
        ControlStatus.ACCEPTED -> successRes
        ControlStatus.REJECTED ->
            when (errorCode) {
                Ts3ModerationErrors.INSUFFICIENT_PERMISSIONS -> R.string.moderation_error_permission
                Ts3ModerationErrors.CLIENT_INVALID_ID -> R.string.moderation_error_client_missing
                Ts3ModerationErrors.CHANNEL_INVALID_ID -> R.string.moderation_error_channel_missing
                Ts3ModerationErrors.CHANNEL_NAME_IN_USE -> R.string.moderation_error_channel_exists
                Ts3ModerationErrors.CHANNEL_MAXCLIENTS_REACHED -> R.string.moderation_error_channel_full
                Ts3ModerationErrors.INVALID_CHANNEL_PASSWORD -> R.string.moderation_error_channel_password
                else -> R.string.moderation_error_rejected
            }
        ControlStatus.BUSY -> R.string.moderation_error_busy
        ControlStatus.UNSUPPORTED -> R.string.moderation_error_unsupported
        ControlStatus.NOT_SENT, ControlStatus.UNKNOWN -> R.string.moderation_error_unknown
    }

internal fun ControlOutcome.talkerFeedbackRes(grant: Boolean): Int =
    moderationFeedbackRes(if (grant) R.string.moderation_talker_granted else R.string.moderation_talker_revoked)

@Composable
internal fun KickClientDialog(
    participant: Ts3Participant,
    scope: KickScope,
    onSubmit: suspend (KickClientRequest) -> ControlOutcome,
    onResult: (ControlOutcome) -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var reason by rememberSaveable(participant.id, scope) { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val request = KickClientRequest(participant.id, scope, reason.trim())
    val tooLong = reason.trim().toByteArray(Charsets.UTF_8).size > KickClientRequest.MAX_REASON_BYTES

    InputDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = {
            FeatureTitle(
                UiIcon.Power,
                stringResource(
                    if (scope == KickScope.CHANNEL) R.string.moderation_kick_channel_title else R.string.moderation_kick_server_title,
                ),
            )
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(
                        if (scope == KickScope.CHANNEL) {
                            R.string.moderation_kick_channel_confirm
                        } else {
                            R.string.moderation_kick_server_confirm
                        },
                        participant.nickname,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    singleLine = true,
                    isError = tooLong,
                    label = { Text(stringResource(R.string.moderation_kick_reason_label)) },
                    supportingText =
                        if (tooLong) {
                            { Text(stringResource(R.string.moderation_kick_reason_too_long, KickClientRequest.MAX_REASON_BYTES)) }
                        } else {
                            null
                        },
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeatureAction(
                    UiIcon.Power,
                    stringResource(R.string.moderation_kick_confirm_button),
                    enabled = !submitting && request.valid(),
                    style = FeatureActionStyle.DESTRUCTIVE,
                    onClick = {
                        submitting = true
                        coroutineScope.launch {
                            try {
                                val outcome = onSubmit(request)
                                onResult(outcome)
                                onDismiss()
                            } finally {
                                submitting = false
                            }
                        }
                    },
                )
                FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onDismiss, enabled = !submitting)
            }
        },
    )
}

@Composable
internal fun CreateTemporaryChannelDialog(
    currentChannelId: Int?,
    currentChannelName: String?,
    onSubmit: suspend (CreateChannelRequest) -> ControlOutcome,
    onResult: (ControlOutcome) -> Unit,
    onDismiss: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var topic by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var neededTalkPowerText by rememberSaveable { mutableStateOf("") }
    var underCurrent by rememberSaveable { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val cleanName = name.trim()
    val nameTooLong =
        cleanName.length > CreateChannelRequest.MAX_NAME_CHARS ||
            cleanName.toByteArray(Charsets.UTF_8).size > CreateChannelRequest.MAX_NAME_BYTES
    val topicTooLong = topic.trim().toByteArray(Charsets.UTF_8).size > CreateChannelRequest.MAX_TOPIC_BYTES
    val trimmedTalkPower = neededTalkPowerText.trim()
    val parsedTalkPower = if (trimmedTalkPower.isEmpty()) 0 else trimmedTalkPower.toIntOrNull()
    val talkPowerOutOfRange = parsedTalkPower == null || parsedTalkPower !in 0..10_000
    val neededTalkPower = parsedTalkPower?.coerceIn(0, 10_000) ?: 0
    val parentId = if (underCurrent && currentChannelId != null && currentChannelId > 0) currentChannelId else 0
    val request =
        CreateChannelRequest(
            name = name,
            parentChannelId = parentId,
            password = password,
            topic = topic,
            neededTalkPower = neededTalkPower,
        )

    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { FeatureTitle(UiIcon.Channel, stringResource(R.string.moderation_create_channel_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.moderation_create_channel_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                errorRes?.let { res ->
                    FeatureNotice(UiIcon.Info, stringResource(res), error = true)
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        errorRes = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    singleLine = true,
                    isError = nameTooLong,
                    label = { Text(stringResource(R.string.moderation_channel_name_label)) },
                    supportingText =
                        if (nameTooLong) {
                            { Text(stringResource(R.string.moderation_channel_name_too_long)) }
                        } else {
                            null
                        },
                )
                if (currentChannelId != null && !currentChannelName.isNullOrBlank()) {
                    SettingsToggleRow(
                        title = stringResource(R.string.moderation_channel_under_current, currentChannelName),
                        checked = underCurrent,
                        onCheckedChange = {
                            underCurrent = it
                            errorRes = null
                        },
                        enabled = !submitting,
                    )
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        errorRes = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                    label = { Text(stringResource(R.string.moderation_channel_password_label)) },
                )
                OutlinedTextField(
                    value = topic,
                    onValueChange = {
                        topic = it
                        errorRes = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    singleLine = true,
                    isError = topicTooLong,
                    label = { Text(stringResource(R.string.moderation_channel_topic_label)) },
                    supportingText =
                        if (topicTooLong) {
                            { Text(stringResource(R.string.moderation_channel_topic_too_long)) }
                        } else {
                            null
                        },
                )
                OutlinedTextField(
                    value = neededTalkPowerText,
                    onValueChange = { value ->
                        neededTalkPowerText = value.filter { it.isDigit() }.take(5)
                        errorRes = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !submitting,
                    singleLine = true,
                    isError = talkPowerOutOfRange,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(stringResource(R.string.moderation_channel_talk_power_label)) },
                    supportingText =
                        if (talkPowerOutOfRange) {
                            { Text(stringResource(R.string.moderation_channel_talk_power_range)) }
                        } else {
                            null
                        },
                )
            }
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Check,
                stringResource(R.string.moderation_create_channel_confirm),
                enabled = !submitting && !talkPowerOutOfRange && request.valid(),
                style = FeatureActionStyle.PRIMARY,
                onClick = {
                    submitting = true
                    errorRes = null
                    coroutineScope.launch {
                        try {
                            val outcome = onSubmit(request)
                            if (outcome.status == ControlStatus.ACCEPTED) {
                                onResult(outcome)
                                onDismiss()
                            } else {
                                errorRes = outcome.moderationFeedbackRes(R.string.moderation_channel_created)
                                onResult(outcome)
                            }
                        } finally {
                            submitting = false
                        }
                    }
                },
            )
        },
        dismissButton = {
            FeatureAction(UiIcon.Close, stringResource(R.string.action_cancel), onDismiss, enabled = !submitting)
        },
    )
}
