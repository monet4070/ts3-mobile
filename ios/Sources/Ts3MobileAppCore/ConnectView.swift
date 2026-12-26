import SwiftUI
import Ts3AudioKit
import Ts3CoreBindings
import Ts3SessionKit

public struct ConnectView: View {
    @ObservedObject var viewModel: SessionViewModel
    @State private var pendingDeletion: ServerBookmark?
    @State private var showIdentitySheet = false

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        NavigationStack {
            Form {
                if !viewModel.bookmarks.isEmpty {
                    Section("Saved Servers") {
                        ForEach(viewModel.bookmarks) { bookmark in
                            Button {
                                viewModel.selectBookmark(bookmark)
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(bookmark.label)
                                            .fontWeight(.medium)
                                            .foregroundStyle(.primary)
                                        Text("\(bookmark.host):\(bookmark.port) · \(bookmark.nickname)")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if viewModel.selectedBookmarkId == bookmark.id {
                                        Image(systemName: "checkmark.circle.fill")
                                            .foregroundStyle(.blue)
                                    }
                                }
                            }
                            .swipeActions(allowsFullSwipe: false) {
                                Button(role: .destructive) {
                                    pendingDeletion = bookmark
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                            }
                        }
                    }
                }

                Section("Server Connection") {
                    TextField("Bookmark Name (optional)", text: $viewModel.bookmarkLabel)
                    TextField("Host or IP", text: $viewModel.host)
                        .autocorrectionDisabled()
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        .keyboardType(.URL)
                        #endif
                    TextField("Port", text: $viewModel.portText)
                        #if os(iOS)
                        .keyboardType(.numberPad)
                        #endif
                    TextField("Nickname (3-30 chars)", text: $viewModel.nickname)
                        .autocorrectionDisabled()
                    SecureField("Server Password (optional)", text: $viewModel.serverPassword)

                    Button {
                        viewModel.saveCurrentAsBookmark()
                    } label: {
                        Label("Save Bookmark", systemImage: "bookmark.fill")
                    }
                    .disabled(viewModel.host.trimmingCharacters(in: .whitespaces).isEmpty)
                }

                Section("Identity (Keychain)") {
                    if let summary = viewModel.identitySummary {
                        LabeledContent("Security Level", value: "\(summary.securityLevel)")
                        LabeledContent("UID Prefix", value: String(summary.uid.prefix(10)) + "...")
                    } else if viewModel.isGeneratingIdentity {
                        HStack {
                            ProgressView()
                            Text("Generating Level-10 TS3 identity...")
                                .foregroundStyle(.secondary)
                        }
                    } else {
                        Text("Initializing identity...")
                            .foregroundStyle(.secondary)
                    }
                    Button("Manage Identity / Backup / PoW") {
                        showIdentitySheet = true
                    }
                }

                if let banner = viewModel.statusBanner ?? viewModel.lastActionNotice {
                    Section("Status") {
                        Text(banner)
                            .foregroundStyle(viewModel.statusBanner != nil ? .red : .secondary)
                            .font(.callout)
                    }
                }

                Section {
                    if viewModel.isConnecting {
                        Button(role: .cancel) {
                            viewModel.cancelConnect()
                        } label: {
                            HStack {
                                ProgressView()
                                Text("Cancel Connection")
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        Button {
                            viewModel.connect()
                        } label: {
                            Text("Connect")
                                .font(.headline)
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(viewModel.isGeneratingIdentity)
                    }
                }

                Section("Audio Stack") {
                    LabeledContent("Codec", value: OpusInfo.versionString)
                    LabeledContent("Format", value: "48 kHz mono · 20 ms VOIP")
                }
            }
            .navigationTitle("TS3 Mobile")
        }
        .alert(item: $pendingDeletion) { bookmark in
            Alert(
                title: Text("Delete \(bookmark.label)?"),
                message: Text("This also removes its saved passwords."),
                primaryButton: .destructive(Text("Delete")) { viewModel.deleteBookmark(bookmark) },
                secondaryButton: .cancel()
            )
        }
        .sheet(isPresented: $showIdentitySheet) {
            IdentityManagerSheet(viewModel: viewModel)
        }
        .task {
            await viewModel.ensureIdentityLoaded()
        }
    }
}
