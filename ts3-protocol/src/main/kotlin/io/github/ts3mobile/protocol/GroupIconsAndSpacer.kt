package io.github.ts3mobile.protocol

data class Ts3GroupInfo(
    val id: Int,
    val name: String,
    val icon: GroupIconRef? = null,
)

sealed interface GroupIconRef {
    data class BuiltIn(val id: Int) : GroupIconRef

    data class Custom(val icon: ServerImage.Icon) : GroupIconRef

    companion object {
        private const val BUILT_IN_MIN = 100L
        private const val BUILT_IN_MAX = 600L

        fun parse(wireId: String): GroupIconRef? {
            if (wireId.length !in 1..11 || wireId.first() == '+' || wireId.any { it != '-' && it !in '0'..'9' }) return null
            val raw = wireId.toLongOrNull() ?: return null
            if (raw == 0L || raw !in Int.MIN_VALUE.toLong()..0xffff_ffffL) return null
            val unsigned = raw and 0xffff_ffffL
            return if (unsigned in BUILT_IN_MIN..BUILT_IN_MAX) {
                BuiltIn(unsigned.toInt())
            } else {
                ServerImage.icon(wireId)?.let(::Custom)
            }
        }
    }
}

enum class ChannelSpacerStyle { LEFT, CENTER, RIGHT, REPEAT }

data class ChannelSpacer(
    val style: ChannelSpacerStyle,
    val label: String,
) {
    companion object {
        private val prefix = Regex("^\\[([cr*]?)spacer[^\\]]*\\](.*)$")

        fun parse(
            name: String,
            parentId: Int,
        ): ChannelSpacer? {
            if (parentId != 0) return null
            val match = prefix.matchEntire(name) ?: return null
            val style =
                when (match.groupValues[1]) {
                    "c" -> ChannelSpacerStyle.CENTER
                    "r" -> ChannelSpacerStyle.RIGHT
                    "*" -> ChannelSpacerStyle.REPEAT
                    else -> ChannelSpacerStyle.LEFT
                }
            return ChannelSpacer(style, match.groupValues[2].trim())
        }
    }
}
