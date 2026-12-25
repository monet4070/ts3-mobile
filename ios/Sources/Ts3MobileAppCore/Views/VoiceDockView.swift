import SwiftUI
import Ts3AudioKit

public struct VoiceDockView: View {
    @ObservedObject var viewModel: SessionViewModel

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 8) {
                Picker("Mode", selection: $viewModel.transmitMode) {
                    Text("PTT").tag(TransmitMode.pushToTalk)
                    Text("VAD").tag(TransmitMode.voiceActivation)
                }
                .pickerStyle(.segmented)
                .frame(width: 118)

                Button {
                    viewModel.toggleInputMute()
                } label: {
                    Image(systemName: viewModel.isInputMuted ? "mic.slash.fill" : "mic.fill")
                        .foregroundStyle(viewModel.isInputMuted ? .red : .primary)
                }
                .buttonStyle(.bordered)

                Button {
                    viewModel.toggleOutputMute()
                } label: {
                    Image(systemName: viewModel.isOutputMuted ? "speaker.slash.fill" : "headphones")
                        .foregroundStyle(viewModel.isOutputMuted ? .red : .primary)
                }
                .buttonStyle(.bordered)

                Button {
                    viewModel.toggleOutputRoute()
                } label: {
                    Image(systemName: viewModel.outputRoute == .speaker ? "speaker.wave.3.fill" : "ear")
                }
                .buttonStyle(.bordered)

                Spacer()

                ProgressView(value: Double(min(1.0, viewModel.inputLevel * 4.0)))
                    .frame(width: 72)
                    .tint(viewModel.isInputMuted ? .red : .green)
            }

            if !viewModel.channelAllowsSpeech {
                Label("Waiting for permission to speak", systemImage: "mic.slash")
                    .font(.headline)
                    .frame(height: 52)
            } else if viewModel.transmitMode == .pushToTalk {
                Text(viewModel.isInputMuted ? "MICROPHONE MUTED" : (viewModel.isPttPressed ? "TRANSMITTING (HOLD)" : "HOLD TO TALK (PTT)"))
                    .font(.headline)
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
                    .frame(height: 52)
                    .background(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(viewModel.isInputMuted ? Color.gray : (viewModel.isPttPressed ? Color.green : Color.accentColor))
                    )
                    .gesture(
                        DragGesture(minimumDistance: 0)
                            .onChanged { _ in
                                if !viewModel.isInputMuted {
                                    viewModel.setPttPressed(true)
                                }
                            }
                            .onEnded { _ in viewModel.setPttPressed(false) }
                    )
            } else {
                HStack(spacing: 10) {
                    Text("VAD")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Slider(value: $viewModel.vadThreshold, in: 0.005...0.15)
                    Text(String(format: "%.3f", viewModel.vadThreshold))
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(.bar)
        .onDisappear { viewModel.forceReleasePtt() }
    }
}
