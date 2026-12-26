import SwiftUI
import Ts3CoreBindings
import UniformTypeIdentifiers

public struct ChannelFilesView: View {
    @ObservedObject var viewModel: SessionViewModel
    @State private var pendingDeletion: FileDeletion?
    @State private var showUploadPicker = false
    @State private var overwriteExisting = false
    @State private var showCreateFolder = false
    @State private var newFolderName = ""

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                if viewModel.currentFileDirectory != "/" {
                    Button {
                        navigateUp()
                    } label: {
                        Label("Up", systemImage: "arrow.up.left")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                Text(viewModel.currentFileDirectory)
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Spacer()
                Toggle("Overwrite", isOn: $overwriteExisting)
                    .labelsHidden()
                    .help("Safe staged overwrite when uploading an existing filename")
                Button {
                    showCreateFolder = true
                } label: {
                    Image(systemName: "folder.badge.plus")
                }
                Button {
                    showUploadPicker = true
                } label: {
                    Image(systemName: "arrow.up.doc")
                }
                Button {
                    viewModel.refreshChannelFiles()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(.ultraThinMaterial)

            if let progress = viewModel.transferProgress {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text(progress.label)
                            .font(.caption.weight(.medium))
                        Spacer()
                        Text("\(formatBytes(progress.transferredBytes)) / \(formatBytes(progress.totalBytes))")
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                    ProgressView(value: progress.fraction)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(Color.blue.opacity(0.08))
            }

            if let err = viewModel.fileErrorBanner {
                Text(err)
                    .font(.caption)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
            }

            if let downloaded = viewModel.lastDownloadedFileURL {
                HStack {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                    Text("Saved \(downloaded.lastPathComponent)")
                        .font(.caption)
                        .lineLimit(1)
                    Spacer()
                    ShareLink(item: downloaded) {
                        Label("Share", systemImage: "square.and.arrow.up")
                            .font(.caption)
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(.thinMaterial)
            }

            if viewModel.isLoadingFiles {
                ProgressView("Loading channel files...")
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if viewModel.fileEntries.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "folder")
                        .font(.largeTitle)
                        .foregroundStyle(.secondary)
                    Text("No files in this directory")
                        .foregroundStyle(.secondary)
                    Button("Refresh") {
                        viewModel.refreshChannelFiles()
                    }
                    .buttonStyle(.bordered)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                List {
                    ForEach(viewModel.fileEntries, id: \.name) { entry in
                        HStack {
                            Image(systemName: entry.directory ? "folder.fill" : (isPreviewableImage(name: entry.name) ? "photo" : "doc"))
                                .foregroundStyle(entry.directory ? .blue : .secondary)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(entry.name)
                                    .font(.subheadline)
                                if !entry.directory {
                                    Text(formatBytes(entry.size))
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                            }
                            Spacer()
                            if entry.directory {
                                Button("Open") {
                                    let next = viewModel.joinedRemotePath(directory: viewModel.currentFileDirectory, name: entry.name)
                                    viewModel.refreshChannelFiles(path: next)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            } else {
                                Button("Download") {
                                    let remote = viewModel.joinedRemotePath(directory: viewModel.currentFileDirectory, name: entry.name)
                                    viewModel.downloadChannelFile(remotePath: remote, fileName: entry.name)
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                            }
                        }
                        .swipeActions(allowsFullSwipe: false) {
                            Button(role: .destructive) {
                                pendingDeletion = viewModel.prepareDeletion(named: entry.name)
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                        }
                    }
                }
            }
        }
        .alert(item: $pendingDeletion) { target in
            Alert(
                title: Text("Delete \(target.name)?"),
                message: Text("This removes the entry from the channel for everyone."),
                primaryButton: .destructive(Text("Delete")) { viewModel.confirmDeletion(target) },
                secondaryButton: .cancel()
            )
        }
        .onAppear {
            if viewModel.fileEntries.isEmpty {
                viewModel.refreshChannelFiles()
            }
        }
        .fileImporter(isPresented: $showUploadPicker, allowedContentTypes: [.item]) { result in
            if case .success(let url) = result {
                viewModel.uploadLocalFile(from: url, overwrite: overwriteExisting)
            }
        }
        .sheet(isPresented: $showCreateFolder) {
            NavigationStack {
                Form {
                    Section("New Directory") {
                        TextField("Folder Name", text: $newFolderName)
                        Button("Create") {
                            viewModel.createChannelFolder(named: newFolderName)
                            newFolderName = ""
                            showCreateFolder = false
                        }
                        .disabled(newFolderName.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
                .navigationTitle("Create Folder")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { showCreateFolder = false }
                    }
                }
            }
        }
    }

    private func navigateUp() {
        let current = viewModel.currentFileDirectory
        guard current != "/" else { return }
        let trimmed = current.hasSuffix("/") ? String(current.dropLast()) : current
        if let slash = trimmed.lastIndex(of: "/"), slash != trimmed.startIndex {
            viewModel.refreshChannelFiles(path: String(trimmed[..<slash]))
        } else {
            viewModel.refreshChannelFiles(path: "/")
        }
    }

    private func formatBytes(_ bytes: UInt64) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(min(bytes, UInt64(Int64.max))), countStyle: .file)
    }
}
