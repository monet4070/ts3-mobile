import Combine
import Foundation
import SwiftUI
import Ts3AudioKit
import Ts3CoreBindings
import Ts3SessionKit
#if os(iOS)
import AVFoundation
import UIKit
#endif

public struct TransferProgressState: Equatable, Sendable {
    public let label: String
    public let transferredBytes: UInt64
    public let totalBytes: UInt64

    public var fraction: Double {
        guard totalBytes > 0 else { return 0 }
        return min(1.0, Double(transferredBytes) / Double(totalBytes))
    }
}

@MainActor
public final class SessionViewModel: ObservableObject {
    // Connection form & bookmarks
    @Published public var bookmarkLabel: String = ""
    @Published public var host: String = "" {
        didSet {
            if host != oldValue { resetSelectionAndPasswordsForEndpointChange() }
        }
    }
    @Published public var portText: String = "9987" {
        didSet {
            if portText != oldValue { resetSelectionAndPasswordsForEndpointChange() }
        }
    }
    @Published public var nickname: String = "TS3-iOS"
    // nil preserves a stored credential. An explicitly edited empty string deletes it.
    private var serverPasswordEdit: String?
    private var channelPasswordEdit: String?
    @Published public var serverPassword: String = "" {
        didSet { serverPasswordEdit = serverPassword }
    }
    @Published public var channelPassword: String = "" {
        didSet { channelPasswordEdit = channelPassword }
    }
    @Published public private(set) var bookmarks: [ServerBookmark] = []
    @Published public private(set) var selectedBookmarkId: UUID?

    // Identity & PoW improvement state
    @Published public internal(set) var identitySummary: FfiIdentitySummary?
    @Published public internal(set) var isGeneratingIdentity: Bool = false
    @Published public internal(set) var isImprovingSecurity: Bool = false
    @Published public internal(set) var securityProgress: FfiSecurityProgress?
    @Published public internal(set) var identityMessage: String?

    // Session & voice controls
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
    @Published public private(set) var isConnecting: Bool = false
    @Published public var transmitMode: TransmitMode = .pushToTalk {
        didSet { coordinator.bridge.setTransmitMode(transmitMode) }
    }
    @Published public var vadThreshold: Float = VoiceActivityDetector.defaultThresholdRms {
        didSet { coordinator.bridge.setVadThreshold(vadThreshold) }
    }
    @Published public private(set) var isPttPressed: Bool = false
    @Published public private(set) var isInputMuted: Bool = false
    @Published public private(set) var isOutputMuted: Bool = false
    @Published public private(set) var isAway: Bool = false
    @Published public private(set) var outputRoute: AudioOutputRoute = .speaker
    @Published public private(set) var inputLevel: Float = 0
    @Published public private(set) var mutedClientIds: Set<Int32> = []
    @Published public private(set) var participantGains: [Int32: Float] = [:]
    @Published public private(set) var diagnostics: FfiTransportDiagnostics?
    @Published public private(set) var voiceStats: VoiceReceiveStats?
    @Published public internal(set) var statusBanner: String?
    @Published public internal(set) var lastLivenessMessage: String?

    // Collaboration: chat, pokes, files, info, cached images
    @Published public private(set) var messages: [ChatMessageRecord] = []
    @Published public private(set) var pokes: [PokeRecord] = []
    @Published public internal(set) var activePokeAlert: PokeRecord?
    @Published public internal(set) var currentFileDirectory: String = "/"
    @Published public internal(set) var fileEntries: [FfiChannelFileEntry] = []
    @Published public internal(set) var isLoadingFiles: Bool = false
    @Published public internal(set) var transferProgress: TransferProgressState?
    @Published public internal(set) var fileErrorBanner: String?
    @Published public internal(set) var lastDownloadedFileURL: URL?
    @Published public internal(set) var lastActionNotice: String?

