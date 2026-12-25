import SwiftUI
import Ts3CoreBindings
import Ts3SessionKit

public struct ChatPanelView: View {
    @ObservedObject var viewModel: SessionViewModel
    @State private var draftMessage = ""
    @State private var privateRecipientId: Int32 = 0

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    private var otherParticipants: [FfiParticipant] {
        let own = viewModel.snapshot?.ownClientId
        return (viewModel.snapshot?.participants ?? []).filter { $0.id != own }
    }

    public var body: some View {
        VStack(spacing: 0) {
            if let poke = viewModel.activePokeAlert {
                HStack(spacing: 10) {
                    Image(systemName: "hand.point.right.fill")
                        .foregroundStyle(.orange)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Poke from \(poke.invokerName)")
                            .font(.subheadline.weight(.semibold))
                        if !poke.message.isEmpty {
                            Text(poke.message)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    Button("Dismiss") {
                        viewModel.dismissPokeAlert()
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                .padding(12)
                .background(Color.orange.opacity(0.14))
            }

            if viewModel.messages.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "bubble.left.and.bubble.right")
                        .font(.largeTitle)
                        .foregroundStyle(.secondary)
                    Text("No messages yet")
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 10) {
                            ForEach(viewModel.messages) { msg in
                                messageRow(msg)
                                    .id(msg.id)
                            }
                        }
                        .padding(12)
                    }
                    .onChange(of: viewModel.messages.count) { _ in
                        if let last = viewModel.messages.last {
                            withAnimation { proxy.scrollTo(last.id, anchor: .bottom) }
                        }
                    }
                }
            }

            if let downloaded = viewModel.lastDownloadedFileURL {
                HStack {
                    Image(systemName: "doc.fill")
                        .foregroundStyle(.blue)
                    Text(downloaded.lastPathComponent)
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

            Divider()

            VStack(spacing: 8) {
                if !otherParticipants.isEmpty {
                    Picker("Target", selection: $privateRecipientId) {
                        Text("Current Channel").tag(Int32(0))
                        ForEach(otherParticipants, id: \.id) { member in
                            Text("Private: \(member.nickname)").tag(member.id)
                        }
                    }
                    .pickerStyle(.menu)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                HStack(spacing: 8) {
                    TextField(
                        privateRecipientId == 0 ? "Message channel..." : "Private message...",
                        text: $draftMessage
                    )
                    .textFieldStyle(.roundedBorder)

                    Button {
                        sendDraft()
                    } label: {
                        Image(systemName: "paperplane.fill")
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(draftMessage.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .padding(12)
            .background(.bar)
        }
    }

    @ViewBuilder
    private func messageRow(_ msg: ChatMessageRecord) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Text(msg.invokerName)
                    .font(.caption.weight(.semibold))
                if msg.targetMode == 1 {
                    Text("Private")
                        .font(.caption2.weight(.medium))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.purple.opacity(0.18), in: Capsule())
                }
                Spacer()
                Text(msg.receivedAt, style: .time)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            if let attachment = msg.attachment {
                HStack(spacing: 10) {
                    Image(systemName: isPreviewableImage(name: attachment.fileName) ? "photo" : "paperclip")
                        .foregroundStyle(.blue)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(attachment.fileName)
                            .font(.subheadline.weight(.medium))
                        Text(attachment.remotePath)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Download") {
                        viewModel.downloadChannelFile(
                            remotePath: attachment.remotePath,
                            fileName: attachment.fileName,
                            channelId: attachment.channelId
                        )
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                .padding(10)
                .background(Color.secondary.opacity(0.1), in: RoundedRectangle(cornerRadius: 10))
            } else {
                Text(msg.message)
                    .font(.body)
                    .textSelection(.enabled)
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
    }

    private func sendDraft() {
        let body = draftMessage
        draftMessage = ""
        if privateRecipientId == 0 {
            viewModel.sendChannelMessage(body)
        } else if let peer = otherParticipants.first(where: { $0.id == privateRecipientId }) {
            let uid = peer.uniqueIdentifier.isEmpty ? nil : peer.uniqueIdentifier
            viewModel.sendPrivateMessage(to: peer.id, expectedUid: uid, body: body)
        }
    }
}
