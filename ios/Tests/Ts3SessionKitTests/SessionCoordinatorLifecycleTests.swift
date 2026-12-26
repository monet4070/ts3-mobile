import Foundation
import Ts3AudioKit
import Ts3CoreBindings
import XCTest

@testable import Ts3SessionKit

private actor LinkGate {
    private var continuation: CheckedContinuation<Void, Never>?
    private var waiting = false

    func wait() async {
        waiting = true
        await withCheckedContinuation { continuation = $0 }
    }

    func resume() {
        continuation?.resume()
        continuation = nil
    }

    func isWaiting() -> Bool { waiting }
}

@MainActor
private final class LifecycleLink: SessionLink {
    var snapshot = LifecycleLink.makeSnapshot(channel: 1, server: "server-a")
    var online = false
    var connectCalls = 0
    var disconnectHook: (() async -> Void)?
    var disconnectCalls = 0
    var handoffDisconnectCalls = 0
    var connectHook: (() async throws -> Void)?
    var connectError: Error?

    static func makeSnapshot(channel: Int32?, server: String) -> FfiSessionSnapshot {
        FfiSessionSnapshot(
            channels: [
                FfiChannel(
                    id: 1, parentId: 0, orderAfterId: 0, name: "Lobby", clientCount: 0,
                    hasPassword: false, isDefault: true, topic: nil, maxClients: nil,
                    unlimitedClients: nil, icon: nil, neededTalkPower: 0
                ),
                FfiChannel(
                    id: 2, parentId: 0, orderAfterId: 0, name: "Round", clientCount: 0,
                    hasPassword: false, isDefault: false, topic: nil, maxClients: nil,
                    unlimitedClients: nil, icon: nil, neededTalkPower: 0
                ),
            ],
            participants: [],
            ownClientId: 10,
            currentChannelId: channel,
            serverName: server,
            serverIcon: nil,
            serverUid: server,
            welcomeMessage: nil,
            serverGroups: [],
            channelGroups: []
        )
    }

    func connect(
        config: FfiServerConfig,
        identityMaterial: String
    ) async throws -> FfiSessionSnapshot {
        connectCalls += 1
        if let connectError {
            self.connectError = nil
            throw connectError
        }
        let hook = connectHook
        connectHook = nil
        if let hook { try await hook() }
        online = true
        return snapshot
    }

    func currentSnapshot() async -> FfiSessionSnapshot { snapshot }

    func joinChannel(
        channelId: Int32,
        password: String,
        timeoutMs: UInt64
    ) async -> FfiControlOutcome {
        snapshot.currentChannelId = channelId
        return FfiControlOutcome(status: .accepted, errorCode: nil)
    }

    func disconnect(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        disconnectCalls += 1
        let hook = disconnectHook
        disconnectHook = nil
        await hook?()
        online = false
        return .serverConfirmed
    }

    func disconnectForHandoff() async {
        handoffDisconnectCalls += 1
        online = false
    }

    func isTransportConnectedSync() -> Bool { online }
}

@MainActor
final class SessionCoordinatorLifecycleTests: XCTestCase {
    private let configA = FfiServerConfig(
        host: "a.example.invalid", port: 9987, nickname: "Fixture",
        password: "", defaultChannelId: nil, channelPassword: ""
    )
    private let configB = FfiServerConfig(
        host: "b.example.invalid", port: 9987, nickname: "Fixture",
        password: "", defaultChannelId: nil, channelPassword: ""
    )

    private func makeCoordinator(_ link: LifecycleLink) -> SessionCoordinator {
        SessionCoordinator(
            bridge: VoiceSessionBridge(autoStartAudio: false),
            link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )
    }

    private func emitMessageAndPoke(_ coordinator: SessionCoordinator, from owner: UInt64? = nil) {
        coordinator.handleBridgeEvent(
            .textMessage(
                FfiTextMessageEvent(
                    targetMode: 1, invokerId: 2, invokerName: "Sam",
                    invokerUid: "sam-uid", targetClientId: nil, message: "hello from old server"
                )
            ), from: owner ?? coordinator.connectionEpoch
        )
        coordinator.handleBridgeEvent(
            .poke(
                FfiPokeEvent(invokerId: 2, invokerName: "Sam", invokerUid: "sam-uid", message: "poke")
            ), from: owner ?? coordinator.connectionEpoch
        )
    }

    private func waitUntilWaiting(_ gate: LinkGate) async throws {
        let deadline = ContinuousClock.now + .seconds(2)
        while !(await gate.isWaiting()) {
            if ContinuousClock.now >= deadline {
                XCTFail("Connect did not reach the link gate")
                throw CancellationError()
            }
            try await Task.sleep(for: .milliseconds(2))
        }
    }

    func testSwitchingOrDisconnectingClearsMessagesPokesAndDisconnectsOldTransport() async throws {
        let link = LifecycleLink()
        let coordinator = makeCoordinator(link)
        _ = try await coordinator.connect(config: configA, identityMaterial: "fixture")
        let oldOwner = coordinator.connectionEpoch
        emitMessageAndPoke(coordinator)
        XCTAssertEqual(coordinator.messages.count, 1)
        XCTAssertEqual(coordinator.pokes.count, 1)
        XCTAssertTrue(link.online)

        link.snapshot = LifecycleLink.makeSnapshot(channel: 2, server: "server-b")
        _ = try await coordinator.connect(config: configB, identityMaterial: "fixture")
        emitMessageAndPoke(coordinator, from: oldOwner)
        XCTAssertEqual(coordinator.messages.count, 0)
        XCTAssertEqual(coordinator.pokes.count, 0)
        XCTAssertEqual(coordinator.snapshot?.serverUid, "server-b")
        XCTAssertEqual(link.connectCalls, 2)
        XCTAssertEqual(link.disconnectCalls, 1)
        XCTAssertTrue(link.online)

        emitMessageAndPoke(coordinator)
        _ = await coordinator.disconnect()
        XCTAssertEqual(coordinator.messages.count, 0)
        XCTAssertEqual(coordinator.pokes.count, 0)
        XCTAssertNil(coordinator.snapshot)
        XCTAssertFalse(link.online)
        XCTAssertEqual(link.disconnectCalls, 2)
        await coordinator.close()
    }

