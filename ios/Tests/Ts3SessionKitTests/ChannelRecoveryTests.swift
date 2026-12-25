import Foundation
import Ts3CoreBindings
import XCTest

@testable import Ts3SessionKit

@MainActor
private final class ScriptedLink: SessionLink {
    var snapshot = makeSnapshot(2)
    var logins: [FfiServerConfig] = []
    var joins: [(Int32, String)] = []
    var online = false
    var nextLogin: FfiSessionSnapshot?
    var onLogin: (() -> Void)?
    var onJoin: (() async -> Void)?
    var rejection: Int32?
    var loginFailure: FfiConnectionStatus?

    static func makeSnapshot(
        _ channel: Int32?, server: String? = "fixture", ids: [Int32] = [1, 2, 3]
    ) -> FfiSessionSnapshot {
        let rooms = ids.map {
            FfiChannel(
                id: $0, parentId: 0, orderAfterId: 0, name: "Room", clientCount: 0,
                hasPassword: $0 == 2, isDefault: $0 == 1, topic: nil, maxClients: nil,
                unlimitedClients: nil, icon: nil, neededTalkPower: 0
            )
        }
        return FfiSessionSnapshot(
            channels: rooms, participants: [], ownClientId: 10, currentChannelId: channel,
            serverName: nil, serverIcon: nil, serverUid: server, welcomeMessage: nil,
            serverGroups: [], channelGroups: []
        )
    }

    func connect(config: FfiServerConfig, identityMaterial: String) async throws
        -> FfiSessionSnapshot
    {
        logins.append(config)
        if let failure = loginFailure {
            loginFailure = nil
            throw FfiError.ConnectionFailed(status: failure)
        }
        online = true
        if let nextLogin { snapshot = nextLogin }
        onLogin?()
        return snapshot
    }

    func joinChannel(channelId: Int32, password: String, timeoutMs: UInt64) async
        -> FfiControlOutcome
    {
        joins.append((channelId, password))
        if let rejection { return FfiControlOutcome(status: .rejected, errorCode: rejection) }
        snapshot.currentChannelId = channelId
        await onJoin?()
        return FfiControlOutcome(status: .accepted, errorCode: nil)
    }

    func currentSnapshot() async -> FfiSessionSnapshot { snapshot }
    func isTransportConnectedSync() -> Bool { online }
    func disconnectForHandoff() async { online = false }
    func disconnect(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        online = false
        return .serverConfirmed
    }
}

@MainActor
final class ChannelRecoveryTests: XCTestCase {
    private let config = FfiServerConfig(
        host: "voice.example.invalid", port: 9987, nickname: "Test", password: "",
        defaultChannelId: 2, channelPassword: "fixture-value"
    )

    private func connect(_ link: ScriptedLink) async throws -> SessionCoordinator {
        let coordinator = SessionCoordinator(
            bridge: VoiceSessionBridge(autoStartAudio: false), link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )
        _ = try await coordinator.connect(config: config, identityMaterial: "fixture")
        return coordinator
    }

    private func waitUntil(_ condition: () -> Bool) async throws {
        let deadline = ContinuousClock.now + .seconds(2)
        while !condition() {
            if ContinuousClock.now >= deadline {
                XCTFail("Session state did not settle")
                throw CancellationError()
            }
            try await Task.sleep(for: .milliseconds(2))
        }
    }

    private func lose(_ link: ScriptedLink, _ coordinator: SessionCoordinator) {
        link.online = false
        coordinator.handleBridgeEvent(
            .statusChanged(
                FfiConnectionStatus(
                    phase: .disconnected, detail: nil, retryable: true, category: .unclassified,
                    serverErrorCode: nil, retryAfterSeconds: nil
                )))
    }

