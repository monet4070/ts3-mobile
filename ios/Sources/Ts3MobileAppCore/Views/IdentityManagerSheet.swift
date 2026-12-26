import SwiftUI
import Ts3CoreBindings
import Ts3SessionKit
import UniformTypeIdentifiers

public struct EncryptedBackupDocument: FileDocument, Sendable {
    public static var readableContentTypes: [UTType] { [.data] }
    public let data: Data

    public init(data: Data) {
        self.data = data
    }

    public init(configuration: ReadConfiguration) throws {
        guard !configuration.file.isDirectory else {
            throw IdentityBackupFailure.invalidFormat
        }
        let data = configuration.file.regularFileContents ?? Data()
        guard data.count <= IdentityBackupCodec.maxFileBytes else {
            throw IdentityBackupFailure.resourceLimit
        }
        self.data = data
    }

    public func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

public struct IdentityManagerSheet: View {
    @ObservedObject var viewModel: SessionViewModel
    @Environment(\.dismiss) private var dismiss

    @State private var pendingIdentity: IdentityReplacement?
    @State private var targetLevel: Double = 16
    @State private var showIniImporter = false
    @State private var showBackupImporter = false
    @State private var showBackupExporter = false
    @State private var backupPassphrase = ""
    @State private var exportDocument: EncryptedBackupDocument?
    @State private var pendingImportData: Data?
    @State private var showImportPassphraseSheet = false
    @State private var isProcessingBackup = false

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        NavigationStack {
            Form {
                Section("Current Identity (Keychain)") {
                    if let summary = viewModel.identitySummary {
                        LabeledContent("Security Level", value: "\(summary.securityLevel)")
                        LabeledContent("Key Offset", value: "\(summary.keyOffset)")
                        LabeledContent("UID Prefix", value: String(summary.uid.prefix(12)) + "...")
                    } else {
                        Text("No identity loaded yet.")
                            .foregroundStyle(.secondary)
                    }
                    Button("Generate New Level-10 Identity") {
                        Task { pendingIdentity = await viewModel.previewGeneratedIdentity(securityLevel: 10) }
                    }
                    .disabled(viewModel.isGeneratingIdentity || viewModel.isImprovingSecurity)
                }

                Section("Improve Security Level (PoW)") {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("Target Level")
                            Spacer()
                            Text("\(Int(targetLevel))")
                                .monospacedDigit()
                                .fontWeight(.semibold)
                        }
                        Slider(value: $targetLevel, in: 10...30, step: 1)
                            .disabled(viewModel.isImprovingSecurity)
                    }

                    if viewModel.isImprovingSecurity {
                        if let prog = viewModel.securityProgress {
                            LabeledContent("Current Best", value: "Level \(prog.currentLevel)")
                            LabeledContent("Hashes Checked", value: "\(prog.hashesChecked)")
                        } else {
                            HStack {
                                ProgressView()
                                Text("Hashing in background...")
                                    .foregroundStyle(.secondary)
                            }
                        }
                        Button("Cancel Improvement", role: .cancel) {
                            viewModel.cancelSecurityLevelImprovement()
                        }
                    } else {
                        Button("Start Security Improvement") {
                            viewModel.startSecurityLevelImprovement(targetLevel: UInt32(targetLevel))
                        }
                        .disabled(viewModel.identitySummary == nil)
                    }
                }

