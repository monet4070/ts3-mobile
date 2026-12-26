import Foundation
import Ts3CoreBindings
import Ts3SessionKit

/// Only the preview owns the proposed material. Dismissing it performs no write.
struct IdentityReplacement: Identifiable {
    let id = UUID()
    fileprivate let previous: String?
    fileprivate let proposed: String
    fileprivate let summary: FfiIdentitySummary
    let confirmationMessage: String

    fileprivate init(previous: String?, proposed: String) throws {
        self.previous = previous
        self.proposed = proposed
        summary = try inspectIdentity(material: proposed)
        let current = try previous.map { try inspectIdentity(material: $0) }
        func label(_ value: FfiIdentitySummary) -> String {
            "\(value.uid.prefix(12))… (Level \(value.securityLevel))"
        }
        confirmationMessage = """
            Current   \(current.map(label) ?? "None")
            New   \(label(summary))

            Cancel and use Export Encrypted TS3M Backup first if you need to keep your current identity.
            """
    }
}

extension SessionViewModel {
    func previewGeneratedIdentity(securityLevel: UInt32) async -> IdentityReplacement? {
        guard !isGeneratingIdentity else { return nil }
        let previous = identityMaterial
        isGeneratingIdentity = true
        identityMessage = nil
        defer { isGeneratingIdentity = false }
        do {
            let proposed = try await generateIdentityAsync(securityLevel: securityLevel)
            try Task.checkCancellation()
            return try IdentityReplacement(previous: previous, proposed: proposed)
        } catch is CancellationError {
            identityMessage = "Identity generation cancelled."
        } catch {
            identityMessage = "Identity generation failed."
        }
        return nil
    }

    func previewDesktopIni(_ data: Data) -> IdentityReplacement? {
        guard data.count <= IdentityBackupCodec.maxDesktopIniFileBytes else {
            identityMessage = "Desktop INI exceeds the 64 KiB import limit."
            return nil
        }
        do {
            let normalized = try normalizeDesktopIdentityIni(bytes: data)
            return try IdentityReplacement(previous: identityMaterial, proposed: normalized)
        } catch let ffiError as FfiError {
            if case .InvalidIdentity(let error) = ffiError, error == .backupFileSelected {
                identityMessage = "Selected file is an encrypted TS3M backup. Use Encrypted Backup Import."
            } else {
                identityMessage = "Invalid desktop identity INI file."
            }
        } catch {
            identityMessage = "Failed to import desktop INI."
        }
        return nil
    }

    func previewBackup(_ data: Data, passphrase: String) async -> IdentityReplacement? {
        let previous = identityMaterial
        do {
            guard data.count <= IdentityBackupCodec.maxFileBytes else {
                throw IdentityBackupFailure.resourceLimit
            }
            let material = try await coordinator.decryptIdentity(container: data, passphrase: passphrase)
            try Task.checkCancellation()
            return try IdentityReplacement(previous: previous, proposed: material)
        } catch let failure as IdentityBackupFailure {
            identityMessage = "Backup import failed (\(failure.rawValue))."
        } catch {
            identityMessage = "Backup import failed."
        }
        return nil
    }

    func confirmIdentity(_ preview: IdentityReplacement) {
        do {
            guard !Task.isCancelled, identityMaterial == preview.previous,
                try coordinator.identityStore.loadIdentityMaterial() == preview.previous
            else {
                identityMessage = "Identity changed. Review it again before replacing it."
                return
            }
            try coordinator.identityStore.saveIdentityMaterial(preview.proposed)
            identityMaterial = preview.proposed
            identitySummary = preview.summary
            identityMessage = "Saved Level-\(preview.summary.securityLevel) identity."
        } catch {
            identityMessage = "Could not verify or save the Keychain identity."
        }
    }
}
