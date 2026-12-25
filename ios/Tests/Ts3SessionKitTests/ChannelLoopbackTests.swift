import Foundation
import Ts3CoreBindings
import XCTest

@testable import Ts3SessionKit

/// Opt in only with a fresh, dedicated local server. This test never accepts a remote host.
@MainActor
final class ChannelLoopbackTests: XCTestCase {
    private func coordinator() -> SessionCoordinator {
        SessionCoordinator(
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [5_000]), autoStartAudio: false
        )
    }

    private func login(_ session: SessionCoordinator, port: UInt16, name: String) async throws {
        let config = FfiServerConfig(
            host: "127.0.0.1", port: port, nickname: name, password: "",
            defaultChannelId: nil, channelPassword: ""
        )
        let material = try await generateIdentityAsync(securityLevel: 10)
        _ = try await session.connect(config: config, identityMaterial: material)
    }

    private func waitFor(_ step: String, _ condition: () -> Bool) async throws {
        let deadline = ContinuousClock.now + .seconds(16)
        while !condition() {
            if ContinuousClock.now >= deadline {
                XCTFail("Timed out waiting for \(step)")
                throw CancellationError()
            }
            try await Task.sleep(for: .milliseconds(25))
        }
    }

    func testProtectedChannelRecovery() async throws {
        guard let value = ProcessInfo.processInfo.environment["TS3_CHANNEL_LOOPBACK_PORT"] else {
            throw XCTSkip("Requires a disposable TeamSpeak server on the local machine")
        }
        let port = try XCTUnwrap(UInt16(value))
        guard port > 0 else { return XCTFail("Invalid loopback port") }
        let owner = coordinator()
        let visitor = coordinator()
        do {
            try await exercise(owner: owner, visitor: visitor, port: port)
        } catch {
            await visitor.close()
            await owner.close()
            throw error
        }
        let first = await visitor.disconnect()
        let second = await owner.disconnect()
        await visitor.close()
        await owner.close()
        XCTAssertEqual(first, .serverConfirmed)
        XCTAssertEqual(second, .serverConfirmed)
    }

    private func exercise(owner: SessionCoordinator, visitor: SessionCoordinator, port: UInt16)
        async throws
    {
        try await login(owner, port: port, name: "RoomOwner")
        let lobby = try XCTUnwrap(owner.snapshot?.currentChannelId)
        let password = UUID().uuidString
        let created = await owner.bridge.createTemporaryChannel(
            FfiCreateChannelRequest(
                name: "RecoveryRoom", parentChannelId: 0, password: password,
                topic: "", neededTalkPower: 10
            )
        )
        XCTAssertEqual(created.status, .accepted)
        try await waitFor("owner entering room") {
            guard let channel = owner.snapshot?.currentChannelId else { return false }
            return channel != lobby
        }
        let target = try XCTUnwrap(owner.snapshot?.currentChannelId)
        try await login(visitor, port: port, name: "RoomVisitor")
        guard let uid = visitor.snapshot?.serverUid, !uid.isEmpty else {
            return XCTFail("Missing virtual server UID on first login")
        }
        let channel = try XCTUnwrap(visitor.snapshot?.channels.first { $0.id == target })
        XCTAssertTrue(channel.hasPassword)
        XCTAssertEqual(channel.neededTalkPower, 10)
        let denied = await visitor.joinChannel(target)
        XCTAssertEqual(denied.status, .rejected)
        XCTAssertEqual(denied.errorCode, 781)
        XCTAssertEqual(visitor.snapshot?.currentChannelId, lobby)
        let joined = await visitor.joinChannel(target, password: password)
        XCTAssertEqual(joined.status, .accepted)
        XCTAssertEqual(visitor.snapshot?.currentChannelId, target)
        XCTAssertFalse(ChannelMicrophone.canSpeak(in: visitor.snapshot))
        XCTAssertTrue(visitor.channelPassword(for: target) == password)

        // Inject only the handoff result. Logout, new handshake, subscriptions, move
        // and all following membership and permission changes use the live transport.
        let path = NetworkPathSnapshot(
            satisfied: true, isCellular: true, isWifi: false, isExpensive: true)
        visitor.handleBridgeEvent(.networkTransition(path, .unconfirmed))
        XCTAssertNil(visitor.snapshot)
        try await waitFor("new login") {
            visitor.snapshot != nil || visitor.connectionStatus.phase == .error
        }
        XCTAssertEqual(visitor.connectionStatus.phase, .connected)
        XCTAssertTrue(visitor.snapshot?.serverUid == uid)
        XCTAssertTrue(visitor.snapshot?.channels.contains { $0.id == target } == true)
        guard visitor.snapshot?.currentChannelId == target else {
            return XCTFail("Restore did not reach the expected channel")
        }
        XCTAssertFalse(visitor.missedRecoveryTarget)
        XCTAssertTrue(visitor.channelPassword(for: target) == password)
        let id = try XCTUnwrap(visitor.snapshot?.ownClientId)
        let peer = try XCTUnwrap(visitor.snapshot?.participants.first { $0.id == id })
        try await waitFor("new channel membership") {
            owner.snapshot?.participants.contains { $0.id == id && $0.channelId == target } == true
        }
        let request = await visitor.bridge.updateTalkPowerRequest(
            FfiTalkPowerRequest(requested: true, message: "")
        )
        XCTAssertEqual(request.status, .accepted)
        try await waitFor("talk request") {
            owner.snapshot?.participants.first(where: { $0.id == id })?.talkRequest == true
        }
        let grant = await owner.bridge.setClientTalker(
            FfiTalkerGrantRequest(clientId: id, expectedUid: peer.uniqueIdentifier, grant: true)
        )
        XCTAssertEqual(grant.status, .accepted)
        try await waitFor("talker grant") { ChannelMicrophone.canSpeak(in: visitor.snapshot) }
        let back = await visitor.joinChannel(lobby)
        XCTAssertEqual(back.status, .accepted)
        XCTAssertEqual(visitor.snapshot?.currentChannelId, lobby)
        XCTAssertTrue(visitor.channelPassword(for: target).isEmpty)
    }
}