                Section("Cross-Platform Backup & Desktop INI") {
                    SecureField("Backup Passphrase (12+ chars)", text: $backupPassphrase)

                    Button("Export Encrypted TS3M Backup") {
                        Task { @MainActor in
                            isProcessingBackup = true
                            defer { isProcessingBackup = false }
                            do {
                                let bytes = try await viewModel.exportEncryptedBackupData(passphrase: backupPassphrase)
                                exportDocument = EncryptedBackupDocument(data: bytes)
                                showBackupExporter = true
                            } catch {
                                viewModel.identityMessage = "Enter a valid passphrase (12+ non-whitespace chars)."
                            }
                        }
                    }
                    .disabled(isProcessingBackup || !IdentityBackupCodec.isValidPassphrase(backupPassphrase) || viewModel.identitySummary == nil)

                    Button("Import Encrypted TS3M Backup") {
                        showBackupImporter = true
                    }
                    .disabled(isProcessingBackup)

                    Button("Import TeamSpeak Desktop .ini") {
                        showIniImporter = true
                    }
                    .disabled(isProcessingBackup)

                    if isProcessingBackup {
                        HStack {
                            ProgressView()
                            Text("Processing backup...")
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                if let msg = viewModel.identityMessage {
                    Section("Result") {
                        Text(msg)
                            .font(.callout)
                    }
                }
            }
            .navigationTitle("Identity Manager")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .alert(item: $pendingIdentity) { preview in
            Alert(
                title: Text("Replace saved identity?"),
                message: Text(preview.confirmationMessage),
                primaryButton: .destructive(Text("Save Identity")) {
                    viewModel.confirmIdentity(preview)
                },
                secondaryButton: .cancel()
            )
        }
        .fileImporter(isPresented: $showIniImporter, allowedContentTypes: [.data, .plainText]) { result in
            if case .success(let url) = result {
                let accessed = url.startAccessingSecurityScopedResource()
                defer { if accessed { url.stopAccessingSecurityScopedResource() } }
                do {
                    let data = try IdentityBackupCodec.readBoundedFile(
                        at: url, maxBytes: IdentityBackupCodec.maxDesktopIniFileBytes
                    )
                    pendingIdentity = viewModel.previewDesktopIni(data)
                } catch IdentityBackupFailure.resourceLimit {
                    viewModel.identityMessage = "Selected desktop INI exceeds the 64 KiB import limit."
                } catch {
                    viewModel.identityMessage = "Failed to read the selected desktop INI file."
                }
            }
        }
        .fileImporter(isPresented: $showBackupImporter, allowedContentTypes: [.data]) { result in
            if case .success(let url) = result {
                let accessed = url.startAccessingSecurityScopedResource()
                defer { if accessed { url.stopAccessingSecurityScopedResource() } }
                do {
                    let data = try IdentityBackupCodec.readBoundedFile(
                        at: url, maxBytes: IdentityBackupCodec.maxFileBytes
                    )
                    pendingImportData = data
                    showImportPassphraseSheet = true
                } catch IdentityBackupFailure.resourceLimit {
                    viewModel.identityMessage = "Selected backup exceeds the 1 MiB import limit."
                } catch {
                    viewModel.identityMessage = "Failed to read the selected backup file."
                }
            }
        }
        .fileExporter(
            isPresented: $showBackupExporter,
            document: exportDocument,
            contentType: .data,
            defaultFilename: "ts3-identity.ts3mbackup"
        ) { _ in
            exportDocument = nil
        }
        .sheet(isPresented: $showImportPassphraseSheet) {
            NavigationStack {
                Form {
                    Section("Decrypt TS3M Backup") {
                        SecureField("Passphrase", text: $backupPassphrase)
                        Button("Decrypt & Review") {
                            let data = pendingImportData
                            let passphrase = backupPassphrase
                            backupPassphrase = ""
                            pendingImportData = nil
                            showImportPassphraseSheet = false
                            guard let data else { return }
                            Task { @MainActor in
                                isProcessingBackup = true
                                defer { isProcessingBackup = false }
                                pendingIdentity = await viewModel.previewBackup(data, passphrase: passphrase)
                            }
                        }
                        .disabled(isProcessingBackup || !IdentityBackupCodec.isValidPassphrase(backupPassphrase))
                    }
                }
                .navigationTitle("Unlock Backup")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") {
                            pendingImportData = nil
                            showImportPassphraseSheet = false
                        }
                    }
                }
            }
        }
    }
}
