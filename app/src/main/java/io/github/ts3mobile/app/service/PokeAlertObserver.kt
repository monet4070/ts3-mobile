package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.chat.ChatState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Dispatches each new poke once and clears system notifications on foreground or session end. */
internal class PokeAlertObserver(
    scope: CoroutineScope,
    chat: StateFlow<ChatState>,
    private val showAlert: () -> Unit = {},
    private val clearAlert: () -> Unit,
    private val onPoke: (visible: StateFlow<Boolean>) -> Unit = { visible -> if (!visible.value) showAlert() },
) : AutoCloseable {
    private val visible = MutableStateFlow(false)

    // Keep a pending clear even when a brief foreground visit is conflated with a return to background.
    private val foregroundVisits = MutableStateFlow(0L)
    private val watch =
        scope.launch {
            var handled: Pair<Long, Long>? = null
            var clearedThroughVisit = 0L
            val pokeKeys =
                chat.map { state -> state.scope?.let { session -> state.pokeNotice?.let { session to it.id } } }.distinctUntilChanged()
            try {
                combine(pokeKeys, foregroundVisits) { key, visit -> key to visit }.collect { (key, visit) ->
                    if (key == null || visible.value || visit != clearedThroughVisit) {
                        clearAlert()
                        clearedThroughVisit = visit
                    }
                    if (key != null && key != handled) {
                        ensureActive()
                        val latest = chat.value
                        if (latest.scope != key.first || latest.pokeNotice?.id != key.second) return@collect
                        handled = key
                        onPoke(visible)
                    }
                }
            } finally {
                clearAlert()
            }
        }

    fun setAppVisible(foreground: Boolean) {
        visible.value = foreground
        if (foreground) foregroundVisits.update { it + 1 }
    }

    override fun close() {
        watch.cancel()
    }
}
