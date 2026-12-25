import SwiftUI
import Ts3CoreBindings

public struct ChannelTreeView: View {
    @ObservedObject var viewModel: SessionViewModel
    @State private var selectedParticipant: FfiParticipant?
    @State private var passwordChannel: FfiChannel?
    @State private var passwordInput: String = ""
    @State private var showCreateChannel = false
    @State private var newChannelName = ""
    @State private var newChannelTopic = ""
    @State private var newChannelPassword = ""
    @State private var infoChannel: FfiChannel?
    @State private var infoDetails: FfiChannelDetails?

    public init(viewModel: SessionViewModel) {
        self.viewModel = viewModel
    }

    public var body: some View {
        List {
            ForEach(viewModel.flattenedChannels, id: \.channel.id) { row in
                channelSection(row)
            }
        }
        #if os(iOS)
        .listStyle(.insetGrouped)
        #endif
        .toolbar {
            ToolbarItem(placement: .automatic) {
                Button {
                    showCreateChannel = true
                } label: {
                    Image(systemName: "folder.badge.plus")
                }
                .help("Create Temporary Channel")
            }
        }
        .sheet(item: $selectedParticipant) { participant in
            ParticipantDetailSheet(viewModel: viewModel, participant: participant)
        }
        .sheet(item: $passwordChannel) { channel in
            NavigationStack {
                Form {
                    Section("Join \"\(channel.name)\"") {
                        SecureField("Channel Password", text: $passwordInput)
                        Button("Join Channel") {
                            viewModel.joinChannel(channel.id, password: passwordInput)
                            passwordInput = ""
                            passwordChannel = nil
                        }
                    }
                }
                .navigationTitle("Password Required")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") {
                            passwordInput = ""
                            passwordChannel = nil
                        }
                    }
                }
            }
        }
        .sheet(isPresented: $showCreateChannel) {
            NavigationStack {
                Form {
                    Section("Temporary Channel") {
                        TextField("Channel Name", text: $newChannelName)
                        TextField("Topic (optional)", text: $newChannelTopic)
                        SecureField("Password (optional)", text: $newChannelPassword)
                        Button("Create") {
                            viewModel.createTemporaryChannel(
                                name: newChannelName,
                                parentId: 0,
                                password: newChannelPassword,
                                topic: newChannelTopic
                            )
                            newChannelName = ""
                            newChannelTopic = ""
                            newChannelPassword = ""
                            showCreateChannel = false
                        }
                        .disabled(newChannelName.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
                .navigationTitle("New Channel")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { showCreateChannel = false }
                    }
                }
            }
        }
        .sheet(item: $infoChannel) { ch in
            NavigationStack {
                Form {
                    Section("Channel") {
                        LabeledContent("Name", value: infoDetails?.name ?? ch.name)
                        if let topic = infoDetails?.topic ?? ch.topic, !topic.isEmpty {
                            LabeledContent("Topic", value: topic)
                        }
                        if let needed = infoDetails?.neededTalkPower {
                            LabeledContent("Needed Talk Power", value: "\(needed)")
                        }
                        if let desc = infoDetails?.description, !desc.isEmpty {
                            Text(desc)
                                .font(.callout)
                        }
                    }
                }
                .navigationTitle("Channel Info")
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Done") { infoChannel = nil }
                    }
                }
            }
            .task {
                infoDetails = nil
                let res = await viewModel.fetchChannelInfo(ch.id)
                infoDetails = res.details
            }
        }
    }

    @ViewBuilder
    private func channelSection(_ row: FfiChannelRow) -> some View {
        let isCurrent = row.channel.id == viewModel.ownChannelId
        let members = (viewModel.snapshot?.participants ?? []).filter { $0.channelId == row.channel.id }
        let activeSpeakers = viewModel.voiceStats?.activeSpeakerIds ?? []
        let spacer = parseChannelSpacer(name: row.channel.name, parentId: row.channel.parentId)

        Section {
            if let spacer, members.isEmpty {
                Text(spacer.label.isEmpty ? "────────" : spacer.label)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .frame(
                        maxWidth: .infinity,
                        alignment: spacer.style == .center ? .center : (spacer.style == .right ? .trailing : .leading)
                    )
            } else {
                HStack {
                    Button {
                        if !isCurrent {
                            if row.channel.hasPassword {
                                passwordChannel = row.channel
                            } else {
                                viewModel.joinChannel(row.channel.id)
                            }
                        }
                    } label: {
                        HStack {
                            Image(systemName: isCurrent ? "speaker.wave.2.fill" : "folder")
                                .foregroundStyle(isCurrent ? .blue : .secondary)
                            Text(row.channel.name)
                                .fontWeight(isCurrent ? .semibold : .regular)
                                .foregroundStyle(.primary)
                            Spacer()
                            if row.channel.hasPassword {
                                Image(systemName: "lock.fill")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Text("\(members.count)")
                                .font(.caption.monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                    }
                    .buttonStyle(.plain)

                    Button {
                        infoChannel = row.channel
                    } label: {
                        Image(systemName: "info.circle")
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.borderless)
                }
                .padding(.leading, CGFloat(min(row.depth, 5)) * 12)
            }

            ForEach(members, id: \.id) { member in
                let isOwn = member.id == viewModel.snapshot?.ownClientId
                let speaking = activeSpeakers.contains(member.id) || (isOwn && viewModel.isPttPressed)
                let muted = viewModel.mutedClientIds.contains(member.id)
                Button {
                    selectedParticipant = member
                } label: {
                    HStack(spacing: 8) {
                        Circle()
                            .fill(speaking ? Color.green : Color.secondary.opacity(0.35))
                            .frame(width: 9, height: 9)
                        Text(member.nickname)
                            .font(.subheadline)
                            .foregroundStyle(.primary)
                        if isOwn {
                            Text("(You)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        if member.isPrioritySpeaker {
                            Image(systemName: "star.fill")
                                .font(.caption2)
                                .foregroundStyle(.yellow)
                        }
                        if member.isAway {
                            Image(systemName: "moon.zzz.fill")
                                .font(.caption2)
                                .foregroundStyle(.orange)
                        }
                        if member.isOutputMuted {
                            Image(systemName: "speaker.slash")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        } else if member.isInputMuted {
                            Image(systemName: "mic.slash")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        if !isOwn && muted {
                            Image(systemName: "speaker.slash.fill")
                                .font(.caption)
                                .foregroundStyle(.red)
                        }
                    }
                    .padding(.leading, CGFloat(min(row.depth, 5)) * 12 + 18)
                }
                .buttonStyle(.plain)
            }
        }
    }
}

extension FfiParticipant: Identifiable {}
extension FfiChannel: Identifiable {}