    func testCancelledConnectExplicitlyDisconnectsLateTransport() async throws {
        let link = LifecycleLink()
        let coordinator = makeCoordinator(link)
        _ = try await coordinator.connect(config: configA, identityMaterial: "fixture")
        emitMessageAndPoke(coordinator)

        let gate = LinkGate()
        link.snapshot = LifecycleLink.makeSnapshot(channel: 2, server: "server-b")
        link.connectHook = { await gate.wait() }
        let connecting = Task { try await coordinator.connect(config: configB, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        connecting.cancel()
        await gate.resume()

        do {
            _ = try await connecting.value
            XCTFail("Cancelled connect must not succeed")
        } catch is CancellationError {
            // Expected.
        }
        XCTAssertFalse(link.online)
        XCTAssertNil(coordinator.snapshot)
        XCTAssertTrue(coordinator.messages.isEmpty)
        XCTAssertTrue(coordinator.pokes.isEmpty)
        XCTAssertGreaterThanOrEqual(link.disconnectCalls, 2)
        await coordinator.close()
    }

    func testDisconnectDuringPendingConnectTearsDownLateLinkTransport() async throws {
        let link = LifecycleLink()
        let coordinator = makeCoordinator(link)
        _ = try await coordinator.connect(config: configA, identityMaterial: "fixture")

        let gate = LinkGate()
        link.snapshot = LifecycleLink.makeSnapshot(channel: 2, server: "server-b")
        link.connectHook = { await gate.wait() }
        let connecting = Task { try await coordinator.connect(config: configB, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        _ = await coordinator.disconnect()
        await gate.resume()

        do {
            _ = try await connecting.value
            XCTFail("Stale connect must not succeed after disconnect")
        } catch is CancellationError {
            // Expected.
        }
        XCTAssertFalse(link.online)
        XCTAssertNil(coordinator.snapshot)
        XCTAssertGreaterThanOrEqual(link.disconnectCalls, 2)
        await coordinator.close()
    }
    func testFirstRetryableConnectFailureKeepsNetworkObservationAndWaitsForNetwork() async throws {
        let link = LifecycleLink()
        link.connectError = FfiError.ConnectionFailed(
            status: FfiConnectionStatus(
                phase: .error,
                detail: "offline",
                retryable: true,
                category: .unclassified,
                serverErrorCode: nil,
                retryAfterSeconds: nil
            )
        )
        let audio = LifecycleAudioEngine()
        let network = LifecycleNetworkObserver()
        network.initialPath = NetworkPathSnapshot(
            satisfied: false, isCellular: false, isWifi: false, isExpensive: false
        )
        let pipeline = VoiceReceivePipeline()
        let bridge = VoiceSessionBridge(
            receivePipeline: pipeline,
            audioEngine: AppleVoiceAudioEngine(receivePipeline: pipeline),
            audioControl: audio,
            client: LifecycleClient(),
            networkObserver: network,
            autoStartAudio: false
        )
        let coordinator = SessionCoordinator(
            bridge: bridge,
            link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )

        do {
            _ = try await coordinator.connect(config: configA, identityMaterial: "fixture")
            XCTFail("First connect should fail retryable")
        } catch {
            // Expected retryable failure; recovery should wait for network.
        }

        let deadline = ContinuousClock.now + .seconds(2)
        while coordinator.reconnectStage != ReconnectStage.waitingForNetwork && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(2))
        }
        XCTAssertEqual(coordinator.reconnectStage, ReconnectStage.waitingForNetwork)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertEqual(link.connectCalls, 1)

        network.emit(
            NetworkPathSnapshot(satisfied: true, isCellular: false, isWifi: true, isExpensive: false)
        )
        let reconnectDeadline = ContinuousClock.now + .seconds(2)
        while coordinator.connectionStatus.phase != FfiConnectionPhase.connected
            && ContinuousClock.now < reconnectDeadline
        {
            try await Task.sleep(for: .milliseconds(2))
        }
        XCTAssertEqual(coordinator.connectionStatus.phase, FfiConnectionPhase.connected)
        XCTAssertEqual(link.connectCalls, 2)
        await coordinator.close()
    }

}
extension SessionCoordinatorLifecycleTests {
    func testDisconnectWhileReplacingPreventsNewLogin() async throws {
        let link = LifecycleLink()
        let c = makeCoordinator(link)
        _ = try await c.connect(config: configA, identityMaterial: "fixture")
        let gate = LinkGate()
        link.disconnectHook = { await gate.wait() }
        let changing = Task { try await c.connect(config: configB, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        _ = await c.disconnect()
        await gate.resume()
        do {
            _ = try await changing.value
            XCTFail("Superseded replacement must be cancelled")
        } catch is CancellationError {}
        XCTAssertFalse(link.online)
        XCTAssertEqual(link.connectCalls, 1)
        await c.close()
    }

    func testLateMessageAndPokeAfterDisconnectAreIgnored() async throws {
        let link = LifecycleLink()
        let c = makeCoordinator(link)
        _ = try await c.connect(config: configA, identityMaterial: "fixture")
        _ = await c.disconnect()
        emitMessageAndPoke(c)
        XCTAssertTrue(c.messages.isEmpty && c.pokes.isEmpty)
        await c.close()
    }
}
