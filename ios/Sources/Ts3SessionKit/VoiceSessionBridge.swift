import Foundation
import Ts3AudioKit
import Ts3CoreBindings

public enum VoiceSessionEvent: Sendable {
    case statusChanged(FfiConnectionStatus)
    case snapshotChanged(FfiSessionSnapshot)
    case textMessage(FfiTextMessageEvent)
    case poke(FfiPokeEvent)
    case ownChannelMoved(Int32)
    case voiceReadFailure(String)
    case networkTransition(NetworkPathSnapshot, FfiLivenessProbeResult)
    case inputLevel(Float)
}

/// Bridges `FfiTs3Client` (Rust protocol core) with `VoiceReceivePipeline` and
/// `AppleVoiceAudioEngine` (`libopus` 1.6.1 + `AVAudioEngine`).
///
/// Incoming Opus frames are pushed straight into `VoiceReceivePipeline` on the
/// FFI callback thread without hopping through `@MainActor`, and outgoing Opus
/// frames are submitted synchronously to Rust's bounded FIFO transport queue.
public final class VoiceSessionBridge: @unchecked Sendable {
    public typealias EventObserver = @Sendable (VoiceSessionEvent) -> Void

    final class ListenerAdapter: FfiSessionListener, @unchecked Sendable {
        weak var owner: VoiceSessionBridge?

        func onStatusChanged(status: FfiConnectionStatus) {
            owner?.handleStatusChanged(status)
        }

        func onSnapshotChanged(snapshot: FfiSessionSnapshot) {
            owner?.handleSnapshotChanged(snapshot)
        }

        func onVoiceFrame(frame: FfiVoiceFrame) {
            owner?.handleIncomingVoiceFrame(frame)
        }

        func onTextMessage(event: FfiTextMessageEvent) {
            owner?.emit(.textMessage(event))
        }

        func onPoke(event: FfiPokeEvent) {
            owner?.emit(.poke(event))
        }

        func onOwnChannelMoved(targetChannelId: Int32) {
            owner?.emit(.ownChannelMoved(targetChannelId))
        }

        func onVoicePacketReadFailure(reason: String) {
            owner?.emit(.voiceReadFailure(reason))
        }
    }

    public let receivePipeline: VoiceReceivePipeline
    public let audioEngine: AppleVoiceAudioEngine

    private let listenerAdapter: ListenerAdapter
    let client: FfiTs3Client
    private let audioControl: any VoiceAudioEngineControlling
    private let networkObserver: any NetworkPathObserving
    private let stateLock = NSLock()
    private var observer: EventObserver?
    private var pathRevision: UInt64 = 0
    private var connectionGeneration: UInt64 = 0
    private var newestStartedConnectGeneration: UInt64 = 0
    private var activeConnectionGeneration: UInt64?
    private var networkObservationActive = false
    private var closed = false
    private var microphone = ChannelMicrophone()
    private var autoStartAudio: Bool
    private var lastSubmittedFrames: UInt64 = 0
    private var lastBusyDrops: UInt64 = 0

    public convenience init(
        receivePolicy: ReceivePolicy = ReceivePolicy(),
        autoStartAudio: Bool = true
    ) {
        let pipeline = VoiceReceivePipeline(policy: receivePolicy)
        let engine = AppleVoiceAudioEngine(receivePipeline: pipeline)
        let adapter = ListenerAdapter()
        let client = FfiTs3Client(listener: adapter)
        self.init(
            receivePipeline: pipeline,
            audioEngine: engine,
            audioControl: engine,
            client: client,
            networkObserver: NetworkPathObserver(),
            autoStartAudio: autoStartAudio,
            listenerAdapter: adapter
        )
    }

