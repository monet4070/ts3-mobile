package io.github.ts3mobile.app.service

import io.github.ts3mobile.protocol.ConnectionPhase

/** Display evidence only. The coordinator retains all transport and retry decisions. */
enum class NetworkCheck { CHECKING, SERVER_REPLIED, NOT_SUBMITTED }

internal enum class RecoveryStep {
    CHECKING,
    STILL_CONNECTED,
    UNVERIFIED,
    WAITING_FOR_NETWORK,
    RECONNECTING,
    RESTORING,
    RETURNED,
    DIFFERENT,
}

/** Snapshot the actual visit before the reconnect engine discards it, never a pending join. */
internal fun TeamSpeakServiceState.channelAtLoss(): Int? =
    if (restoringChannelAfterReconnect || status.phase == ConnectionPhase.RECONNECTING) {
        channelBeforeReconnect
    } else {
        snapshot.currentChannelId?.takeIf { it > 0 }
    }

internal val TeamSpeakServiceState.recoveryStep: RecoveryStep?
    get() {
        if (status.phase == ConnectionPhase.RECONNECTING) {
            return if (statusMessage == UserMessage.WaitingForNetwork) RecoveryStep.WAITING_FOR_NETWORK else RecoveryStep.RECONNECTING
        }
        if (status.phase != ConnectionPhase.CONNECTED) return null
        if (networkCheck == NetworkCheck.CHECKING) return RecoveryStep.CHECKING
        if (restoringChannelAfterReconnect) return RecoveryStep.RESTORING
        val canCompare = channelBeforeReconnect != null && !waitingForVoiceChannel
        return when {
            canCompare && snapshot.currentChannelId != channelBeforeReconnect -> RecoveryStep.DIFFERENT
            networkCheck == NetworkCheck.SERVER_REPLIED -> RecoveryStep.STILL_CONNECTED
            networkCheck == NetworkCheck.NOT_SUBMITTED -> RecoveryStep.UNVERIFIED
            canCompare -> RecoveryStep.RETURNED
            else -> null
        }
    }
