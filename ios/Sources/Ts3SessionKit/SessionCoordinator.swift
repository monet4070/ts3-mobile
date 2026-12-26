import Foundation
import Ts3AudioKit
import Ts3CoreBindings

/// High-level iOS/iPadOS session coordinator aligning with Android's `ConnectionCoordinator`:
/// owns connection epochs, automatic bounded reconnect, channel restoration, chat/poke history,
/// voice failure rate limiting, encrypted identity backup, and privacy-safe diagnostics.
@MainActor
public final class SessionCoordinator: ObservableObject {
    public let bridge: VoiceSessionBridge
    public let identityStore: any IdentityStore
    public let bookmarkStore: ServerBookmarkStore
    public let backupCodec: IdentityBackupCodec
    public let journal: DiagnosticJournal

    @Published public private(set) var connectionStatus: FfiConnectionStatus = FfiConnectionStatus(
        phase: .disconnected,
        detail: nil,
        retryable: false,
        category: .unclassified,
        serverErrorCode: nil,
        retryAfterSeconds: nil
    )
    @Published public private(set) var reconnectStage: ReconnectStage = .idle
    @Published public private(set) var snapshot: FfiSessionSnapshot?
    @Published public private(set) var flattenedChannels: [FfiChannelRow] = []
    @Published public private(set) var messages: [ChatMessageRecord] = []
    @Published public private(set) var pokes: [PokeRecord] = []
    @Published public private(set) var inputLevel: Float = 0
    @Published public private(set) var lastNetworkNote: String?

    private let reconnectEngine: ReconnectEngine
    private let voiceFailureGate = VoiceReadFailureGate()
    private var epoch: UInt64 = 0
    private var observationEpoch: UInt64 = 0
    private var networkAvailable: Bool = true
    private var networkGeneration: UInt64 = 1
    private var networkWaiters: [CheckedContinuation<Void, Never>] = []
    private var activeConfig: FfiServerConfig?
    private var activeIdentityMaterial: String?
    private enum LinkState { case inactive, connecting, online, recovering }
    private var linkState = LinkState.inactive
    package private(set) var missedRecoveryTarget = false
    private let link: any SessionLink
    private var channel: ChannelRecovery?
    private var joinRevision: UInt64 = 0
    private var membershipRevision: UInt64 = 0
    private var reconnectAdapter: CoordinatorReconnectAdapter?

    public convenience init(
        identityStore: any IdentityStore = KeychainIdentityStore(),
        bookmarkStore: ServerBookmarkStore = ServerBookmarkStore(),
        backupCodec: IdentityBackupCodec = IdentityBackupCodec(),
        reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
        autoStartAudio: Bool = true
    ) {
        let bridge = VoiceSessionBridge(autoStartAudio: autoStartAudio)
        self.init(
            bridge: bridge, link: bridge, identityStore: identityStore,
            bookmarkStore: bookmarkStore,
            backupCodec: backupCodec, reconnectPolicy: reconnectPolicy
        )
    }

    init(
        bridge: VoiceSessionBridge, link: any SessionLink,
        identityStore: any IdentityStore, bookmarkStore: ServerBookmarkStore,
        backupCodec: IdentityBackupCodec = IdentityBackupCodec(),
        reconnectPolicy: ReconnectPolicy
    ) {
        self.link = link
        self.identityStore = identityStore
        self.bookmarkStore = bookmarkStore
        self.backupCodec = backupCodec
        self.journal = DiagnosticJournal()
        self.bridge = bridge
        self.reconnectEngine = ReconnectEngine(policy: reconnectPolicy)

        let adapter = CoordinatorReconnectAdapter(coordinator: self)
        self.reconnectAdapter = adapter

        observeBridge()
    }

