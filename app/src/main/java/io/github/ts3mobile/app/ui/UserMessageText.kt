package io.github.ts3mobile.app.ui

import android.content.Context
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.RECOMMENDED_RETRY_WAIT_SECONDS
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.UserMessage
import io.github.ts3mobile.audio.opus.AudioRouteKind
import io.github.ts3mobile.audio.opus.AudioRouteOption
import io.github.ts3mobile.audio.opus.AudioRoutingError
import io.github.ts3mobile.audio.opus.AudioRoutingErrorKind
import io.github.ts3mobile.protocol.ConnectionFailureCategory

/**
 * Resolves service-layer messages against the active locale. This is the only
 * place that turns a [UserMessage] into text, so the notification builder and
 * the Compose tree cannot drift apart.
 */
fun UserMessage.resolve(context: Context): String =
    when (this) {
        UserMessage.IdentityMaintenance -> context.getString(R.string.status_identity_maintenance)
        UserMessage.BoundIdentityMissing -> context.getString(R.string.status_bound_identity_missing)
        UserMessage.BoundIdentityUnreadable -> context.getString(R.string.status_bound_identity_unreadable)
        UserMessage.PreviousSessionBusy -> context.getString(R.string.status_previous_session_busy)
        UserMessage.NotConnected -> context.getString(R.string.status_not_connected)
        UserMessage.SessionExpired -> context.getString(R.string.status_session_expired)
        UserMessage.WaitingForNetwork -> context.getString(R.string.status_waiting_for_network)
        is UserMessage.ConnectionInterrupted ->
            context.withOptionalCause(
                cause,
                R.string.status_connection_interrupted,
                R.string.status_connection_interrupted_cause,
            )

        is UserMessage.ReconnectFailed ->
            context.withOptionalCause(
                cause,
                R.string.status_reconnect_failed,
                R.string.status_reconnect_failed_cause,
            )

        is UserMessage.ReconnectScheduled ->
            context.getString(R.string.status_reconnect_scheduled, seconds, attempt)

        is UserMessage.Reconnecting -> context.getString(R.string.status_reconnecting_attempt, attempt)
        is UserMessage.HandoffIdentityWait -> context.getString(R.string.status_handoff_identity_wait, seconds)
        UserMessage.ConnectionLimitWait -> context.connectionLimitGuidance()
        is UserMessage.ChannelJoinFailed -> context.getString(R.string.channel_join_failed, cause)
        UserMessage.ChannelTargetChanged -> context.getString(R.string.channel_target_changed)
        is UserMessage.ChannelRestoreFailed -> context.getString(R.string.channel_restore_failed, cause)
        UserMessage.ChannelMoveNotSubmitted -> context.getString(R.string.channel_move_not_submitted)
        is UserMessage.ChannelMoveUnconfirmed -> context.getString(R.string.channel_move_unconfirmed)
        UserMessage.MicrophonePermissionForContinuous ->
            context.getString(R.string.microphone_permission_continuous)

        UserMessage.MicrophonePermissionMissing -> context.getString(R.string.microphone_permission_missing)
        UserMessage.MicrophonePermissionForVoice -> context.getString(R.string.microphone_permission_voice)
        UserMessage.MicrophoneResumeInApp -> context.getString(R.string.microphone_resume_in_app)
        UserMessage.MicrophoneTrialReleaseFailed -> context.getString(R.string.microphone_trial_failed)
        is UserMessage.MicrophoneFailed -> context.getString(R.string.microphone_failed, cause)
        is UserMessage.AudioRouting -> error.resolve(context)
    }

/** A categorized refusal must not fall back to the server's technical wording. */
internal fun TeamSpeakServiceState.resolveStatusText(context: Context): String? {
    statusMessage?.let { return it.resolve(context) }
    return when (status.category) {
        ConnectionFailureCategory.CLONES_LIMIT -> context.connectionLimitGuidance()
        ConnectionFailureCategory.INSUFFICIENT_IDENTITY_SECURITY_LEVEL ->
            context.getString(R.string.status_security_level_too_low)
        ConnectionFailureCategory.BANNED -> context.getString(R.string.status_banned)
        ConnectionFailureCategory.UNCLASSIFIED -> status.detail
    }
}

private fun Context.connectionLimitGuidance(): String =
    listOf(
        getString(R.string.status_clones_limit_unavailable),
        getString(R.string.status_clones_limit_explanation),
        getString(R.string.status_clones_limit_manual_wait, RECOMMENDED_RETRY_WAIT_SECONDS),
        getString(R.string.status_clones_limit_manual_retry),
        getString(R.string.status_clones_limit_exit_guidance),
    ).joinToString("\n\n")

/** Names an audio route, appending the platform device name when one is known. */
fun AudioRouteOption.resolveLabel(context: Context): String {
    val kindLabel =
        context.getString(
            when {
                bluetoothCall -> R.string.audio_device_bluetooth_call_option
                leAudio -> R.string.audio_device_bluetooth_le
                else -> kind.labelId()
            },
        )
    val name = deviceName?.takeIf { it.isNotBlank() && !it.equals(kindLabel, ignoreCase = true) }
    return name?.let { context.getString(R.string.audio_route_with_device, kindLabel, it) } ?: kindLabel
}

internal fun AudioRoutingError.resolve(context: Context): String =
    when (kind) {
        AudioRoutingErrorKind.DEVICE_UNAVAILABLE -> context.getString(R.string.audio_route_unavailable)
        AudioRoutingErrorKind.SWITCH_FAILED ->
            context.getString(R.string.audio_route_switch_failed, cause.orEmpty())

        AudioRoutingErrorKind.SWITCH_DENIED -> context.getString(R.string.audio_route_switch_denied)
        AudioRoutingErrorKind.DEVICE_DISCONNECTED -> context.getString(R.string.audio_route_disconnected)
        AudioRoutingErrorKind.BLUETOOTH_ROUTE_LOST -> context.getString(R.string.audio_route_bluetooth_lost)
    }

internal fun AudioRouteKind.labelId(): Int =
    when (this) {
        AudioRouteKind.SYSTEM -> R.string.audio_route_system
        AudioRouteKind.EARPIECE -> R.string.audio_route_earpiece
        AudioRouteKind.SPEAKER -> R.string.audio_route_speaker
        AudioRouteKind.WIRED -> R.string.audio_route_wired
        AudioRouteKind.BLUETOOTH -> R.string.audio_route_bluetooth
        AudioRouteKind.USB -> R.string.audio_route_usb
        AudioRouteKind.OTHER -> R.string.audio_route_other
    }

private fun Context.withOptionalCause(
    cause: String?,
    plainId: Int,
    withCauseId: Int,
): String = cause?.let { getString(withCauseId, it) } ?: getString(plainId)
