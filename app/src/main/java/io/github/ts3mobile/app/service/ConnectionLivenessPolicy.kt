package io.github.ts3mobile.app.service

/**
 * Fixed budgets and closed failure details for local and post-switch checks.
 *
 * Details are constants, never formatted text, so the diagnostics layer can map
 * them to a closed category without ever storing protocol or network payloads.
 */
internal object ConnectionLivenessPolicy {
    /**
     * Hold a live session across break-before-make handoffs (for example Wi-Fi
     * teardown before Android brings up cellular data) while leaving room for
     * [PROBE_TIMEOUT_MS] inside standard server and transport idle timeouts.
     */
    const val DEFAULT_NETWORK_LOSS_GRACE_MS = 8_000L

    /**
     * Upper bound for the single control round trip that decides whether a
     * session survived a default-network switch. The probe never runs longer
     * than this, and the coordinator discards its result if the listener was
     * replaced or the user disconnected first.
     */
    const val PROBE_TIMEOUT_MS = 5_000L
    const val PROBE_RETRY_DELAY_MS = 100L

    /** The default network dropped while a session was established. */
    const val NETWORK_LOST_DETAIL = "network connection lost"

    /** The default network changed and the session failed the bounded liveness check. */
    const val NETWORK_SWITCH_UNVERIFIED_DETAIL = "network switched and the session did not respond"

    /** The protocol transport closed without a failure callback. */
    const val TRANSPORT_LOST_DETAIL = "TeamSpeak transport is disconnected"
}