    func testLobbyCallbacksCannotOverwriteRecoveryTarget() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.nextLogin = ScriptedLink.makeSnapshot(1)
        link.onLogin = { [weak coordinator] in
            coordinator?.handleBridgeEvent(.ownChannelMoved(1))
            coordinator?.handleBridgeEvent(.snapshotChanged(ScriptedLink.makeSnapshot(1)))
        }
        lose(link, coordinator)
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(link.logins.count, 2)
        XCTAssertNil(link.logins.last?.defaultChannelId)
        XCTAssertTrue(link.logins.last?.channelPassword.isEmpty == true)
        XCTAssertEqual(link.joins.map(\.0), [2])
        XCTAssertTrue(link.joins.first?.1 == config.channelPassword)
        XCTAssertEqual(coordinator.snapshot?.currentChannelId, 2)
        XCTAssertFalse(coordinator.missedRecoveryTarget)
        XCTAssertTrue(coordinator.channelPassword(for: 2) == config.channelPassword)
        XCTAssertTrue(coordinator.channelPassword(for: 1).isEmpty)
        await coordinator.close()
        XCTAssertTrue(coordinator.channelPassword(for: 2).isEmpty)
    }

    func testRefusedRestoreStaysInLobbyAndForgetsCredential() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.nextLogin = ScriptedLink.makeSnapshot(1)
        link.rejection = 2568
        lose(link, coordinator)
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(coordinator.snapshot?.currentChannelId, 1)
        XCTAssertTrue(coordinator.missedRecoveryTarget)
        XCTAssertEqual(coordinator.connectionStatus.phase, .connected)
        XCTAssertTrue(coordinator.channelPassword(for: 2).isEmpty)
        lose(link, coordinator)
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(link.logins.count, 3)
        XCTAssertEqual(link.joins.count, 1)
        await coordinator.close()
    }

    func testMissingTargetOrDifferentServerNeverReceivesSavedPassword() async throws {
        for landing in [
            ScriptedLink.makeSnapshot(1, ids: [1]),
            ScriptedLink.makeSnapshot(1, server: nil),
            ScriptedLink.makeSnapshot(2, server: "different"),
            ScriptedLink.makeSnapshot(1, server: "different"),
        ] {
            let link = ScriptedLink()
            let coordinator = try await connect(link)
            link.nextLogin = landing
            lose(link, coordinator)
            try await waitUntil { coordinator.snapshot != nil }
            XCTAssertTrue(link.joins.isEmpty)
            XCTAssertTrue(coordinator.channelPassword(for: 2).isEmpty)
            XCTAssertTrue(link.logins.last?.channelPassword.isEmpty == true)
            await coordinator.close()
        }
    }

    func testExternalMoveClearsOldPasswordAndRejectedJoinCannotChangeTarget() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.snapshot = ScriptedLink.makeSnapshot(3)
        coordinator.handleBridgeEvent(.snapshotChanged(link.snapshot))
        try await waitUntil { coordinator.snapshot?.currentChannelId == 3 }
        link.rejection = 781
        let result = await coordinator.joinChannel(2, password: "unused")
        XCTAssertEqual(result.errorCode, 781)
        link.rejection = nil
        link.nextLogin = ScriptedLink.makeSnapshot(1)
        lose(link, coordinator)
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(link.joins.map(\.0), [2, 3])
        XCTAssertTrue(link.joins.last?.1.isEmpty == true)
        XCTAssertEqual(coordinator.snapshot?.currentChannelId, 3)
        await coordinator.close()
    }

    func testDisconnectDuringPendingJoinDiscardsResult() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.onJoin = { [weak coordinator] in _ = await coordinator?.disconnect() }
        let result = await coordinator.joinChannel(3, password: "unused")
        XCTAssertEqual(result.status, .unknown)
        XCTAssertNil(coordinator.snapshot)
        XCTAssertTrue(coordinator.channelPassword(for: 3).isEmpty)
        await coordinator.close()
    }

    func testNetworkWaitResumesAndCanBeCancelled() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        let down = NetworkPathSnapshot(
            satisfied: false, isCellular: false, isWifi: false, isExpensive: false)
        let up = NetworkPathSnapshot(
            satisfied: true, isCellular: false, isWifi: true, isExpensive: false)
        coordinator.handleBridgeEvent(.networkTransition(down, .notSubmitted))
        lose(link, coordinator)
        try await waitUntil { coordinator.reconnectStage == .waitingForNetwork }
        XCTAssertEqual(link.logins.count, 1)
        coordinator.handleBridgeEvent(.networkTransition(up, .notSubmitted))
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(link.logins.count, 2)
        XCTAssertTrue(link.joins.isEmpty)
        coordinator.handleBridgeEvent(.networkTransition(down, .notSubmitted))
        lose(link, coordinator)
        try await waitUntil { coordinator.reconnectStage == .waitingForNetwork }
        _ = await coordinator.disconnect()
        coordinator.handleBridgeEvent(.networkTransition(up, .notSubmitted))
        XCTAssertEqual(coordinator.reconnectStage, .idle)
        XCTAssertEqual(link.logins.count, 2)
        XCTAssertNil(coordinator.snapshot)
        await coordinator.close()
    }

    func testHandoffUsesPreChangeGenerationForOneClonesLimitRetry() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.loginFailure = FfiConnectionStatus(
            phase: .error, detail: nil, retryable: false, category: .clonesLimit,
            serverErrorCode: 521, retryAfterSeconds: nil
        )
        let cellular = NetworkPathSnapshot(
            satisfied: true, isCellular: true, isWifi: false, isExpensive: true)
        coordinator.handleBridgeEvent(.networkTransition(cellular, .unconfirmed))
        try await waitUntil {
            coordinator.snapshot != nil || coordinator.connectionStatus.phase == .error
        }
        XCTAssertEqual(coordinator.connectionStatus.phase, .connected)
        XCTAssertEqual(link.logins.count, 3)
        XCTAssertTrue(link.joins.isEmpty)
        await coordinator.close()
    }

    func testConfirmedManualJoinReplacesBookmarkCredentialAndOnlyOnTheOriginalEndpoint()
        async throws
    {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        let result = await coordinator.joinChannel(3, password: "another-fixture")
        XCTAssertEqual(result.status, .accepted)
        XCTAssertEqual(coordinator.bookmarkChannel(host: config.host, port: config.port), 3)
        XCTAssertNil(coordinator.bookmarkChannel(host: config.host, port: 9999))
        XCTAssertTrue(coordinator.channelPassword(for: 2).isEmpty)
        link.nextLogin = ScriptedLink.makeSnapshot(1)
        lose(link, coordinator)
        try await waitUntil { coordinator.snapshot != nil }
        XCTAssertEqual(link.joins.map(\.0), [3, 3])
        XCTAssertTrue(link.joins.last?.1 == "another-fixture")
        await coordinator.close()
    }

    func testTerminalLoginFailureClearsRecoveryAndStopsAttempts() async throws {
        let link = ScriptedLink()
        let coordinator = try await connect(link)
        link.loginFailure = FfiConnectionStatus(
            phase: .error, detail: nil, retryable: false, category: .invalidPassword,
            serverErrorCode: 520, retryAfterSeconds: nil
        )
        lose(link, coordinator)
        try await waitUntil { coordinator.connectionStatus.phase == .error }
        XCTAssertEqual(coordinator.connectionStatus.serverErrorCode, 520)
        XCTAssertEqual(coordinator.reconnectStage, .idle)
        XCTAssertEqual(link.logins.count, 2)
        XCTAssertTrue(coordinator.channelPassword(for: 2).isEmpty)
        XCTAssertNil(coordinator.snapshot)
        await coordinator.close()
    }
}