    init(
        receivePipeline: VoiceReceivePipeline,
        audioEngine: AppleVoiceAudioEngine,
        audioControl: any VoiceAudioEngineControlling,
        client: FfiTs3Client,
        networkObserver: any NetworkPathObserving,
        autoStartAudio: Bool,
        listenerAdapter: ListenerAdapter = ListenerAdapter()
    ) {
        self.receivePipeline = receivePipeline
        self.audioEngine = audioEngine
        self.audioControl = audioControl
        self.client = client
        self.networkObserver = networkObserver
        self.autoStartAudio = autoStartAudio
        self.listenerAdapter = listenerAdapter
        self.listenerAdapter.owner = self
        self.audioControl.setHandlers(
            onEncodedFrame: { [weak self] data in
                self?.submitEncodedVoice(data)
            },
            onInputLevel: { [weak self] rms in
                self?.emit(.inputLevel(rms))
            }
        )
    }

    public func setObserver(_ observer: EventObserver?) {
        stateLock.lock()
        self.observer = observer
        stateLock.unlock()
    }

    public func connect(
        config: FfiServerConfig,
        identityMaterial: String
    ) async throws -> FfiSessionSnapshot {
        _ = advancePathRevision()
        let generation = nextConnectionGenerationForConnect()
        if stateLock.withLock({ closed }) { throw CancellationError() }
        ensureNetworkObservation()
        receivePipeline.reset()
        let snapshot: FfiSessionSnapshot
        do {
            snapshot = try await client.connect(config: config, identityMaterial: identityMaterial)
        } catch {
            if !isCurrentConnectGeneration(generation) || Task.isCancelled {
                await rollbackStaleConnect(generation)
                throw CancellationError()
            }
            if !Self.isRetryableConnectionFailure(error) {
                stopNetworkObservation()
            }
            throw error
        }
        guard isCurrentConnectGeneration(generation), !Task.isCancelled else {
            await rollbackStaleConnect(generation)
            throw CancellationError()
        }
        applySnapshotPriorities(snapshot)
        guard isCurrentConnectGeneration(generation), !Task.isCancelled else {
            await rollbackStaleConnect(generation)
            throw CancellationError()
        }

        if autoStartAudio {
            do {
                try audioControl.start(enableCapture: true)
            } catch {
                await rollbackStaleConnect(generation, force: true)
                throw error
            }
        }
        let established =
            stateLock.withLock { () -> Bool in
                guard !closed, connectionGeneration == generation else { return false }
                activeConnectionGeneration = generation
                return true
            }
        guard established, !Task.isCancelled else {
            await rollbackStaleConnect(generation)
            throw CancellationError()
        }
        ensureNetworkObservation()
        guard isCurrentConnectGeneration(generation), !Task.isCancelled else {
            await rollbackStaleConnect(generation)
            throw CancellationError()
        }
        return snapshot
    }

    private func nextConnectionGenerationForConnect() -> UInt64 {
        stateLock.withLock {
            connectionGeneration += 1
            newestStartedConnectGeneration = connectionGeneration
            return connectionGeneration
        }
    }

    private func invalidateConnectionGeneration() {
        stateLock.withLock {
            connectionGeneration += 1
            activeConnectionGeneration = nil
        }
    }

    private func isCurrentConnectGeneration(_ generation: UInt64) -> Bool {
        stateLock.withLock { !closed && connectionGeneration == generation }
    }

    private func rollbackStaleConnect(
        _ generation: UInt64,
        force: Bool = false
    ) async {
        let shouldRollback =
            stateLock.withLock { () -> Bool in
                if force { return true }
                if let active = activeConnectionGeneration, active > generation { return false }
                if newestStartedConnectGeneration > generation { return false }
                return true
            }
        guard shouldRollback else { return }
        stopNetworkObservation()
        audioControl.setTransmitting(false)
        audioControl.stop()
        receivePipeline.reset()
        stateLock.withLock {
            if activeConnectionGeneration == generation {
                activeConnectionGeneration = nil
            }
        }
        _ = await client.disconnectBounded(timeoutMs: 1_500, reason: nil)
    }

