import SwiftUI
import Ts3CoreBindings

public struct LiveSessionView: View {
    public enum WorkspaceTab: String, CaseIterable, Identifiable {
        case channels = "Channels"
        case chat = "Chat"
        case files = "Files"
        case car = "Car"

        public var id: String { rawValue }
    }

    @ObservedObject var viewModel: SessionViewModel
    @State private var selectedTab: WorkspaceTab = .channels
    @State private var ipadDetailTab: WorkspaceTab = .chat
    @State private var showCarModeSheet = false
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        #if os(iOS)
        Group {
            if sizeClass == .regular {
                ipadSplitLayout
            } else {
                iphoneTabLayout
            }
        }
        .fullScreenCover(isPresented: $showCarModeSheet) {
            carModeOverlay
        }
        #else
        ipadSplitLayout
            .sheet(isPresented: $showCarModeSheet) {
                carModeOverlay
            }
        #endif
    }

    private var carModeOverlay: some View {
        NavigationStack {
            CarModeView(viewModel: viewModel)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Exit Car Mode") {
                            showCarModeSheet = false
                        }
                        .foregroundStyle(.white)
                    }
                }
        }
    }

    // MARK: - iPadOS Adaptive Split View

    private var ipadSplitLayout: some View {
        NavigationSplitView {
            VStack(spacing: 0) {
                diagnosticsHeader
                ChannelTreeView(viewModel: viewModel)
            }
            .navigationTitle(viewModel.snapshot?.serverName ?? "Channels")
        } detail: {
            VStack(spacing: 0) {
                Picker("Workspace", selection: $ipadDetailTab) {
                    Text("Chat").tag(WorkspaceTab.chat)
                    Text("Files").tag(WorkspaceTab.files)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)

                if ipadDetailTab == .chat {
                    ChatPanelView(viewModel: viewModel)
                } else {
                    ChannelFilesView(viewModel: viewModel)
                }

                Divider()
                VoiceDockView(viewModel: viewModel)
            }
            .toolbar { sessionToolbar }
        }
    }

    // MARK: - iPhone Compact Tab View

    private var iphoneTabLayout: some View {
        TabView(selection: $selectedTab) {
            NavigationStack {
                VStack(spacing: 0) {
                    diagnosticsHeader
                    ChannelTreeView(viewModel: viewModel)
                    Divider()
                    VoiceDockView(viewModel: viewModel)
                }
                .navigationTitle(viewModel.snapshot?.serverName ?? "Connected")
                #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar { sessionToolbar }
            }
            .tabItem { Label("Channels", systemImage: "list.bullet.indent") }
            .tag(WorkspaceTab.channels)

            NavigationStack {
                VStack(spacing: 0) {
                    ChatPanelView(viewModel: viewModel)
                    Divider()
                    VoiceDockView(viewModel: viewModel)
                }
                .navigationTitle("Chat")
                #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar { sessionToolbar }
            }
            .tabItem { Label("Chat", systemImage: "bubble.left.and.bubble.right") }
            .tag(WorkspaceTab.chat)

            NavigationStack {
                ChannelFilesView(viewModel: viewModel)
                    .navigationTitle("Files")
                    #if os(iOS)
                    .navigationBarTitleDisplayMode(.inline)
                    #endif
                    .toolbar { sessionToolbar }
            }
            .tabItem { Label("Files", systemImage: "folder") }
            .tag(WorkspaceTab.files)

            CarModeView(viewModel: viewModel)
                .tabItem { Label("Car", systemImage: "car.fill") }
                .tag(WorkspaceTab.car)
        }
    }

    @ToolbarContentBuilder
    private var sessionToolbar: some ToolbarContent {
        ToolbarItem(placement: .automatic) {
            Button {
                viewModel.toggleAway()
            } label: {
                Image(systemName: viewModel.isAway ? "moon.zzz.fill" : "moon.zzz")
                    .foregroundStyle(viewModel.isAway ? .orange : .primary)
            }
            .help("Toggle Away")
        }
        ToolbarItem(placement: .automatic) {
            Button {
                showCarModeSheet = true
            } label: {
                Image(systemName: "car.fill")
            }
            .help("Car Mode")
        }
        ToolbarItem(placement: .automatic) {
            Button("Probe") {
                viewModel.probeLiveness()
            }
        }
        ToolbarItem(placement: .destructiveAction) {
            Button("Leave", role: .destructive) {
                viewModel.disconnect()
            }
        }
    }

    private var diagnosticsHeader: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let diag = viewModel.diagnostics {
                HStack(spacing: 10) {
                    Label(diag.rttMs.map { "\($0) ms" } ?? "-- ms", systemImage: "waveform.path.ecg")
                    Text("TX/RX \(diag.voicePacketsSent)/\(diag.voicePacketsReceived)")
                    Text("Retx \(diag.commandRetransmits)")
                    if let v = viewModel.voiceStats {
                        Text("PLC/FEC \(v.plcFrames)/\(v.fecFrames)")
                    }
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
            }
            if let msg = viewModel.lastLivenessMessage ?? viewModel.statusBanner ?? viewModel.lastActionNotice {
                Text(msg)
                    .font(.caption)
                    .foregroundStyle(.orange)
                    .lineLimit(2)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(.ultraThinMaterial)
    }
}
