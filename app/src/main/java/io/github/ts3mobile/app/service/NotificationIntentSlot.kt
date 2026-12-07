package io.github.ts3mobile.app.service

/** Owns the cancellable action for a single notification slot. */
internal class NotificationIntentSlot<T : Any>(
    private val create: (String) -> T,
    private val cancel: (T) -> Unit,
) {
    private var current: Pair<String, T>? = null

    fun get(token: String): T = publish(token) {}

    fun publish(
        token: String,
        post: (T) -> Unit,
    ): T {
        current?.takeIf { it.first == token }?.let {
            post(it.second)
            return it.second
        }
        val next = create(token)
        try {
            post(next)
        } catch (error: Throwable) {
            cancel(next)
            throw error
        }
        clear()
        current = token to next
        return next
    }

    fun clear() {
        val replaced = current
        current = null
        replaced?.let { cancel(it.second) }
    }
}