    public let coordinator: SessionCoordinator
    internal var identityMaterial: String?
    internal var powTask: Task<Void, Never>?
    private var connectRequest: UInt64 = 0
    private var connectTask: Task<Void, Never>?
    private var telemetryTask: Task<Void, Never>?
    var fileRequestGeneration: UInt64 = 0
    var fileRequestTask: Task<Void, Never>?
    private var cancellables: Set<AnyCancellable> = []

    public convenience init(
        identityStore: any IdentityStore = KeychainIdentityStore(),
        bookmarkStore: ServerBookmarkStore = ServerBookmarkStore(),
        autoStartAudio: Bool = true
    ) {
        self.init(
            coordinator: SessionCoordinator(
                identityStore: identityStore,
                bookmarkStore: bookmarkStore,
                autoStartAudio: autoStartAudio
            )
        )
    }

    init(coordinator: SessionCoordinator) {
        self.coordinator = coordinator
        bindCoordinator()
        reloadBookmarks()
        observeLifecyclePttRelease()
    }

    public var isConnected: Bool {
        connectionStatus.phase == .connected && snapshot != nil
    }

    public var ownChannelId: Int32? {
        snapshot?.currentChannelId
    }

    var channelAllowsSpeech: Bool {
        ChannelMicrophone.canSpeak(in: snapshot)
    }

    public var activeSpeakerNames: [String] {
        guard let snap = snapshot else { return [] }
        let speakingIds = voiceStats?.activeSpeakerIds ?? []
        return snap.participants
            .filter { speakingIds.contains($0.id) }
            .map(\.nickname)
    }

    // MARK: - Bookmarks

    public func reloadBookmarks() {
        do {
            bookmarks = try coordinator.bookmarkStore.loadBookmarks()
        } catch {
            statusBanner = "Cannot read bookmarks. Your saved file has been preserved."
        }
    }

    public func selectBookmark(_ bookmark: ServerBookmark) {
        host = bookmark.host
        portText = String(bookmark.port)
        selectedBookmarkId = bookmark.id
        bookmarkLabel = bookmark.label
        nickname = bookmark.nickname
        serverPassword = readBookmarkPassword { try coordinator.bookmarkStore.loadServerPassword(for: bookmark.id) }
        channelPassword = readBookmarkPassword { try coordinator.bookmarkStore.loadChannelPassword(for: bookmark.id) }
        serverPasswordEdit = nil
        channelPasswordEdit = nil
    }

    private func readBookmarkPassword(_ read: () throws -> String) -> String {
        do {
            return try read()
        } catch {
            statusBanner = "Could not read a saved password. It will be preserved unless you edit it."
            return ""
        }
    }

    private func resetSelectionAndPasswordsForEndpointChange() {
        selectedBookmarkId = nil
        serverPassword = ""
        channelPassword = ""
        serverPasswordEdit = nil
        channelPasswordEdit = nil
    }

    public func saveCurrentAsBookmark() {
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedNick = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedHost.isEmpty, let port = UInt16(portText.trimmingCharacters(in: .whitespaces)), port > 0 else {
            statusBanner = "Enter a valid server address and port before saving."
            return
        }
        let label = bookmarkLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let current = coordinator.bookmarkChannel(host: trimmedHost, port: port)
        let previous = matchingBookmark(host: trimmedHost, port: port)
        guard selectedBookmarkId == nil || previous != nil else {
            statusBanner = "Reload bookmarks before saving changes."
            return
        }
        // A changed channel must never inherit the previous channel's credential.
        let changedChannel = current != nil && current != previous?.defaultChannelId
        let savedPassword = changedChannel ? current.map { coordinator.channelPassword(for: $0) } : channelPasswordEdit
        let bookmark = ServerBookmark(
            id: selectedBookmarkId ?? UUID(),
            label: label.isEmpty ? trimmedHost : label,
            host: trimmedHost,
            port: port,
            nickname: trimmedNick.isEmpty ? "TS3-iOS" : trimmedNick,
            defaultChannelId: current ?? previous?.defaultChannelId
        )
        do {
            try coordinator.bookmarkStore.save(
                bookmark: bookmark,
                serverPassword: serverPasswordEdit,
                channelPassword: savedPassword
            )
            selectedBookmarkId = bookmark.id
            if let savedPassword { channelPassword = savedPassword }
            serverPasswordEdit = nil
            channelPasswordEdit = nil
            reloadBookmarks()
            lastActionNotice = "Saved bookmark \"\(bookmark.label)\"."
        } catch {
            statusBanner = "Failed to save bookmark."
        }
    }

