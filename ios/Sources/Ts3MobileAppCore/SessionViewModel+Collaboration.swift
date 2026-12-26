import Foundation
import Ts3CoreBindings
import Ts3SessionKit

private final class MainActorTransferProgressBridge: FfiTransferProgressObserver, @unchecked Sendable {
    private let label: String
    private let onUpdate: @Sendable (TransferProgressState) -> Void

    init(label: String, onUpdate: @escaping @Sendable (TransferProgressState) -> Void) {
        self.label = label
        self.onUpdate = onUpdate
    }

    func onProgress(transferredBytes: UInt64, totalBytes: UInt64) {
        onUpdate(TransferProgressState(label: label, transferredBytes: transferredBytes, totalBytes: totalBytes))
    }
}

extension SessionViewModel {
    // MARK: - Channels, Chat & Pokes

    public func joinChannel(_ channelId: Int32, password: String = "") {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.joinChannel(channelId, password: password)
            if outcome.status == .accepted {
                self.invalidateFileRefresh()
                self.currentFileDirectory = "/"
                self.fileEntries = []
            } else {
                self.statusBanner = "Channel join: \(outcome.status) (code: \(outcome.errorCode.map(String.init) ?? "-"))"
            }
        }
    }

    public func sendChannelMessage(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.sendTextMessage(target: .channel, body: trimmed)
            if case .accepted = outcome {
                return
            }
            self.lastActionNotice = "Channel message outcome: \(outcome)"
        }
    }

    public func sendPrivateMessage(to clientId: Int32, expectedUid: String?, body: String) {
        let trimmed = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.sendTextMessage(
                target: .private(clientId: clientId, expectedUid: expectedUid),
                body: trimmed
            )
            if case .accepted = outcome {
                return
            }
            self.lastActionNotice = "Private message outcome: \(outcome)"
        }
    }

    public func pokeParticipant(clientId: Int32, expectedUid: String?, reason: String) {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.pokeClientChecked(
                clientId: clientId,
                expectedUid: expectedUid,
                reason: reason
            )
            self.lastActionNotice = "Poke outcome: \(outcome)"
        }
    }

    public func dismissPokeAlert() {
        activePokeAlert = nil
    }

    // MARK: - Queries & Moderation

    public func fetchChannelInfo(_ channelId: Int32) async -> FfiChannelInfoResult {
        await coordinator.bridge.channelInfo(channelId: channelId)
    }

    public func fetchClientInfo(_ clientId: Int32) async -> FfiClientInfoResult {
        await coordinator.bridge.clientInfo(clientId: clientId)
    }

    public func requestTalkPower(requested: Bool, message: String = "") {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.updateTalkPowerRequest(
                FfiTalkPowerRequest(requested: requested, message: message)
            )
            self.lastActionNotice = "Talk power request: \(outcome.status)"
        }
    }

    public func setClientTalker(clientId: Int32, expectedUid: String?, grant: Bool) {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.setClientTalker(
                FfiTalkerGrantRequest(clientId: clientId, expectedUid: expectedUid, grant: grant)
            )
            self.lastActionNotice = "Talker grant: \(outcome.status)"
        }
    }

    public func moveClient(clientId: Int32, expectedUid: String?, toChannelId: Int32, password: String = "") {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.moveClient(
                FfiMoveClientRequest(
                    clientId: clientId,
                    expectedUid: expectedUid,
                    targetChannelId: toChannelId,
                    channelPassword: password
                )
            )
            self.lastActionNotice = "Move client: \(outcome.status)"
        }
    }

    public func kickClient(clientId: Int32, expectedUid: String?, scope: FfiKickScope, reason: String) {
        kickClient(clientId: clientId, expectedUid: expectedUid, scope: scope, reason: reason, confirmation: nil)
    }

    func kickClient(
        clientId: Int32, expectedUid: String?, scope: FfiKickScope, reason: String,
        confirmation: KickConfirmation?
    ) {
        let epoch = coordinator.connectionEpoch
        Task { [weak self] in
            guard let self else { return }
            guard self.coordinator.connectionEpoch == epoch,
                confirmation?.matches(self.snapshot, epoch: epoch) != false
            else {
                self.lastActionNotice = "The member or session changed. Review the action again."
                return
            }
            let outcome = await self.coordinator.bridge.kickClient(
                FfiKickClientRequest(
                    clientId: clientId,
                    expectedUid: expectedUid,
                    scope: scope,
                    reason: reason
                )
            )
            guard self.coordinator.connectionEpoch == epoch else { return }
            self.lastActionNotice = "Kick client: \(outcome.status)"
        }
    }

    public func createTemporaryChannel(
        name: String,
        parentId: Int32 = 0,
        password: String = "",
        topic: String = "",
        neededTalkPower: Int32 = 0
    ) {
        Task { [weak self] in
            guard let self else { return }
            let outcome = await self.coordinator.bridge.createTemporaryChannel(
                FfiCreateChannelRequest(
                    name: name,
                    parentChannelId: parentId,
                    password: password,
                    topic: topic,
                    neededTalkPower: neededTalkPower
                )
            )
            self.lastActionNotice = "Create channel: \(outcome.status)"
        }
    }

    // MARK: - Channel Files & Attachments

    public func refreshChannelFiles(path: String? = nil) {
        guard let chId = ownChannelId else { return }
        let targetPath = path ?? currentFileDirectory
        let epoch = coordinator.connectionEpoch
        let password = coordinator.channelPassword(for: chId)
        let generation = invalidateAndStartFileRefresh()
        fileRequestTask = Task { [weak self] in
            guard let self else { return }
            defer {
                if self.fileRequestGeneration == generation {
                    self.isLoadingFiles = false
                }
            }
            do {
                let entries = try await self.coordinator.bridge.listChannelFiles(
                    channelId: chId,
                    path: targetPath,
                    channelPassword: password
                )
                guard !Task.isCancelled,
                      self.fileRequestGeneration == generation,
                      self.coordinator.connectionEpoch == epoch,
                      self.ownChannelId == chId
                else { return }
                self.currentFileDirectory = targetPath
                self.fileEntries = entries.sorted { lhs, rhs in
                    if lhs.directory != rhs.directory { return lhs.directory }
                    return lhs.name.localizedCaseInsensitiveCompare(rhs.name) == .orderedAscending
                }
            } catch is CancellationError {
                // A newer request or channel change superseded this generation.
            } catch {
                guard !Task.isCancelled,
                      self.fileRequestGeneration == generation,
                      self.coordinator.connectionEpoch == epoch,
                      self.ownChannelId == chId
                else { return }
                self.fileErrorBanner = "File list failed: \(error.localizedDescription)"
            }
        }
    }

    private func invalidateAndStartFileRefresh() -> UInt64 {
        invalidateFileRefresh()
        isLoadingFiles = true
        fileErrorBanner = nil
        return fileRequestGeneration
    }

    public func createChannelFolder(named name: String) {
        guard let chId = ownChannelId else { return }
        let clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        let remotePath = joinedRemotePath(directory: currentFileDirectory, name: clean)
        guard isValidChannelFilePath(path: remotePath, allowRoot: false) else {
            fileErrorBanner = "Invalid folder name."
            return
        }
        Task { [weak self] in
            guard let self else { return }
            do {
                try await self.coordinator.bridge.createChannelDirectory(
                    channelId: chId,
                    remotePath: remotePath,
                    channelPassword: self.coordinator.channelPassword(for: chId)
                )
                self.refreshChannelFiles()
            } catch {
                self.fileErrorBanner = "Create folder failed: \(error.localizedDescription)"
            }
        }
    }

    public func uploadLocalFile(from url: URL, overwrite: Bool = false) {
        guard let chId = ownChannelId else { return }
        let fileName = url.lastPathComponent
        let remotePath = joinedRemotePath(directory: currentFileDirectory, name: fileName)
        guard isValidChannelFilePath(path: remotePath, allowRoot: false) else {
            fileErrorBanner = "Invalid file name."
            return
        }
        fileErrorBanner = nil
        let observer = MainActorTransferProgressBridge(label: "Uploading \(fileName)") { [weak self] state in
            Task { @MainActor [weak self] in self?.transferProgress = state }
        }
        Task { [weak self] in
            guard let self else { return }
            let accessed = url.startAccessingSecurityScopedResource()
            defer {
                if accessed { url.stopAccessingSecurityScopedResource() }
                self.transferProgress = nil
            }
            do {
                try await self.coordinator.bridge.uploadChannelFileFromPath(
                    channelId: chId,
                    remotePath: remotePath,
                    channelPassword: self.coordinator.channelPassword(for: chId),
                    sourcePath: url.path,
                    overwrite: overwrite,
                    observer: observer
                )
                self.lastActionNotice = "Uploaded \(fileName)."
                self.refreshChannelFiles()
            } catch {
                self.fileErrorBanner = "Upload failed: \(error.localizedDescription)"
            }
        }
    }

    public func downloadChannelFile(remotePath: String, fileName: String, channelId: Int32? = nil) {
        guard let chId = channelId ?? ownChannelId else { return }
        let generation = fileRequestGeneration
        let directory = currentFileDirectory
        let epoch = coordinator.connectionEpoch
        fileErrorBanner = nil
        let destDir = FileManager.default.temporaryDirectory.appendingPathComponent("TS3Downloads", isDirectory: true)
        try? FileManager.default.createDirectory(at: destDir, withIntermediateDirectories: true)
        let destURL = destDir.appendingPathComponent(fileName)
        let observer = MainActorTransferProgressBridge(label: "Downloading \(fileName)") { [weak self] state in
            Task { @MainActor [weak self] in self?.transferProgress = state }
        }
        Task { [weak self] in
            guard let self else { return }
            guard self.fileRequestGeneration == generation,
                  self.coordinator.connectionEpoch == epoch,
                  self.ownChannelId == chId,
                  self.currentFileDirectory == directory
            else {
                self.fileErrorBanner = "File list changed; retry the download."
                return
            }
            defer { self.transferProgress = nil }
            do {
                try await self.coordinator.bridge.downloadChannelFileToPath(
                    channelId: chId,
                    remotePath: remotePath,
                    channelPassword: self.coordinator.channelPassword(for: chId),
                    destinationPath: destURL.path,
                    observer: observer
                )
                self.lastDownloadedFileURL = destURL
                self.lastActionNotice = "Downloaded \(fileName)."
            } catch {
                self.fileErrorBanner = "Download failed: \(error.localizedDescription)"
            }
        }
    }

    public func deleteChannelEntry(named name: String) {
        if let target = prepareDeletion(named: name) { confirmDeletion(target) }
    }

    func confirmDeletion(_ target: FileDeletion) {
        Task { [weak self] in
            guard let self else { return }
            guard self.isCurrent(target) else {
                self.fileErrorBanner = "File list changed. Review the delete again."
                return
            }
            do {
                try await self.coordinator.bridge.deleteChannelFile(
                    channelId: target.channelId,
                    remotePath: self.joinedRemotePath(directory: target.directory, name: target.name),
                    channelPassword: self.coordinator.channelPassword(for: target.channelId)
                )
                if self.isCurrent(target) { self.refreshChannelFiles() }
            } catch {
                guard self.isCurrent(target) else { return }
                self.fileErrorBanner = "Delete failed. Refresh the file list and check permissions."
            }
        }
    }

    public func joinedRemotePath(directory: String, name: String) -> String {
        let trimmed = directory.hasSuffix("/") ? String(directory.dropLast()) : directory
        return "\(trimmed)/\(name)"
    }
}
