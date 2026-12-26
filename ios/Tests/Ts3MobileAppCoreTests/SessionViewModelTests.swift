import Foundation
import Security
import Ts3AudioKit
import Ts3CoreBindings
@testable import Ts3MobileAppCore
@testable import Ts3SessionKit
import XCTest


private final class FixtureIdentityStore: IdentityStore, @unchecked Sendable {
    private let lock = NSLock()
    var loadResult: Result<String?, Error> = .success(nil)
    private(set) var saveCalls = 0
    private(set) var savedMaterials: [String] = []

    func loadIdentityMaterial() throws -> String? {
        try lock.withLock { try loadResult.get() }
    }

    func saveIdentityMaterial(_ material: String) throws {
        lock.withLock {
            saveCalls += 1
            savedMaterials.append(material)
        }
    }

    func deleteIdentityMaterial() throws {}
}

@MainActor
private final class CoreLifecycleLink: SessionLink {
    var snapshot = CoreLifecycleLink.makeSnapshot(channel: 1)
    var online = false
    var connectGate: CoreGate?
    var disconnectCalls = 0

    static func makeSnapshot(channel: Int32) -> FfiSessionSnapshot {
        FfiSessionSnapshot(
            channels: [
                FfiChannel(
                    id: 1, parentId: 0, orderAfterId: 0, name: "Lobby", clientCount: 1,
                    hasPassword: false, isDefault: true, topic: nil, maxClients: nil,
                    unlimitedClients: nil, icon: nil, neededTalkPower: 0
                ),
                FfiChannel(
                    id: 2, parentId: 0, orderAfterId: 0, name: "Round", clientCount: 1,
                    hasPassword: false, isDefault: false, topic: nil, maxClients: nil,
                    unlimitedClients: nil, icon: nil, neededTalkPower: 0
                ),
            ],
            participants: [
                FfiParticipant(
                    id: 10, channelId: channel, nickname: "Fixture", isTalking: false,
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

    func connect(config: FfiServerConfig, identityMaterial: String) async throws -> FfiSessionSnapshot {
        let gate = connectGate
        connectGate = nil
        await gate?.wait()
        online = true
        return snapshot
    }

    func currentSnapshot() async -> FfiSessionSnapshot { snapshot }
    func joinChannel(channelId: Int32, password: String, timeoutMs: UInt64) async -> FfiControlOutcome {
        snapshot.currentChannelId = channelId
        return FfiControlOutcome(status: .accepted, errorCode: nil)
    }
    func disconnect(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        disconnectCalls += 1
        online = false
        return .serverConfirmed
    }
    func disconnectForHandoff() async { online = false }
    func isTransportConnectedSync() -> Bool { online }
}

private final class CoreRecordingAudio: VoiceAudioEngineControlling, @unchecked Sendable {
    private let lock = NSLock()
    private var running = false
    private var transmissions: [Bool] = []
    private var startCount = 0

    var isRunning: Bool { lock.withLock { running } }
    var transmittingValues: [Bool] { lock.withLock { transmissions } }
    var startCalls: Int { lock.withLock { startCount } }

    func setHandlers(
        onEncodedFrame _: AppleVoiceAudioEngine.EncodedFrameHandler?,
        onInputLevel _: AppleVoiceAudioEngine.InputLevelHandler?
    ) {}
    func setTransmitting(_ active: Bool) { lock.withLock { transmissions.append(active) } }
    func setTransmitMode(_: TransmitMode) {}
    func setVadThreshold(_: Float) {}
    func setInputMuted(_: Bool) {}
    func setOutputRoute(_: AudioOutputRoute) {}
    func start(enableCapture _: Bool) throws { lock.withLock { startCount += 1; running = true } }
    func stop() { lock.withLock { running = false } }
}

private final class CoreNoopNetwork: NetworkPathObserving, @unchecked Sendable {
    func start(onChange _: @escaping NetworkPathObserver.ChangeHandler) {}
    func stop() {}
}

private final class CoreNoopClient: FfiTs3Client, @unchecked Sendable {
    private let handlerLock = NSLock()
    private var listHandler: (@Sendable (Int32, String) async throws -> [FfiChannelFileEntry])?

    init() {
        super.init(noHandle: FfiTs3Client.NoHandle())
    }

    func setListHandler(
        _ handler: @escaping @Sendable (Int32, String) async throws -> [FfiChannelFileEntry]
    ) {
        handlerLock.withLock { listHandler = handler }
    }

    override func listChannelFiles(
        channelId: Int32,
        path: String,
        channelPassword: String,
        timeoutMs: UInt64
    ) async throws -> [FfiChannelFileEntry] {
        let handler = handlerLock.withLock { listHandler }
        return try await handler?(channelId, path) ?? []
    }

    required init(unsafeFromHandle handle: UInt64) {
        super.init(unsafeFromHandle: handle)
    }

    override func close() async {}

    override func disconnectBounded(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome {
        .noActiveSession
    }

    override func isTransportConnectedSync() -> Bool { false }

    override func transportDiagnostics() -> FfiTransportDiagnostics {
        FfiTransportDiagnostics(
            connected: false, rttMs: nil, packetsSent: 0, packetsReceived: 0,
            commandRetransmits: 0, voicePacketsSent: 0, voicePacketsReceived: 0,
            voiceReadFailures: 0, remoteIsIpv6: false
        )
    }
}

actor CoreGate {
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
final class SessionViewModelTests: XCTestCase {
    private func makeViewModel() -> (SessionViewModel, URL) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ts3-vm-\(UUID().uuidString)")
        let bmStore = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"),
            secrets: InMemorySecretStore()
        )
        let vm = SessionViewModel(
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: bmStore,
            autoStartAudio: false
        )
        return (vm, dir)
    }

    func testBookmarkCrudAndPasswordSelectionIsolation() {
        let (vm, dir) = makeViewModel()
        defer { try? FileManager.default.removeItem(at: dir) }

        vm.bookmarkLabel = "Squad Server"
        vm.host = "voice.example.invalid"
        vm.portText = "9987"
        vm.nickname = "Pilot01"
        vm.serverPassword = "server-secret-password"
        vm.channelPassword = "channel-secret"

        vm.saveCurrentAsBookmark()
        XCTAssertEqual(vm.bookmarks.count, 1)
        let saved = vm.bookmarks[0]

        // Clear fields and re-select bookmark to confirm Keychain/secret reload.
        vm.host = ""
        vm.serverPassword = ""
        vm.channelPassword = ""
        vm.selectBookmark(saved)
        XCTAssertEqual(vm.host, "voice.example.invalid")
        XCTAssertEqual(vm.serverPassword, "server-secret-password")
        XCTAssertEqual(vm.channelPassword, "channel-secret")

        vm.deleteBookmark(saved)
        XCTAssertTrue(vm.bookmarks.isEmpty)
    }

    func testIdentityGenerationSecurityImprovementAndBackupFlow() async throws {
        let (vm, dir) = makeViewModel()
        defer { try? FileManager.default.removeItem(at: dir) }

        await vm.regenerateIdentity(securityLevel: 8)
        let originalUid = try XCTUnwrap(vm.identitySummary?.uid)
        XCTAssertGreaterThanOrEqual(vm.identitySummary?.securityLevel ?? 0, 8)

        let passphrase = "Stage3-Backup-Passphrase-2026"
        let container = try await vm.exportEncryptedBackupData(passphrase: passphrase)

        await vm.regenerateIdentity(securityLevel: 8)
        XCTAssertNotEqual(vm.identitySummary?.uid, originalUid)

        await vm.importEncryptedBackup(data: container, passphrase: passphrase)
        XCTAssertEqual(vm.identitySummary?.uid, originalUid)
    }

    func testAudioControlsAndFailureFormatting() {
        let (vm, dir) = makeViewModel()
        defer { try? FileManager.default.removeItem(at: dir) }

        vm.toggleInputMute()
        XCTAssertTrue(vm.isInputMuted)
        vm.toggleOutputMute()
        XCTAssertTrue(vm.isOutputMuted)
        vm.setParticipantGain(42, gain: 1.5)
        XCTAssertEqual(vm.gainForParticipant(42), 1.5, accuracy: 0.001)
        vm.toggleParticipantMute(42)
        XCTAssertTrue(vm.mutedClientIds.contains(42))

        let banStatus = FfiConnectionStatus(
            phase: .error,
            detail: "banned",
            retryable: false,
            category: .banned,
            serverErrorCode: 3329,
            retryAfterSeconds: 45
        )
        let text = SessionViewModel.formatConnectionFailure(banStatus)
        XCTAssertTrue(text.contains("3329"))
        XCTAssertTrue(text.contains("45s"))
    }
    func testIdentityLoadFailuresFailClosedWithoutRegeneratingOrSaving() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("ts3-vm-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let bookmarkStore = ServerBookmarkStore(
            fileURL: dir.appendingPathComponent("bookmarks.json"),
            secrets: InMemorySecretStore()
        )
        let failing = FixtureIdentityStore()
        failing.loadResult = .failure(IdentityStoreError.keychainStatus(errSecInteractionNotAllowed))
        let lockedViewModel = SessionViewModel(
            identityStore: failing,
            bookmarkStore: bookmarkStore,
            autoStartAudio: false
        )
        await lockedViewModel.ensureIdentityLoaded()
        XCTAssertNil(lockedViewModel.identityMaterial)
        XCTAssertNil(lockedViewModel.identitySummary)
        XCTAssertEqual(failing.saveCalls, 0)
        XCTAssertTrue(lockedViewModel.identityMessage?.contains("preserved") == true)
        XCTAssertNotNil(lockedViewModel.statusBanner)

        let corrupt = FixtureIdentityStore()
        corrupt.loadResult = .success("not a valid TS3 identity")
        let corruptViewModel = SessionViewModel(
            identityStore: corrupt,
            bookmarkStore: bookmarkStore,
            autoStartAudio: false
        )
        await corruptViewModel.ensureIdentityLoaded()
        XCTAssertNil(corruptViewModel.identityMaterial)
        XCTAssertEqual(corrupt.saveCalls, 0)
        XCTAssertTrue(corruptViewModel.identityMessage?.contains("preserved") == true)
    }

    func testLifecycleAndInterruptionForceReleasePttThroughAudioControl() async throws {
        let link = CoreLifecycleLink()
        let pipeline = VoiceReceivePipeline()
        let audio = CoreRecordingAudio()
        let bridge = VoiceSessionBridge(
            receivePipeline: pipeline,
            audioEngine: AppleVoiceAudioEngine(receivePipeline: pipeline),
            audioControl: audio,
            client: CoreNoopClient(),
            networkObserver: CoreNoopNetwork(),
            autoStartAudio: false
        )
        let bookmarkStore = ServerBookmarkStore(secrets: InMemorySecretStore())
        let coordinator = SessionCoordinator(
            bridge: bridge,
            link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: bookmarkStore,
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )
        let vm = SessionViewModel(coordinator: coordinator)
        let config = FfiServerConfig(
            host: "voice.example.invalid", port: 9987, nickname: "Fixture",
            password: "", defaultChannelId: nil, channelPassword: ""
        )
        _ = try await coordinator.connect(config: config, identityMaterial: "fixture")
        XCTAssertTrue(vm.isConnected)
        XCTAssertTrue(vm.channelAllowsSpeech)

        vm.setPttPressed(true)
        XCTAssertTrue(vm.isPttPressed)
        vm.handleScenePhase(.background)
        XCTAssertFalse(vm.isPttPressed)
        XCTAssertEqual(Array(audio.transmittingValues.suffix(2)), [true, false])

        vm.setPttPressed(true)
        vm.handleAudioInterruptionBegan()
        XCTAssertFalse(vm.isPttPressed)
        XCTAssertEqual(Array(audio.transmittingValues.suffix(2)), [true, false])

        vm.setPttPressed(true)
        link.snapshot = CoreLifecycleLink.makeSnapshot(channel: 2)
        coordinator.handleBridgeEvent(.snapshotChanged(link.snapshot))
        let deadline = ContinuousClock.now + .seconds(2)
        while vm.snapshot?.currentChannelId != 2 && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(2))
        }
        XCTAssertEqual(vm.snapshot?.currentChannelId, 2)
        XCTAssertFalse(vm.isPttPressed)
        XCTAssertEqual(audio.transmittingValues.last, false)
        await coordinator.close()
    }

    func testPokesAlertClearsWhenSessionDisconnects() async throws {
        let link = CoreLifecycleLink()
        let pipeline = VoiceReceivePipeline()
        let audio = CoreRecordingAudio()
        let bridge = VoiceSessionBridge(
            receivePipeline: pipeline,
            audioEngine: AppleVoiceAudioEngine(receivePipeline: pipeline),
            audioControl: audio,
            client: CoreNoopClient(),
            networkObserver: CoreNoopNetwork(),
            autoStartAudio: false
        )
        let coordinator = SessionCoordinator(
            bridge: bridge,
            link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )
        let vm = SessionViewModel(coordinator: coordinator)
        let config = FfiServerConfig(
            host: "voice.example.invalid", port: 9987, nickname: "Fixture",
            password: "", defaultChannelId: nil, channelPassword: ""
        )
        _ = try await coordinator.connect(config: config, identityMaterial: "fixture")
        coordinator.handleBridgeEvent(
            .poke(FfiPokeEvent(invokerId: 2, invokerName: "Sam", invokerUid: "sam-uid", message: "poke"))
        )
        XCTAssertEqual(vm.pokes.count, 1)
        XCTAssertNotNil(vm.activePokeAlert)
        _ = await coordinator.disconnect()
        XCTAssertTrue(vm.pokes.isEmpty)
        XCTAssertNil(vm.activePokeAlert)
    }

    func testOversizedIdentityImportsAreRejectedBeforeDecryptOrParse() async {
        let (vm, dir) = makeViewModel()
        defer { try? FileManager.default.removeItem(at: dir) }

        vm.importDesktopIni(data: Data(repeating: 0x41, count: IdentityBackupCodec.maxDesktopIniFileBytes + 1))
        XCTAssertTrue(vm.identityMessage?.contains("64 KiB") == true)

        await vm.importEncryptedBackup(
            data: Data(repeating: 0x00, count: IdentityBackupCodec.maxFileBytes + 1),
            passphrase: "Valid-Passphrase-2026"
        )
        XCTAssertTrue(vm.identityMessage?.contains("resourceLimit") == true)
    }

    func testPowResultCannotOverwriteIdentityChangedDuringImprovement() async throws {
        let (vm, dir) = makeViewModel()
        defer { try? FileManager.default.removeItem(at: dir) }

        await vm.regenerateIdentity(securityLevel: 8)
        let originalMaterial = try XCTUnwrap(vm.identityMaterial)
        let originalSummary = try XCTUnwrap(vm.identitySummary)

        let importedMaterial = try await generateIdentityAsync(securityLevel: 8)
        let importedSummary = try inspectIdentity(material: importedMaterial)
        try vm.coordinator.identityStore.saveIdentityMaterial(importedMaterial)
        vm.identityMaterial = importedMaterial
        vm.identitySummary = importedSummary

        let staleImproved = FfiImprovedIdentity(
            material: originalMaterial,
            summary: originalSummary,
            reachedTarget: true,
            hashesChecked: 1
        )
        XCTAssertFalse(
            try vm.commitImprovedIdentity(staleImproved, startingMaterial: originalMaterial)
        )
        XCTAssertEqual(vm.identityMaterial, importedMaterial)
        XCTAssertEqual(
            try vm.coordinator.identityStore.loadIdentityMaterial(), importedMaterial
        )
    }

    func testStaleChannelFileResponsesCannotOverwriteNewDirectoryOrClearLoading() async throws {
        let link = CoreLifecycleLink()
        let pipeline = VoiceReceivePipeline()
        let audio = CoreRecordingAudio()
        let client = CoreNoopClient()
        let gateA = CoreGate()
        let gateB = CoreGate()
        client.setListHandler { _, path in
            if path == "/A" {
                await gateA.wait()
                return [FfiChannelFileEntry(name: "a.txt", directory: false, size: 1)]
            }
            if path == "/B" {
                await gateB.wait()
                return [FfiChannelFileEntry(name: "b.txt", directory: false, size: 2)]
            }
            return []
        }
        let bridge = VoiceSessionBridge(
            receivePipeline: pipeline,
            audioEngine: AppleVoiceAudioEngine(receivePipeline: pipeline),
            audioControl: audio,
            client: client,
            networkObserver: CoreNoopNetwork(),
            autoStartAudio: false
        )
        let coordinator = SessionCoordinator(
            bridge: bridge,
            link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy(delaysMs: [1], handoffClonesWaitSeconds: 0)
        )
        let config = FfiServerConfig(
            host: "voice.example.invalid", port: 9987, nickname: "Fixture",
            password: "", defaultChannelId: nil, channelPassword: ""
        )
        _ = try await coordinator.connect(config: config, identityMaterial: "fixture")
        let vm = SessionViewModel(coordinator: coordinator)
        XCTAssertEqual(vm.ownChannelId, 1)

        vm.refreshChannelFiles(path: "/A")
        vm.refreshChannelFiles(path: "/B")
        XCTAssertTrue(vm.isLoadingFiles)
        await gateA.resume()
        try await Task.sleep(for: .milliseconds(30))
        XCTAssertTrue(vm.isLoadingFiles, "stale request reset isLoadingFiles")
        XCTAssertEqual(vm.currentFileDirectory, "/")
        XCTAssertTrue(vm.fileEntries.isEmpty)

        await gateB.resume()
        let deadline = ContinuousClock.now + .seconds(2)
        while vm.isLoadingFiles && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(2))
        }
        XCTAssertFalse(vm.isLoadingFiles)
        XCTAssertEqual(vm.currentFileDirectory, "/B")
        XCTAssertEqual(vm.fileEntries.map(\.name), ["b.txt"])
        await coordinator.close()
    }


    func testConfirmationBoundToFileListingAndMemberUid() async throws {
        let link = CoreLifecycleLink()
        let coordinator = SessionCoordinator(
            bridge: VoiceSessionBridge(autoStartAudio: false), link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy()
        )
        let config = FfiServerConfig(
            host: "voice.example.invalid", port: 9987, nickname: "Fixture",
            password: "", defaultChannelId: nil, channelPassword: ""
        )
        _ = try await coordinator.connect(config: config, identityMaterial: "fixture")
        let vm = SessionViewModel(coordinator: coordinator)
        let deletion = try XCTUnwrap(vm.prepareDeletion(named: "entry"))
        XCTAssertTrue(vm.isCurrent(deletion))
        vm.invalidateFileRefresh()
        XCTAssertFalse(vm.isCurrent(deletion))
        let refreshed = try XCTUnwrap(vm.prepareDeletion(named: "entry"))
        vm.currentFileDirectory = "/other"
        XCTAssertFalse(vm.isCurrent(refreshed))

        var snapshot = link.snapshot
        snapshot.ownClientId = 11
        let target = KickConfirmation(
            participant: snapshot.participants[0], scope: .channel, reason: "", epoch: 1
        )
        XCTAssertTrue(target.matches(snapshot, epoch: 1))
        XCTAssertFalse(target.matches(snapshot, epoch: 2))
        snapshot.participants[0].channelId = 2
        XCTAssertFalse(target.matches(snapshot, epoch: 1))
        snapshot.participants[0].channelId = 1
        snapshot.participants[0].uniqueIdentifier = "another-member"
        XCTAssertFalse(target.matches(snapshot, epoch: 1))
        await coordinator.close()
    }

    func testOldConnectionCannotOverwriteNewValidationError() async throws {
        let link = CoreLifecycleLink()
        let gate = CoreGate()
        link.connectGate = gate
        let coordinator = SessionCoordinator(
            bridge: VoiceSessionBridge(autoStartAudio: false), link: link,
            identityStore: InMemoryIdentityStore(),
            bookmarkStore: ServerBookmarkStore(secrets: InMemorySecretStore()),
            reconnectPolicy: ReconnectPolicy()
        )
        let vm = SessionViewModel(coordinator: coordinator)
        vm.host = "voice.example.invalid"
        vm.identityMaterial = "fixture"
        vm.connect()
        let deadline = ContinuousClock.now + .seconds(2)
        while !(await gate.isWaiting()) && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(2))
        }
        let suspended = await gate.isWaiting()
        XCTAssertTrue(suspended)
        vm.portText = "0"
        vm.connect()
        let validationError = vm.statusBanner
        XCTAssertNotNil(validationError)
        await gate.resume()
        while link.disconnectCalls == 0 && ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(2))
        }
        XCTAssertGreaterThan(link.disconnectCalls, 0)
        XCTAssertFalse(vm.isConnecting)
        XCTAssertEqual(vm.statusBanner, validationError)
        XCTAssertNil(vm.snapshot)
        await coordinator.close()
    }
}