    public func deleteBookmark(_ bookmark: ServerBookmark) {
        do {
            try coordinator.bookmarkStore.deleteIfUnchanged(bookmark)
        } catch ServerBookmarkStore.DeletionFailure.changedBookmark {
            statusBanner = "This bookmark changed. Review it again before deleting."
            reloadBookmarks()
            return
        } catch {
            statusBanner = "Failed to delete bookmark."
            return
        }
        if selectedBookmarkId == bookmark.id { resetSelectionAndPasswordsForEndpointChange() }
        reloadBookmarks()
    }

    // MARK: - Connection lifecycle

    private func matchingBookmark(host: String, port: UInt16) -> ServerBookmark? {
        bookmarks.first { $0.id == selectedBookmarkId && $0.host == host && $0.port == port }
    }

    func connectionConfig(host: String, port: UInt16, nickname: String) -> FfiServerConfig {
        let selected = matchingBookmark(host: host, port: port)
        let preferredChannel = selected?.defaultChannelId
        let password = (selectedBookmarkId == nil || selected != nil) ? serverPassword : ""
        return FfiServerConfig(
            host: host, port: port, nickname: nickname, password: password,
            defaultChannelId: preferredChannel,
            channelPassword: preferredChannel == nil ? "" : channelPassword
        )
    }

    public func connect() {
        cancelConnect()
        let request = connectRequest
        statusBanner = nil

        guard let port = UInt16(portText.trimmingCharacters(in: .whitespaces)), port > 0 else {
            statusBanner = "Port must be between 1 and 65535."
            return
        }
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedNick = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedHost.isEmpty else {
            statusBanner = "Server address is required."
            return
        }
        guard (3...30).contains(trimmedNick.count) else {
            statusBanner = "Nickname must contain 3 to 30 characters."
            return
        }

        let config = connectionConfig(host: trimmedHost, port: port, nickname: trimmedNick)

        isConnecting = true
        connectTask = Task { [weak self] in
            guard let self, self.connectRequest == request else { return }
            await self.ensureIdentityLoaded()
            guard self.connectRequest == request, !Task.isCancelled else { return }
            guard let material = self.identityMaterial else {
                self.isConnecting = false
                self.statusBanner = "No TS3 identity available."
                return
            }
            do {
                _ = try await self.coordinator.connect(config: config, identityMaterial: material)
                guard self.connectRequest == request, !Task.isCancelled else { return }
                self.coordinator.bridge.setOutputRoute(self.outputRoute)
                self.coordinator.bridge.setTransmitMode(self.transmitMode)
                self.coordinator.bridge.setVadThreshold(self.vadThreshold)
                self.coordinator.bridge.setInputMuted(self.isInputMuted)
                self.coordinator.bridge.setOutputMuted(self.isOutputMuted)
                self.startTelemetryPolling()
                self.isConnecting = false
            } catch is CancellationError {
                guard self.connectRequest == request else { return }
                self.isConnecting = false
                self.statusBanner = "Connection cancelled."
            } catch let ffiError as FfiError {
                guard self.connectRequest == request else { return }
                self.isConnecting = false
                if case .ConnectionFailed(let status) = ffiError {
                    self.statusBanner = Self.formatConnectionFailure(status)
                } else {
                    self.statusBanner = ffiError.localizedDescription
                }
            } catch {
                guard self.connectRequest == request else { return }
                self.isConnecting = false
                self.statusBanner = "Audio or session start failed: \(error.localizedDescription)"
            }
        }
    }