    private func stopAudioForInactiveSession() {
        updateMicrophone { $0.observe(nil) }
        audioControl.setTransmitting(false)
        audioControl.stop()
        receivePipeline.reset()
        stateLock.withLock { activeConnectionGeneration = nil }
    }

    func currentSnapshot() async -> FfiSessionSnapshot {
        await client.currentSnapshot()
    }

    private static func isRetryableConnectionFailure(_ error: Error) -> Bool {
        guard let ffiError = error as? FfiError,
              case .ConnectionFailed(let status) = ffiError
        else { return false }
        return ReconnectPolicy.isRetryable(status)
    }

    /// Starts path observation exactly once. Called before the first connection
    /// attempt so an offline retryable failure can enter waiting-for-network.
    func ensureNetworkObservation() {
        let shouldStart =
            stateLock.withLock { () -> Bool in
                guard !closed, !networkObservationActive else { return false }
                networkObservationActive = true
                return true
            }
        guard shouldStart else { return }
        networkObserver.start { [weak self] path in
            self?.networkChanged(path)
        }
    }

    func stopNetworkObservation() {
        let shouldStop =
            stateLock.withLock { () -> Bool in
                let wasActive = networkObservationActive
                networkObservationActive = false
                return wasActive
            }
        guard shouldStop else { return }
        networkObserver.stop()
    }

    private func advancePathRevision() -> UInt64 {
        stateLock.withLock {
            pathRevision += 1
            return pathRevision
        }
    }

    private func networkChanged(_ path: NetworkPathSnapshot) {
        let revision = advancePathRevision()
        guard path.satisfied, client.isTransportConnectedSync() else {
            // A waiting reconnect also needs the first usable path after an outage.
            emit(.networkTransition(path, .notSubmitted))
            return
        }
        Task {
            let probe = await client.verifyLiveness(timeoutMs: 8_000)
            guard stateLock.withLock({ revision == pathRevision }) else { return }
            emit(.networkTransition(path, probe))
        }
    }

    public func joinChannel(channelId: Int32, password: String = "", timeoutMs: UInt64 = 5_000)
        async -> FfiControlOutcome
    {
        updateMicrophone { $0.pendingMoves += 1 }
        defer { updateMicrophone { $0.pendingMoves -= 1 } }
        let outcome = await client.joinChannel(
            channelId: channelId, password: password, timeoutMs: timeoutMs)
        if outcome.status == .accepted {
            receivePipeline.reset()
            applySnapshotPriorities(await client.currentSnapshot())
        }
        return outcome
    }

    public func setTransmitting(_ active: Bool) {
        audioControl.setTransmitting(active)
    }

    public func setTransmitMode(_ mode: TransmitMode) {
        audioControl.setTransmitMode(mode)
    }

    public func setVadThreshold(_ thresholdRms: Float) {
        audioControl.setVadThreshold(thresholdRms)
    }

    public func setInputMuted(_ isMuted: Bool) {
        updateMicrophone { $0.userMuted = isMuted }
    }

    func setAwaitingLogin(_ waiting: Bool) {
        updateMicrophone { $0.awaitingLogin = waiting }
    }

    private func updateMicrophone(_ change: (inout ChannelMicrophone) -> Void) {
        stateLock.withLock {
            change(&microphone)
            audioControl.setInputMuted(microphone.isMuted)
        }
    }

    public func setOutputMuted(_ isMuted: Bool) {
        receivePipeline.setOutputMuted(isMuted)
    }

    public func setOutputRoute(_ route: AudioOutputRoute) {
        audioControl.setOutputRoute(route)
    }

    public func setParticipantMuted(clientId: Int32, isMuted: Bool) {
        receivePipeline.setMuted(clientId: clientId, isMuted: isMuted)
    }

    public func setParticipantGain(clientId: Int32, gain: Float) {
        receivePipeline.setGain(clientId: clientId, gain: gain)
    }

