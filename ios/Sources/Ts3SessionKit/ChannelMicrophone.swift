import Ts3CoreBindings

/// Evaluated on snapshot changes. All audio modes use the same effective mute state.
package struct ChannelMicrophone {
    var userMuted = false
    var awaitingLogin = false
    var pendingMoves = 0
    private(set) var allowedByChannel = false

    var isMuted: Bool {
        userMuted || awaitingLogin || pendingMoves > 0 || !allowedByChannel
    }

    mutating func observe(_ snapshot: FfiSessionSnapshot?) {
        allowedByChannel = Self.canSpeak(in: snapshot)
    }

    package static func canSpeak(in snapshot: FfiSessionSnapshot?) -> Bool {
        guard let snapshot, let id = snapshot.currentChannelId, id > 0,
            let channel = snapshot.channels.first(where: { $0.id == id }),
            let own = snapshot.participants.first(where: {
                $0.id == snapshot.ownClientId && $0.channelId == id
            })
        else { return false }
        return channel.neededTalkPower <= 0 || own.isTalker
            || own.talkPower >= channel.neededTalkPower
    }
}