    public func cancelConnect() {
        connectRequest &+= 1
        connectTask?.cancel()
        connectTask = nil
        isConnecting = false
    }

    public func disconnect() {
        cancelConnect()
        let request = connectRequest
        telemetryTask?.cancel()
        telemetryTask = nil
        forceReleasePtt()
        activePokeAlert = nil
        invalidateFileRefresh()
        fileEntries = []
        currentFileDirectory = "/"
        Task { [weak self] in
            guard let self, self.connectRequest == request else { return }
            _ = await self.coordinator.disconnect(timeoutMs: 3_000, reason: nil)
            guard self.connectRequest == request else { return }
            self.refreshTelemetry()
        }
    }

    // MARK: - Audio & Presence Controls

    public func setPttPressed(_ pressed: Bool) {
        if !pressed {
            guard isPttPressed else { return }
            forceReleasePtt()
            return
        }
        guard !isInputMuted, channelAllowsSpeech else { return }
        guard !isPttPressed else { return }
        isPttPressed = true
        coordinator.bridge.setTransmitting(true)
    }

    /// Lifecycle/interruption/channel safety path: always drop the microphone send gate.
    public func forceReleasePtt() {
        isPttPressed = false
        coordinator.bridge.setTransmitting(false)
    }

    public func handleScenePhase(_ phase: ScenePhase) {
        if phase != .active { forceReleasePtt() }
    }

    public func handleAudioInterruptionBegan() {
        forceReleasePtt()
    }

