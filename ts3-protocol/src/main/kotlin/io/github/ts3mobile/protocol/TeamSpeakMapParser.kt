package io.github.ts3mobile.protocol

/** Pure mapping helpers kept separate from the socket/session lifecycle. */
internal fun Map<String, String>.toTs3Channel(id: Int): Ts3Channel =
    Ts3Channel(
        id = id,
        parentId = intValue("pid") ?: intValue("cpid") ?: 0,
        orderAfterId = intValue("channel_order") ?: 0,
        name = get("channel_name").orEmpty(),
        clientCount = 0,
        hasPassword = booleanValue("channel_flag_password") ?: false,
        isDefault = booleanValue("channel_flag_default") ?: false,
        topic = get("channel_topic")?.boundedText(1024),
        maxClients = intValue("channel_maxclients")?.takeIf { it >= 0 },
        unlimitedClients = booleanValue("channel_flag_maxclients_unlimited"),
        icon = get("channel_icon_id")?.let(ServerImage::icon),
        neededTalkPower = intValue("channel_needed_talk_power")?.coerceAtLeast(0) ?: 0,
    )

internal fun Ts3Channel.withTeamSpeakUpdates(values: Map<String, String>): Ts3Channel =
    copy(
        parentId = values.intValue("pid") ?: values.intValue("cpid") ?: parentId,
        orderAfterId = values.intValue("channel_order") ?: orderAfterId,
        name = values["channel_name"] ?: name,
        hasPassword = values.booleanValue("channel_flag_password") ?: hasPassword,
        isDefault = values.booleanValue("channel_flag_default") ?: isDefault,
        topic = values["channel_topic"]?.boundedText(1024) ?: topic,
        maxClients = values.intValue("channel_maxclients")?.takeIf { it >= 0 } ?: maxClients,
        unlimitedClients = values.booleanValue("channel_flag_maxclients_unlimited") ?: unlimitedClients,
        icon = if ("channel_icon_id" in values) values["channel_icon_id"]?.let(ServerImage::icon) else icon,
        neededTalkPower = values.intValue("channel_needed_talk_power")?.coerceAtLeast(0) ?: neededTalkPower,
    )

internal fun Ts3Participant.withTeamSpeakUpdates(values: Map<String, String>): Ts3Participant {
    val uid = values["client_unique_identifier"] ?: uniqueIdentifier
    val updatedTalkRequest = values.positiveLongFlag("client_talk_request") ?: talkRequest
    val updatedTalkRequestMessage =
        when {
            "client_talk_request_msg" in values -> values["client_talk_request_msg"].orEmpty().boundedText(256)
            !updatedTalkRequest -> ""
            else -> talkRequestMessage
        }
    return copy(
        nickname = values["client_nickname"] ?: nickname,
        uniqueIdentifier = uid,
        isTalking =
            values.booleanValue("client_flag_talking")
                ?: values.booleanValue("status")
                ?: isTalking,
        isAway = values.booleanValue("client_away") ?: isAway,
        awayMessage = values["client_away_message"]?.boundedText(256) ?: awayMessage,
        isInputMuted = values.booleanValue("client_input_muted") ?: isInputMuted,
        isOutputMuted = values.booleanValue("client_output_muted") ?: isOutputMuted,
        avatar = if ("client_flag_avatar" in values) values.toAvatar(uid) else avatar.takeIf { uid == uniqueIdentifier },
        isPrioritySpeaker = values.booleanValue("client_is_priority_speaker") ?: isPrioritySpeaker,
        talkPower = values.intValue("client_talk_power") ?: talkPower,
        isTalker = values.booleanValue("client_is_talker") ?: isTalker,
        talkRequest = updatedTalkRequest,
        talkRequestMessage = updatedTalkRequestMessage,
        serverGroupIds =
            if ("client_servergroups" in values) {
                values["client_servergroups"].parseGroupIdList()
            } else {
                serverGroupIds
            },
        channelGroupId =
            if ("client_channel_group_id" in values) {
                values.intValue("client_channel_group_id")?.takeIf { it > 0 }
            } else {
                channelGroupId
            },
    )
}

internal fun String?.parseGroupIdList(): List<Int> =
    this
        ?.split(',')
        ?.asSequence()
        ?.mapNotNull { it.trim().toIntOrNull()?.takeIf { id -> id > 0 } }
        ?.distinct()
        ?.take(32)
        ?.toList()
        ?: emptyList()

internal fun Map<String, String>.toAvatar(uid: String): ServerImage.Avatar? = get("client_flag_avatar")?.let { ServerImage.avatar(uid, it) }

private fun Map<String, String>.intValue(key: String): Int? = get(key)?.toIntOrNull()

private fun Map<String, String>.positiveLongFlag(key: String): Boolean? = get(key)?.toLongOrNull()?.let { it > 0L }

private fun Map<String, String>.booleanValue(key: String): Boolean? =
    get(key)?.let {
        when (it) {
            "1" -> true
            "0" -> false
            else -> null
        }
    }
