package io.github.ts3mobile.audio.opus

import android.media.AudioDeviceInfo

internal class RouterTestPlatform(var available: List<AudioRouteOption>) : AudioRoutePlatform {
    var inputs = emptyList<AudioInputOption>()
    var changed: () -> Unit = {}
    var noisy: () -> Unit = {}
    var beforeSelect: () -> Unit = {}
    var accept = true
    var queryFailure: RuntimeException? = null
    var failure: RuntimeException? = null
    var callActive = false
    val selections = mutableListOf<Int>()
    val selectedInputs = mutableListOf<Int>()
    val callRequests = mutableListOf<Int>()

    override fun routes(): List<AudioRouteOption> {
        queryFailure?.let { throw it }
        return listOf(AudioRoutingState.SystemRoute) + available
    }

    override fun inputRoutes() = listOf(AudioInputRouting.Automatic) + inputs

    override fun start(
        onDevicesChanged: () -> Unit,
        onBecomingNoisy: () -> Unit,
    ) {
        changed = onDevicesChanged
        noisy = onBecomingNoisy
    }

    override fun isAvailable(routeId: Int): Boolean {
        beforeSelect()
        selections += routeId
        failure?.let { throw it }
        return accept && routes().any { it.id == routeId }
    }

    override fun preferredOutput(routeId: Int): AudioDeviceInfo? = null

    override fun canReuseBluetoothCall(routeId: Int): Boolean = callActive && callRequests.lastOrNull() == routeId

    override fun selectBluetoothCall(routeId: Int): Boolean {
        callActive = true
        callRequests += routeId
        return accept
    }

    override fun clearBluetoothCall() {
        callActive = false
    }

    override fun preferredInput(routeId: Int): AudioDeviceInfo? = null

    override fun inputDevice(id: Int): AudioDeviceInfo? {
        selectedInputs += id
        return null
    }

    override fun stop() = Unit

    fun change(routes: List<AudioRouteOption>) {
        available = routes
        changed()
    }
}
