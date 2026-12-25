import SwiftUI
import Ts3AudioKit
import Ts3CoreBindings

/// High-contrast, large-touch-target Car Mode designed for glanceable, low-distraction
/// operation while driving, matching Android's Car Mode safety ergonomics.
public struct CarModeView: View {
    @ObservedObject var viewModel: SessionViewModel
    @State private var showChannelPicker = false

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    private var currentChannelName: String {
        guard let chId = viewModel.ownChannelId,
              let channel = viewModel.snapshot?.channels.first(where: { $0.id == chId }) else {
            return "Channel"
        }
        return channel.name
    }

    private var pttLabel: String {
        if viewModel.isInputMuted { return "MICROPHONE MUTED" }
        if !viewModel.channelAllowsSpeech { return "WAITING FOR TALK POWER" }
        return viewModel.isPttPressed ? "TRANSMITTING" : "HOLD TO TALK"
    }

    public var body: some View {
        VStack(spacing: 18) {
            // Top channel & RTT bar
            HStack {
                Button {
                    showChannelPicker = true
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "arrow.triangle.2.circlepath")
                        Text(currentChannelName)
                            .font(.title3.weight(.bold))
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                    .background(Color.white.opacity(0.14), in: Capsule())
                }
                .foregroundStyle(.white)

                Spacer()

                if let diag = viewModel.diagnostics {
                    Text(diag.rttMs.map { "\($0) ms" } ?? "-- ms")
                        .font(.headline.monospacedDigit())
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(Color.green.opacity(0.25), in: Capsule())
                        .foregroundStyle(.green)
                }
            }

            // Oversized live speaker banner
            VStack(spacing: 8) {
                Text("SPEAKING")
                    .font(.caption.weight(.bold))
                    .foregroundStyle(.gray)
                let speakers = viewModel.activeSpeakerNames
                Text(speakers.isEmpty ? "Channel Quiet" : speakers.joined(separator: ", "))
                    .font(.largeTitle.weight(.bold))
                    .foregroundStyle(speakers.isEmpty ? .gray : .green)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 22)
            .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 20, style: .continuous))

            // Quick audio controls row
            HStack(spacing: 14) {
                carActionButton(
                    title: viewModel.isInputMuted ? "Mic Off" : "Mic On",
                    icon: viewModel.isInputMuted ? "mic.slash.fill" : "mic.fill",
                    tint: viewModel.isInputMuted ? .red : .blue
                ) {
                    viewModel.toggleInputMute()
                }
                carActionButton(
                    title: viewModel.isOutputMuted ? "Deafened" : "Audio On",
                    icon: viewModel.isOutputMuted ? "speaker.slash.fill" : "speaker.wave.2.fill",
                    tint: viewModel.isOutputMuted ? .red : .blue
                ) {
                    viewModel.toggleOutputMute()
                }
                carActionButton(
                    title: viewModel.outputRoute == .speaker ? "Speaker" : "Earpiece",
                    icon: viewModel.outputRoute == .speaker ? "speaker.wave.3.fill" : "ear",
                    tint: .teal
                ) {
                    viewModel.toggleOutputRoute()
                }
            }

            // Oversized Push-to-Talk pad
            ZStack {
                RoundedRectangle(cornerRadius: 28, style: .continuous)
                    .fill(viewModel.isPttPressed ? Color.green : Color.blue)
                VStack(spacing: 10) {
                    Image(systemName: viewModel.isPttPressed ? "waveform" : "mic.fill")
                        .font(.system(size: 46, weight: .bold))
                    Text(pttLabel)
                        .font(.title.weight(.heavy))
                }
                .foregroundStyle(.white)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .frame(minHeight: 150)
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { _ in
                        if viewModel.transmitMode != .pushToTalk {
                            viewModel.transmitMode = .pushToTalk
                        }
                        viewModel.setPttPressed(true)
                    }
                    .onEnded { _ in viewModel.setPttPressed(false) }
            )
        }
        .padding(20)
        .background(Color.black.ignoresSafeArea())
        .onDisappear { viewModel.forceReleasePtt() }
        .sheet(isPresented: $showChannelPicker) {
            NavigationStack {
                List(viewModel.flattenedChannels.filter { !$0.channel.hasPassword }, id: \.channel.id) { row in
                    Button {
                        viewModel.joinChannel(row.channel.id)
                        showChannelPicker = false
                    } label: {
                        HStack {
                            Text(row.channel.name)
                                .font(.title3)
                            Spacer()
                            if row.channel.id == viewModel.ownChannelId {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(.green)
                            }
                        }
                        .padding(.vertical, 8)
                    }
                }
                .navigationTitle("Switch Channel")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { showChannelPicker = false }
                    }
                }
            }
        }
    }

    private func carActionButton(
        title: String,
        icon: String,
        tint: Color,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(spacing: 8) {
                Image(systemName: icon)
                    .font(.title2.weight(.bold))
                Text(title)
                    .font(.subheadline.weight(.semibold))
            }
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(tint.opacity(0.85), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
    }
}