    public func verifyLiveness(timeoutMs: UInt64 = 5_000) async -> FfiLivenessProbeResult {
        await client.verifyLiveness(timeoutMs: timeoutMs)
    }

    public func isTransportConnectedSync() -> Bool {
        client.isTransportConnectedSync()
    }

    public func transportDiagnostics() -> FfiTransportDiagnostics {
        client.transportDiagnostics()
    }

    public func voiceReceiveStats() -> VoiceReceiveStats {
        receivePipeline.stats()
    }

    public func voiceSubmissionCounts() -> (submitted: UInt64, busyDrops: UInt64) {
        stateLock.lock()
        defer { stateLock.unlock() }
        return (lastSubmittedFrames, lastBusyDrops)
    }

    /// Server-confirmed bounded disconnect that keeps the client reusable for reconnects.
    public func disconnect(timeoutMs: UInt64 = 3_000, reason: String? = nil) async
        -> FfiDisconnectOutcome
    {
        invalidateConnectionGeneration()
        stopNetworkObservation()
        return await stopTransport(timeoutMs: timeoutMs, reason: reason)
    }

    func disconnectForHandoff() async {
        // Keep observing the path while the transport is offline.
        ensureNetworkObservation()
        invalidateConnectionGeneration()
        _ = await stopTransport(timeoutMs: 1_000, reason: nil)
    }

    private func stopTransport(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        _ = advancePathRevision()
        audioControl.setTransmitting(false)
        audioControl.stop()
        receivePipeline.reset()
        return await client.disconnectBounded(timeoutMs: timeoutMs, reason: reason)
    }

    /// Permanent teardown releasing the foreign listener reference.
    public func close() async {
        stateLock.withLock {
            closed = true
            connectionGeneration += 1
            activeConnectionGeneration = nil
        }
        _ = advancePathRevision()
        audioControl.setTransmitting(false)
        audioControl.stop()
        stopNetworkObservation()
        receivePipeline.reset()
        setObserver(nil)
        await client.close()
    }

    private func submitEncodedVoice(_ data: Data) {
        // A frame encoded just before the channel changed can still be queued here.
        guard data.isEmpty || !stateLock.withLock({ microphone.isMuted }) else { return }
        let submission: FfiVoiceSubmission
        if data.isEmpty {
            submission = client.trySendVoiceEndMarker(codec: .opusVoice)
        } else {
            submission = client.trySendVoiceFrame(codec: .opusVoice, encodedData: data)
        }
        stateLock.lock()
        switch submission {
        case .queued:
            lastSubmittedFrames += 1
        case .busy:
            lastBusyDrops += 1
        case .closed:
            break
        }
        stateLock.unlock()
    }

    private func handleStatusChanged(_ status: FfiConnectionStatus) {
        if status.phase == .disconnected || status.phase == .error {
            guard !client.isTransportConnectedSync() else { return }
            stopAudioForInactiveSession()
        }
        emit(.statusChanged(status))
    }

    private func handleSnapshotChanged(_ snapshot: FfiSessionSnapshot) {
        applySnapshotPriorities(snapshot)
        emit(.snapshotChanged(snapshot))
    }

    private func handleIncomingVoiceFrame(_ frame: FfiVoiceFrame) {
        receivePipeline.enqueue(
            clientId: frame.clientId,
            packetId: frame.packetId,
            encodedData: frame.encodedData
        )
    }

    private func applySnapshotPriorities(_ snapshot: FfiSessionSnapshot) {
        updateMicrophone { $0.observe(snapshot) }
        for participant in snapshot.participants {
            receivePipeline.setPrioritySpeaker(
                clientId: participant.id,
                isPriority: participant.isPrioritySpeaker
            )
        }
    }

    private func emit(_ event: VoiceSessionEvent) {
        stateLock.lock()
        let currentObserver = observer
        stateLock.unlock()
        currentObserver?(event)
    }
}