    // Capture the owner before hopping to MainActor. Replacing the observer cannot
    // revoke callbacks already submitted to the main queue.
    private func observeBridge() {
        let owner = epoch
        let observation = observationEpoch
        let acceptsChat = linkState == .online
        bridge.setObserver { [weak self] event in
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch event {
                case .networkTransition:
                    // The path monitor survives automatic recovery, including its initial offline event.
                    guard observation == self.observationEpoch else { return }
                    self.handleBridgeEvent(event)
                case .textMessage, .poke:
                    if acceptsChat { self.handleBridgeEvent(event, from: owner) }
                default:
                    self.handleBridgeEvent(event, from: owner)
                }
            }
        }
    }

    public func connect(config: FfiServerConfig, identityMaterial: String) async throws
        -> FfiSessionSnapshot
    {
        try Task.checkCancellation()
        let replacing = linkState != .inactive
        resetSessionState()
        let currentEpoch = epoch
        if replacing {
            _ = await link.disconnect(timeoutMs: 500, reason: nil)
            guard epoch == currentEpoch, !Task.isCancelled else { throw CancellationError() }
        }
        await reconnectEngine.cancel()
        guard epoch == currentEpoch, !Task.isCancelled else { throw CancellationError() }
        await reconnectEngine.resetAttemptCount()
        guard epoch == currentEpoch, !Task.isCancelled else { throw CancellationError() }
        bridge.ensureNetworkObservation()
        voiceFailureGate.reset()
        activeConfig = ChannelRecovery.loginConfig(config)
        activeIdentityMaterial = identityMaterial
        linkState = .connecting
        journal.record(.connectStarted)

        do {
            let snap = try await link.connect(config: config, identityMaterial: identityMaterial)
            guard epoch == currentEpoch, !Task.isCancelled else {
                if epoch == currentEpoch {
                    _ = await endSession()
                } else {
                    await disconnectStaleAttemptIfNeeded()
                }
                throw CancellationError()
            }
            let password =
                config.defaultChannelId == snap.currentChannelId && config.defaultChannelId != nil
                ? config.channelPassword : ""
            finishLogin(snap, password: password)
            return snap
        } catch {
            guard epoch == currentEpoch else {
                await disconnectStaleAttemptIfNeeded()
                throw CancellationError()
            }
            if error is CancellationError || Task.isCancelled {
                _ = await endSession()
                throw CancellationError()
            }
            if let failure = error as? FfiError, case .ConnectionFailed(let status) = failure {
                connectionStatus = status
                journal.record(.connectFailed, code: Int64(status.serverErrorCode ?? -1))
                if ReconnectPolicy.isRetryable(status) {
                    beginRecovery(lostGeneration: networkGeneration)
                    throw error
                }
            }
            _ = await endSession()
            throw error
        }
    }

    private func resetSessionState() {
        epoch += 1
        observationEpoch &+= 1
        linkState = .inactive
        observeBridge()
        bridge.stopNetworkObservation()
        bridge.setAwaitingLogin(true)
        missedRecoveryTarget = false
        activeConfig = nil
        activeIdentityMaterial = nil
        channel = nil
        snapshot = nil
        flattenedChannels = []
        messages.removeAll()
        pokes.removeAll()
        reconnectStage = .idle
        networkAvailable = true
        resumeAllNetworkWaiters()
    }

    private func endSession() async -> FfiDisconnectOutcome {
        let hadSession = linkState != .inactive
        resetSessionState()
        guard hadSession else { return .noActiveSession }
        return await link.disconnect(timeoutMs: 500, reason: nil)
    }

    private func disconnectStaleAttemptIfNeeded() async {
        guard linkState == .inactive else { return }
        _ = await link.disconnect(timeoutMs: 500, reason: nil)
    }

    private func teardownInBackground() {
        resetSessionState()
        let owner = epoch
        Task { [weak self] in
            guard let self, self.epoch == owner else { return }
            _ = await self.link.disconnect(timeoutMs: 500, reason: nil)
        }
    }

    public func disconnect(timeoutMs: UInt64 = 3_000, reason: String? = nil) async
        -> FfiDisconnectOutcome
    {
        resetSessionState()
        let currentEpoch = epoch
        await reconnectEngine.cancel()
        guard epoch == currentEpoch else { return .noActiveSession }
        let outcome = await link.disconnect(timeoutMs: timeoutMs, reason: reason)
        guard epoch == currentEpoch else { return outcome }
        connectionStatus = status(.disconnected)
        journal.record(outcome == .serverConfirmed ? .disconnectConfirmed : .disconnectUnconfirmed)
        return outcome
    }

    public var connectionEpoch: UInt64 { epoch }

    package func bookmarkChannel(host: String, port: UInt16) -> Int32? {
        guard linkState == .online, activeConfig?.host == host, activeConfig?.port == port else {
            return nil
        }
        return channel?.channelId
    }

    package func channelPassword(for id: Int32) -> String {
        guard linkState == .online, let channel, channel.channelId == id else { return "" }
        return channel.password
    }

    public func joinChannel(_ channelId: Int32, password: String = "") async -> FfiControlOutcome {
        guard linkState == .online else {
            return FfiControlOutcome(status: .notSent, errorCode: nil)
        }
        joinRevision += 1
        let revision = joinRevision
        let candidate = epoch
        let outcome = await link.joinChannel(
            channelId: channelId, password: password, timeoutMs: 5_000)
        guard outcome.status == .accepted else { return outcome }
        guard epoch == candidate, revision == joinRevision else {
            return FfiControlOutcome(status: .unknown, errorCode: nil)
        }
        let current = await link.currentSnapshot()
        guard epoch == candidate, revision == joinRevision, linkState == .online,
            current.currentChannelId == channelId, current.serverUid == snapshot?.serverUid
        else {
            return FfiControlOutcome(status: .unknown, errorCode: nil)
        }
        channel = ChannelRecovery(current, password: password)
        applySnapshot(current)
        return outcome
    }

    /// Runs PBKDF2/AES-GCM off the main actor so 600k-2M iterations never freeze UI.
    public func exportEncryptedBackup(passphrase: String) async throws -> Data {
        guard let material = try identityStore.loadIdentityMaterial() else {
            throw IdentityBackupFailure.invalidFormat
        }
        let codec = backupCodec
        let plaintext = Data(material.utf8)
        return try await Task.detached(priority: .userInitiated) {
            try codec.encrypt(plaintext: plaintext, passphrase: passphrase)
        }.value
    }

    public func importEncryptedBackup(container: Data, passphrase: String) async throws
        -> FfiIdentitySummary
    {
        let material = try await decryptIdentity(container: container, passphrase: passphrase)
        let summary = try inspectIdentity(material: material)
        try identityStore.saveIdentityMaterial(material)
        return summary
    }

    package func decryptIdentity(container: Data, passphrase: String) async throws -> String {
        let codec = backupCodec
        let plain = try await Task.detached(priority: .userInitiated) {
            try codec.decrypt(container: container, passphrase: passphrase)
        }.value
        guard let material = String(data: plain, encoding: .utf8) else {
            throw IdentityBackupFailure.invalidFormat
        }
        return material
    }

    public func close() async {
        _ = await endSession()
        await reconnectEngine.cancel()
        await bridge.close()
    }

    private func status(_ phase: FfiConnectionPhase, retryable: Bool = false) -> FfiConnectionStatus
    {
        FfiConnectionStatus(
            phase: phase, detail: nil, retryable: retryable,
            category: .unclassified, serverErrorCode: nil, retryAfterSeconds: nil
        )
    }

    private func finishLogin(_ snap: FfiSessionSnapshot, password: String) {
        linkState = .online
        observeBridge()
        channel = ChannelRecovery(snap, password: password)
        applySnapshot(snap)
        connectionStatus = status(.connected)
        bridge.setAwaitingLogin(false)
        journal.record(.connectSucceeded)
    }

    private func applySnapshot(_ snap: FfiSessionSnapshot) {
        membershipRevision += 1
        if channel?.matches(snap) != true {
            channel = ChannelRecovery(snap)
        }
        snapshot = snap
        flattenedChannels = flattenChannelTree(channels: snap.channels)
    }

    func handleBridgeEvent(_ event: VoiceSessionEvent, from owner: UInt64) {
        guard owner == epoch else { return }
        handleBridgeEvent(event)
    }

    func handleBridgeEvent(_ event: VoiceSessionEvent) {
        switch event {
        case .statusChanged(let status):
            if status.phase == .connecting && (linkState == .connecting || linkState == .recovering)
            {
                connectionStatus = status
            }
            // The async login owns errors while connecting. A delayed disconnect from
            // a replaced transport must never tear down an already live session.
            guard linkState == .online, !link.isTransportConnectedSync(),
                status.phase == .disconnected || status.phase == .error
            else { return }
            connectionStatus = status
            if ReconnectPolicy.isRetryable(status) {
                beginRecovery(lostGeneration: networkGeneration)
            } else {
                teardownInBackground()
            }
        case .snapshotChanged(let snap):
            guard linkState == .online, snap.ownClientId == snapshot?.ownClientId,
                snap.serverUid == snapshot?.serverUid
            else { return }
            if snap.currentChannelId == snapshot?.currentChannelId {
                applySnapshot(snap)
            } else {
                refreshMembership()
            }
        case .textMessage(let msg):
            guard linkState == .online else { return }
            messages.append(ChatMessageRecord(event: msg))
            if messages.count > 500 { messages.removeFirst(messages.count - 500) }
        case .poke(let poke):
            guard linkState == .online else { return }
            pokes.append(PokeRecord(event: poke))
            if pokes.count > 100 { pokes.removeFirst(pokes.count - 100) }
        case .ownChannelMoved:
            // The full snapshot can be dropped when the UI event queue is saturated.
            if linkState == .online { refreshMembership() }
        case .voiceReadFailure(let rawReason):
            let report = voiceFailureGate.record(rawReason: rawReason)
            if report.shouldRecordDiagnostic {
                journal.record(.voicePacketReadFailure, code: Int64(report.diagnosticCode))
            }
        case .networkTransition(let path, let probe):
            guard linkState != .inactive else { return }
            let lostGeneration = networkGeneration
            networkGeneration += 1
            networkAvailable = path.satisfied
            if path.satisfied { resumeAllNetworkWaiters() }
            let kind = path.isWifi ? "Wi-Fi" : (path.isCellular ? "Cellular" : "Network")
            lastNetworkNote = "\(kind) handoff -> \(probe)"
            journal.record(.networkHandoffProbe, code: probe == .serverReplied ? 0 : 1)
            if linkState == .online && (probe == .unconfirmed || probe == .transportClosed) {
                beginRecovery(lostGeneration: lostGeneration, handoff: true)
            }
        case .inputLevel(let rms):
            inputLevel = rms
        }
    }

    private func refreshMembership() {
        let candidate = epoch
        let revision = joinRevision
        membershipRevision += 1
        let refresh = membershipRevision
        Task {
            let latest = await link.currentSnapshot()
            guard candidate == epoch, revision == joinRevision, linkState == .online,
                refresh == membershipRevision,
                latest.ownClientId != nil
            else { return }
            applySnapshot(latest)
        }
    }

    private func beginRecovery(lostGeneration: UInt64, handoff: Bool = false) {
        guard let adapter = reconnectAdapter else { return }
        // Invalidate outstanding joins and make a new loss distinct from an engine
        // that is still finishing its previous successful attempt.
        epoch += 1
        let candidate = epoch
        linkState = .recovering
        observeBridge()
        bridge.ensureNetworkObservation()
        bridge.setAwaitingLogin(true)
        snapshot = nil
        flattenedChannels = []
        if handoff { connectionStatus = status(.disconnected, retryable: true) }
        Task { [weak self] in
            guard let self, self.isEpochCurrent(candidate) else { return }
            await self.link.disconnectForHandoff()
            guard self.isEpochCurrent(candidate) else { return }
            await self.reconnectEngine.launch(
                epoch: candidate, lostNetworkGeneration: lostGeneration, delegate: adapter
            )
        }
    }

    private func resumeAllNetworkWaiters() {
        let pending = networkWaiters
        networkWaiters.removeAll()
        for waiter in pending {
            waiter.resume()
        }
    }

    func isEpochCurrent(_ candidate: UInt64) -> Bool { epoch == candidate }
    func isNetAvailable() -> Bool { networkAvailable }
    func currentNetGen() -> UInt64 { networkGeneration }

    func waitForNetwork() async {
        if networkAvailable || Task.isCancelled { return }
        await withCheckedContinuation { cont in
            networkWaiters.append(cont)
        }
    }

    func performReconnect(epoch candidate: UInt64) async -> ReconnectAttemptOutcome {
        guard epoch == candidate,
            let baseConfig = activeConfig,
            let material = activeIdentityMaterial
        else {
            return .stale
        }
        let target = channel
        do {
            var snap = try await link.connect(config: baseConfig, identityMaterial: material)
            guard epoch == candidate, !Task.isCancelled else {
                if epoch == candidate {
                    _ = await link.disconnect(timeoutMs: 500, reason: nil)
                } else {
                    await disconnectStaleAttemptIfNeeded()
                }
                return .stale
            }
            var password = ""
            if let target, target.canRestore(on: snap) {
                if target.matches(snap) {
                    password = target.password
                } else {
                    let result = await link.joinChannel(
                        channelId: target.channelId, password: target.password, timeoutMs: 5_000
                    )
                    guard epoch == candidate else { return .stale }
                    snap = await link.currentSnapshot()
                    guard epoch == candidate else { return .stale }
                    if result.status == .accepted && target.matches(snap) {
                        password = target.password
                    }
                }
            }
            guard link.isTransportConnectedSync() else {
                return .failed(status(.disconnected, retryable: true))
            }
            missedRecoveryTarget =
                target.map { !$0.canRestore(on: snap) || !$0.matches(snap) } ?? false
            if missedRecoveryTarget { bridge.setInputMuted(true) }
            finishLogin(snap, password: password)
            return .succeeded
        } catch {
            guard epoch == candidate else {
                await disconnectStaleAttemptIfNeeded()
                return .stale
            }
            if error is CancellationError || Task.isCancelled {
                _ = await link.disconnect(timeoutMs: 500, reason: nil)
                return .stale
            }
            if let failure = error as? FfiError, case .ConnectionFailed(let status) = failure {
                return .failed(status)
            }
            return .failed(status(.error, retryable: true))
        }
    }

    func handleReconnectStage(_ stage: ReconnectStage, epoch candidate: UInt64) {
        guard epoch == candidate else { return }
        reconnectStage = stage
        if case .scheduled(_, let attempt) = stage {
            journal.record(.reconnectScheduled, code: Int64(attempt))
        }
    }

    func handleTerminalReconnectFailure(_ status: FfiConnectionStatus, epoch candidate: UInt64) async {
        guard epoch == candidate else { return }
        connectionStatus = status
        _ = await endSession()
        journal.record(.reconnectTerminalStop, code: Int64(status.serverErrorCode ?? -1))
    }
}
