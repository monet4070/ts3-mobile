import Ts3CoreBindings
import XCTest

@testable import Ts3SessionKit

final class ChannelMicrophoneTests: XCTestCase {
    private func snapshot(power: Int32, talker: Bool = false) -> FfiSessionSnapshot {
        let channel = FfiChannel(
            id: 1, parentId: 0, orderAfterId: 0, name: "", clientCount: 1, hasPassword: false,
            isDefault: true, topic: nil, maxClients: nil, unlimitedClients: nil, icon: nil,
            neededTalkPower: 50
        )
        let own = FfiParticipant(
            id: 10, channelId: 1, nickname: "", isTalking: false, isInputMuted: false,
            isOutputMuted: false, uniqueIdentifier: "", isAway: false, awayMessage: "",
            avatar: nil, isPrioritySpeaker: false, talkPower: power, isTalker: talker,
            talkRequest: false, talkRequestMessage: "", serverGroupIds: [], channelGroupId: nil
        )
        return FfiSessionSnapshot(
            channels: [channel], participants: [own], ownClientId: 10, currentChannelId: 1,
            serverName: nil, serverIcon: nil, serverUid: nil, welcomeMessage: nil,
            serverGroups: [], channelGroups: []
        )
    }

    func testModerationOnlyUsesTheCurrentParticipantInTheCurrentChannel() {
        var mic = ChannelMicrophone()
        XCTAssertTrue(mic.isMuted)
        mic.observe(snapshot(power: 49))
        XCTAssertTrue(mic.isMuted)
        mic.observe(snapshot(power: 50))
        XCTAssertFalse(mic.isMuted)
        mic.observe(snapshot(power: 0, talker: true))
        XCTAssertFalse(mic.isMuted)
        var other = snapshot(power: 100, talker: true)
        other.ownClientId = 11
        mic.observe(other)
        XCTAssertTrue(mic.isMuted)
        other.ownClientId = 10
        other.participants[0].channelId = 2
        mic.observe(other)
        XCTAssertTrue(mic.isMuted)
    }

    func testNoLobbySpeechDuringRecoveryAndUserMuteSurvivesPermissionChanges() {
        var mic = ChannelMicrophone()
        mic.awaitingLogin = true
        var lobby = snapshot(power: -1)
        lobby.channels[0].neededTalkPower = 0
        mic.observe(lobby)
        XCTAssertTrue(mic.isMuted)
        mic.pendingMoves = 1
        mic.awaitingLogin = false
        XCTAssertTrue(mic.isMuted)
        mic.pendingMoves = 0
        XCTAssertFalse(mic.isMuted)
        mic.userMuted = true
        mic.observe(snapshot(power: 0))
        mic.observe(snapshot(power: 100))
        XCTAssertTrue(mic.isMuted)
        mic.userMuted = false
        XCTAssertFalse(mic.isMuted)
        mic.observe(nil)
        XCTAssertTrue(mic.isMuted)
    }
}
