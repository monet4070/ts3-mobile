package io.github.ts3mobile.protocol

internal class Ts3jGroupMetadata {
    data class View(val groups: Map<Int, Ts3GroupInfo>, val icons: Map<Int, GroupIconRef>)

    private val groups = linkedMapOf<Int, Ts3GroupInfo>()
    private var lastView: View? = null

    @Synchronized
    fun record(group: Ts3GroupInfo) {
        if ((groups.size < MAX_GROUPS || group.id in groups) && groups.put(group.id, group) != group) {
            lastView = null
        }
    }

    @Synchronized
    fun view(): View =
        lastView ?: View(
            groups.toMap(),
            groups.values.mapNotNull { group -> group.icon?.let { group.id to it } }.toMap(),
        ).also { lastView = it }

    private companion object {
        const val MAX_GROUPS = 256
    }
}
