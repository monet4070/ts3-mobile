import Foundation
import Ts3AudioKit
import Ts3CoreBindings
import XCTest

@testable import Ts3SessionKit

private struct FixtureAudioError: Error {}

private actor AsyncGate {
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

final class LifecycleClient: FfiTs3Client, @unchecked Sendable {
    private let lock = NSLock()
    private var handlers: [@Sendable () async throws -> FfiSessionSnapshot] = []
    private var transportConnected = false
    private var snapshot = LifecycleClient.makeSnapshot(1)
    private var disconnectCount = 0
    private var closeCount = 0

    init() {
        super.init(noHandle: FfiTs3Client.NoHandle())
    }

    required init(unsafeFromHandle handle: UInt64) {
        super.init(unsafeFromHandle: handle)
    }

    static func makeSnapshot(_ channel: Int32?) -> FfiSessionSnapshot {
        FfiSessionSnapshot(
            channels: [
                FfiChannel(
                    id: 1, parentId: 0, orderAfterId: 0, name: "Lobby", clientCount: 1,
                    hasPassword: false, isDefault: true, topic: nil, maxClients: nil,
                    unlimitedClients: nil, icon: nil, neededTalkPower: 0
                )
            ],
            participants: [
                FfiParticipant(
                    id: 10, channelId: 1, nickname: "Fixture", isTalking: false,
                    isInputMuted: false, isOutputMuted: false, uniqueIdentifier: "fixture-uid",
                    isAway: false, awayMessage: "", avatar: nil, isPrioritySpeaker: false,
                    talkPower: 0, isTalker: true, talkRequest: false, talkRequestMessage: "",
                    serverGroupIds: [], channelGroupId: nil
                )
            ],
            ownClientId: 10,
            currentChannelId: channel,
            serverName: "Fixture",
            serverIcon: nil,
            serverUid: "fixture-server",
            welcomeMessage: nil,
            serverGroups: [],
            channelGroups: []
        )
    }

    func enqueueConnect(_ handler: @escaping @Sendable () async throws -> FfiSessionSnapshot) {
        lock.withLock { handlers.append(handler) }
    }

    override func connect(
        config: FfiServerConfig,
        identityMaterial: String
    ) async throws -> FfiSessionSnapshot {
        let handler = lock.withLock { handlers.isEmpty ? nil : handlers.removeFirst() }
        let next = try await (handler?() ?? Self.makeSnapshot(1))
        lock.withLock {
            snapshot = next
            transportConnected = true
        }
        return next
    }

    override func disconnectBounded(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        lock.withLock {
            disconnectCount += 1
            transportConnected = false
        }
        return .serverConfirmed
    }

    override func close() async {
        lock.withLock {
            closeCount += 1
            transportConnected = false
        }
    }

    override func isTransportConnectedSync() -> Bool {
        lock.withLock { transportConnected }
    }

    override func currentSnapshot() async -> FfiSessionSnapshot {
        lock.withLock { snapshot }
    }

    override func joinChannel(
        channelId: Int32,
        password: String,
        timeoutMs: UInt64
    ) async -> FfiControlOutcome {
        FfiControlOutcome(status: .accepted, errorCode: nil)
    }

    override func trySendVoiceEndMarker(codec: FfiOpusCodec) -> FfiVoiceSubmission { .queued }

    override func trySendVoiceFrame(codec: FfiOpusCodec, encodedData: Data) -> FfiVoiceSubmission {
        .queued
    }

    var disconnectCalls: Int { lock.withLock { disconnectCount } }
    var closeCalls: Int { lock.withLock { closeCount } }
    var connected: Bool { lock.withLock { transportConnected } }
}

final class LifecycleAudioEngine: VoiceAudioEngineControlling, @unchecked Sendable {
    private let lock = NSLock()
    var startError: Error?
    private var running = false
    private var startCount = 0
    private var stopCount = 0
    private var transmissions: [Bool] = []

    var isRunning: Bool { lock.withLock { running } }
    var startCalls: Int { lock.withLock { startCount } }
    var stopCalls: Int { lock.withLock { stopCount } }
    var transmittingValues: [Bool] { lock.withLock { transmissions } }

    func setHandlers(
        onEncodedFrame _: AppleVoiceAudioEngine.EncodedFrameHandler?,
        onInputLevel _: AppleVoiceAudioEngine.InputLevelHandler?
    ) {}
    func setTransmitting(_ active: Bool) { lock.withLock { transmissions.append(active) } }
    func setTransmitMode(_: TransmitMode) {}
    func setVadThreshold(_: Float) {}
    func setInputMuted(_: Bool) {}
    func setOutputRoute(_: AudioOutputRoute) {}

    func start(enableCapture _: Bool) throws {
        lock.lock()
        startCount += 1
        let failure = startError
        if let failure {
            running = false
            lock.unlock()
            throw failure
        }
        running = true
        lock.unlock()
    }

    func stop() {
        lock.withLock {
            stopCount += 1
            running = false
        }
    }
}

final class LifecycleNetworkObserver: NetworkPathObserving, @unchecked Sendable {
    var initialPath: NetworkPathSnapshot?
    private var onChange: (@Sendable (NetworkPathSnapshot) -> Void)?

    private let lock = NSLock()
    private var startCount = 0
    private var stopCount = 0

    var startCalls: Int { lock.withLock { startCount } }
    var stopCalls: Int { lock.withLock { stopCount } }

    func start(onChange: @escaping NetworkPathObserver.ChangeHandler) {
        let initial = lock.withLock { () -> NetworkPathSnapshot? in
            startCount += 1
            self.onChange = onChange
            return initialPath
        }
        if let initial {
            onChange(initial)
        }
    }

    func emit(_ path: NetworkPathSnapshot) {
        let handler = lock.withLock { onChange }
        handler?(path)
    }

    func stop() {
        lock.withLock { stopCount += 1 }
    }
}

final class VoiceSessionBridgeLifecycleTests: XCTestCase {
    private let config = FfiServerConfig(
        host: "voice.example.invalid", port: 9987, nickname: "Fixture",
        password: "", defaultChannelId: nil, channelPassword: ""
    )

    private func makeBridge(
        client: LifecycleClient,
        audio: LifecycleAudioEngine,
        network: LifecycleNetworkObserver,
        autoStartAudio: Bool = true
    ) -> VoiceSessionBridge {
        let pipeline = VoiceReceivePipeline()
        let placeholder = AppleVoiceAudioEngine(receivePipeline: pipeline)
        return VoiceSessionBridge(
            receivePipeline: pipeline,
            audioEngine: placeholder,
            audioControl: audio,
            client: client,
            networkObserver: network,
            autoStartAudio: autoStartAudio
        )
    }

    private func waitUntilWaiting(_ gate: AsyncGate) async throws {
        let deadline = ContinuousClock.now + .seconds(2)
        while !(await gate.isWaiting()) {
            if ContinuousClock.now >= deadline {
                XCTFail("Connect did not suspend at the gate")
                throw CancellationError()
            }
            try await Task.sleep(for: .milliseconds(2))
        }
    }

    func testAudioStartFailureRollsBackTransportAndDoesNotStartObserver() async {
        let client = LifecycleClient()
        let audio = LifecycleAudioEngine()
        audio.startError = FixtureAudioError()
        let network = LifecycleNetworkObserver()
        let bridge = makeBridge(client: client, audio: audio, network: network)

        do {
            _ = try await bridge.connect(config: config, identityMaterial: "fixture")
            XCTFail("Expected audio start failure")
        } catch is FixtureAudioError {
            // Expected rollback path.
        } catch {
            XCTFail("Unexpected error: \(error)")
        }

        XCTAssertEqual(audio.startCalls, 1)
        XCTAssertGreaterThanOrEqual(audio.stopCalls, 1)
        XCTAssertFalse(audio.isRunning)
        XCTAssertEqual(client.disconnectCalls, 1)
        XCTAssertFalse(client.connected)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertGreaterThanOrEqual(network.stopCalls, 1)
        XCTAssertEqual(bridge.receivePipeline.realtimeBufferedSamples, 0)
    }

    func testDisconnectDuringConnectRollsBackLateContinuationWithoutStartingAudio() async throws {
        let client = LifecycleClient()
        let gate = AsyncGate()
        client.enqueueConnect {
            await gate.wait()
            return LifecycleClient.makeSnapshot(1)
        }
        let audio = LifecycleAudioEngine()
        let network = LifecycleNetworkObserver()
        let bridge = makeBridge(client: client, audio: audio, network: network)

        let connectConfig = config
        let connecting = Task { try await bridge.connect(config: connectConfig, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        let outcome = await bridge.disconnect(timeoutMs: 100, reason: nil)
        XCTAssertEqual(outcome, .serverConfirmed)
        await gate.resume()

        do {
            _ = try await connecting.value
            XCTFail("Stale connect must not succeed")
        } catch is CancellationError {
            // Expected.
        }

        XCTAssertEqual(audio.startCalls, 0)
        XCTAssertFalse(audio.isRunning)
        XCTAssertGreaterThanOrEqual(client.disconnectCalls, 2)
        XCTAssertFalse(client.connected)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertEqual(network.stopCalls, 1)
    }

    func testCancelledConnectTaskRollsBackAfterClientReturns() async throws {
        let client = LifecycleClient()
        let gate = AsyncGate()
        client.enqueueConnect {
            await gate.wait()
            return LifecycleClient.makeSnapshot(1)
        }
        let audio = LifecycleAudioEngine()
        let network = LifecycleNetworkObserver()
        let bridge = makeBridge(client: client, audio: audio, network: network)

        let connectConfig = config
        let connecting = Task { try await bridge.connect(config: connectConfig, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        connecting.cancel()
        await gate.resume()

        do {
            _ = try await connecting.value
            XCTFail("Cancelled connect must not start audio")
        } catch is CancellationError {
            // Expected.
        }
        XCTAssertEqual(audio.startCalls, 0)
        XCTAssertFalse(audio.isRunning)
        XCTAssertGreaterThanOrEqual(client.disconnectCalls, 1)
        XCTAssertFalse(client.connected)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertGreaterThanOrEqual(network.stopCalls, 1)
    }

    func testStaleConcurrentConnectDoesNotTearDownNewerEstablishedSession() async throws {
        let client = LifecycleClient()
        let gate = AsyncGate()
        client.enqueueConnect {
            await gate.wait()
            return LifecycleClient.makeSnapshot(1)
        }
        let audio = LifecycleAudioEngine()
        let network = LifecycleNetworkObserver()
        let bridge = makeBridge(client: client, audio: audio, network: network)

        let firstConfig = config
        let first = Task { try await bridge.connect(config: firstConfig, identityMaterial: "first") }
        try await waitUntilWaiting(gate)
        let secondSnapshot = try await bridge.connect(config: config, identityMaterial: "second")
        XCTAssertEqual(secondSnapshot.serverUid, "fixture-server")
        XCTAssertEqual(audio.startCalls, 1)
        XCTAssertTrue(audio.isRunning)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertEqual(network.stopCalls, 0)
        await gate.resume()

        do {
            _ = try await first.value
            XCTFail("Stale connect must not replace the newer one")
        } catch is CancellationError {
            // Expected.
        }
        XCTAssertEqual(audio.stopCalls, 0)
        XCTAssertTrue(audio.isRunning)
        XCTAssertEqual(client.disconnectCalls, 0)
        XCTAssertTrue(client.connected)
        XCTAssertEqual(network.stopCalls, 0)
    }

    func testCloseDuringDelayedConnectPreventsAudioOrObserverStart() async throws {
        let client = LifecycleClient()
        let gate = AsyncGate()
        client.enqueueConnect {
            await gate.wait()
            return LifecycleClient.makeSnapshot(1)
        }
        let audio = LifecycleAudioEngine()
        let network = LifecycleNetworkObserver()
        let bridge = makeBridge(client: client, audio: audio, network: network)

        let connectConfig = config
        let connecting = Task { try await bridge.connect(config: connectConfig, identityMaterial: "fixture") }
        try await waitUntilWaiting(gate)
        await bridge.close()
        await gate.resume()
        do {
            _ = try await connecting.value
            XCTFail("Closed bridge must reject late connect")
        } catch is CancellationError {
            // Expected.
        }
        XCTAssertEqual(audio.startCalls, 0)
        XCTAssertEqual(network.startCalls, 1)
        XCTAssertGreaterThanOrEqual(network.stopCalls, 1)
        XCTAssertEqual(client.closeCalls, 1)
        XCTAssertGreaterThanOrEqual(client.disconnectCalls, 1)
    }
}
