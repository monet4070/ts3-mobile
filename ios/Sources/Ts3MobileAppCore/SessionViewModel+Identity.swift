import Foundation
import Ts3CoreBindings
import Ts3SessionKit

private final class MainActorSecurityProgressBridge: FfiSecurityProgressObserver, @unchecked Sendable {
    private let onUpdate: @Sendable (FfiSecurityProgress) -> Void

    init(onUpdate: @escaping @Sendable (FfiSecurityProgress) -> Void) {
        self.onUpdate = onUpdate
    }

    func shouldStop() -> Bool {
        false
    }

    func onProgress(progress: FfiSecurityProgress) {
        onUpdate(progress)
    }
}

extension SessionViewModel {
    public func ensureIdentityLoaded() async {
        if identityMaterial != nil { return }
        do {
            guard let saved = try coordinator.identityStore.loadIdentityMaterial() else {
                await regenerateIdentity(securityLevel: 10)
                return
            }
            let summary = try inspectIdentity(material: saved)
            identityMaterial = saved
            identitySummary = summary
        } catch is CancellationError {
            return
        } catch {
            identityMaterial = nil
            identitySummary = nil
            identityMessage = "Saved identity could not be read from Keychain. Existing identity data was preserved; retry or import a verified backup."
            statusBanner = identityMessage
        }
    }

    public func regenerateIdentity(securityLevel: UInt32 = 10) async {
        guard !isGeneratingIdentity else { return }
        isGeneratingIdentity = true
        identityMessage = nil
        defer { isGeneratingIdentity = false }
        do {
            let material = try await generateIdentityAsync(securityLevel: securityLevel)
            let summary = try inspectIdentity(material: material)
            try coordinator.identityStore.saveIdentityMaterial(material)
            identityMaterial = material
            identitySummary = summary
            identityMessage = "Generated new Level-\(summary.securityLevel) identity."
        } catch is CancellationError {
            identityMessage = "Identity generation cancelled."
        } catch {
            identityMessage = "Identity generation failed."
        }
    }

    public func startSecurityLevelImprovement(targetLevel: UInt32) {
        guard !isImprovingSecurity, let material = identityMaterial else { return }
        powTask?.cancel()
        isImprovingSecurity = true
        securityProgress = nil
        identityMessage = nil

        let observer = MainActorSecurityProgressBridge { [weak self] progress in
            Task { @MainActor [weak self] in
                self?.securityProgress = progress
            }
        }

        powTask = Task { [weak self] in
            guard let self else { return }
            defer { self.isImprovingSecurity = false }
            do {
                let improved = try await improveIdentitySecurityAsync(
                    material: material,
                    targetLevel: targetLevel,
                    observer: observer
                )
                guard !Task.isCancelled else {
                    self.identityMessage = "Security improvement cancelled."
                    return
                }
                guard self.identityMaterial == material else {
                    self.identityMessage = "Identity changed while improving security; old PoW result was discarded."
                    return
                }
                let committed = try self.commitImprovedIdentity(
                    improved, startingMaterial: material
                )
                if committed {
                    self.identityMessage = "Identity improved to Level \(improved.summary.securityLevel) (\(improved.hashesChecked) hashes)."
                } else {
                    self.identityMessage = "Identity changed while improving security; old PoW result was discarded."
                }
            } catch is CancellationError {
                self.identityMessage = "Security improvement cancelled."
            } catch {
                self.identityMessage = "Security improvement failed: \(error.localizedDescription)"
            }
        }
    }

    /// Compare-and-swap style commit: refuses to overwrite an identity imported or
    /// generated while PoW was running or after cancellation.
    @discardableResult
    func commitImprovedIdentity(
        _ improved: FfiImprovedIdentity,
        startingMaterial: String
    ) throws -> Bool {
        guard !Task.isCancelled, identityMaterial == startingMaterial else {
            return false
        }
        try coordinator.identityStore.saveIdentityMaterial(improved.material)
        identityMaterial = improved.material
        identitySummary = improved.summary
        return true
    }

    public func cancelSecurityLevelImprovement() {
        powTask?.cancel()
        powTask = nil
    }

    public func importDesktopIni(data: Data) {
        guard data.count <= IdentityBackupCodec.maxDesktopIniFileBytes else {
            identityMessage = "Desktop INI exceeds the 64 KiB import limit."
            return
        }
        do {
            let normalized = try normalizeDesktopIdentityIni(bytes: data)
            let summary = try inspectIdentity(material: normalized)
            try coordinator.identityStore.saveIdentityMaterial(normalized)
            identityMaterial = normalized
            identitySummary = summary
            identityMessage = "Imported desktop INI (Level \(summary.securityLevel))."
        } catch let ffiError as FfiError {
            if case .InvalidIdentity(let desktopErr) = ffiError, desktopErr == .backupFileSelected {
                identityMessage = "Selected file is an encrypted TS3M backup; use Encrypted Backup Import instead."
            } else {
                identityMessage = "Invalid desktop identity INI file."
            }
        } catch {
            identityMessage = "Failed to import desktop INI."
        }
    }

    public func exportEncryptedBackupData(passphrase: String) async throws -> Data {
        try await coordinator.exportEncryptedBackup(passphrase: passphrase)
    }

    public func importEncryptedBackup(data: Data, passphrase: String) async {
        guard data.count <= IdentityBackupCodec.maxFileBytes else {
            identityMessage = "Backup import failed: resourceLimit."
            return
        }
        do {
            let summary = try await coordinator.importEncryptedBackup(
                container: data, passphrase: passphrase
            )
            identityMaterial = try coordinator.identityStore.loadIdentityMaterial()
            identitySummary = summary
            identityMessage = "Imported encrypted backup (Level \(summary.securityLevel))."
        } catch let failure as IdentityBackupFailure {
            identityMessage = "Backup import failed: \(failure.rawValue)."
        } catch {
            identityMessage = "Backup import failed."
        }
    }
}