    private func observeLifecyclePttRelease() {
        #if os(iOS)
        NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in self?.forceReleasePtt() }
            .store(in: &cancellables)
        NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: RunLoop.main)
            .sink { [weak self] notification in
                let rawType = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                if rawType == AVAudioSession.InterruptionType.began.rawValue {
                    self?.forceReleasePtt()
                }
            }
            .store(in: &cancellables)
        #endif
    }

    public func toggleOutputRoute() {
        outputRoute = (outputRoute == .speaker) ? .receiver : .speaker
        coordinator.bridge.setOutputRoute(outputRoute)
    }

    public func toggleInputMute() {
        isInputMuted.toggle()
        if isInputMuted { forceReleasePtt() }
        coordinator.bridge.setInputMuted(isInputMuted)
        syncPresenceToServer()
    }

    public func toggleOutputMute() {
        isOutputMuted.toggle()
        coordinator.bridge.setOutputMuted(isOutputMuted)
        syncPresenceToServer()
    }

    public func toggleAway() {
        isAway.toggle()
        syncPresenceToServer()
    }

    public func toggleParticipantMute(_ clientId: Int32) {
        if mutedClientIds.contains(clientId) {
            mutedClientIds.remove(clientId)
            coordinator.bridge.setParticipantMuted(clientId: clientId, isMuted: false)
        } else {
            mutedClientIds.insert(clientId)
            coordinator.bridge.setParticipantMuted(clientId: clientId, isMuted: true)
        }
    }

    public func setParticipantGain(_ clientId: Int32, gain: Float) {
        let clamped = max(0, min(2.0, gain))
        participantGains[clientId] = clamped
        coordinator.bridge.setParticipantGain(clientId: clientId, gain: clamped)
    }

    public func gainForParticipant(_ clientId: Int32) -> Float {
        participantGains[clientId] ?? 1.0
    }

    public func probeLiveness() {
        Task { [weak self] in
            guard let self else { return }
            let result = await self.coordinator.bridge.verifyLiveness(timeoutMs: 5_000)
            self.lastLivenessMessage = "Probe: \(result)"
            self.refreshTelemetry()
        }
    }

    private func syncPresenceToServer() {
        guard isConnected else { return }
        let presence = FfiOwnPresence(
            away: isAway,
            awayMessage: isAway ? "Away" : "",
            inputMuted: isInputMuted,
            outputMuted: isOutputMuted
        )
        Task { [weak self] in
            _ = await self?.coordinator.bridge.updatePresence(presence)
        }
    }

    private func bindCoordinator() {
        coordinator.$connectionStatus.sink { [weak self] status in
            guard let self else { return }
            self.connectionStatus = status
            if status.phase == .error {
                self.isPttPressed = false
                self.statusBanner = Self.formatConnectionFailure(status)
            } else if status.phase == .connected {
                if self.coordinator.missedRecoveryTarget {
                    self.isInputMuted = true
                    self.statusBanner = "Rejoined a different channel. Your microphone is muted."
                } else {
                    self.statusBanner = nil
                }
                self.startTelemetryPolling()
            }
        }.store(in: &cancellables)

        coordinator.$reconnectStage.sink { [weak self] stage in
            guard let self else { return }
            self.reconnectStage = stage
            switch stage {
            case .idle: break
            case .waitingForNetwork: self.statusBanner = "Waiting for network..."
            case .scheduled(let s, let a): self.statusBanner = "Reconnecting in \(s)s (attempt \(a))..."
            case .reconnecting(let a): self.statusBanner = "Reconnecting (attempt \(a))..."
            case .handoffIdentityWait(let s): self.statusBanner = "Network switched; waiting \(s)s..."
            }
        }.store(in: &cancellables)

        coordinator.$snapshot.sink { [weak self] next in
            guard let self else { return }
            if next == nil {
                self.mutedClientIds.removeAll()
                self.participantGains.removeAll()
            }
            let changedChannel = self.snapshot?.currentChannelId != next?.currentChannelId
            self.snapshot = next
            if changedChannel {
                self.invalidateFileRefresh()
                self.currentFileDirectory = "/"
                self.fileEntries = []
            }
            if changedChannel || !self.channelAllowsSpeech { self.forceReleasePtt() }
        }.store(in: &cancellables)
        coordinator.$flattenedChannels.sink { [weak self] in self?.flattenedChannels = $0 }.store(in: &cancellables)
        coordinator.$messages.sink { [weak self] in self?.messages = $0 }.store(in: &cancellables)
        coordinator.$pokes.sink { [weak self] list in
            guard let self else { return }
            if list.isEmpty {
                self.activePokeAlert = nil
            } else if let newest = list.last, newest.id != self.pokes.last?.id {
                self.activePokeAlert = newest
            }
            self.pokes = list
        }.store(in: &cancellables)
        coordinator.$inputLevel.sink { [weak self] in self?.inputLevel = $0 }.store(in: &cancellables)
        coordinator.$lastNetworkNote.sink { [weak self] note in
            if let note { self?.lastLivenessMessage = note }
        }.store(in: &cancellables)
    }

    func invalidateFileRefresh() {
        fileRequestGeneration &+= 1
        fileRequestTask?.cancel()
        fileRequestTask = nil
        isLoadingFiles = false
    }

    private func startTelemetryPolling() {
        telemetryTask?.cancel()
        telemetryTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                self.refreshTelemetry()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    private func refreshTelemetry() {
        diagnostics = coordinator.bridge.transportDiagnostics()
        voiceStats = coordinator.bridge.voiceReceiveStats()
    }

    public static func formatConnectionFailure(_ status: FfiConnectionStatus) -> String {
        let codePart = status.serverErrorCode.map { " (#\($0))" } ?? ""
        let retryPart = status.retryAfterSeconds.map { " — retry in \($0)s" } ?? ""
        switch status.category {
        case .banned:
            return "Connection rejected: banned or flood-limited\(codePart)\(retryPart)"
        case .insufficientIdentitySecurityLevel:
            return "Identity security level is too low for this server\(codePart)"
        case .invalidPassword:
            return "Invalid server or channel password\(codePart)"
        case .serverFull:
            return "Server is full\(codePart)"
        case .invalidNickname:
            return "Nickname rejected or already in use\(codePart)"
        case .versionRejected:
            return "Client version rejected by server\(codePart)"
        case .clonesLimit:
            return "Too many concurrent connections from this address\(codePart)"
        case .unclassified:
            return status.detail ?? "Connection failed\(codePart)"
        }
    }
}
