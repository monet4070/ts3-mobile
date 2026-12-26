import SwiftUI
import Ts3CoreBindings

public struct ParticipantDetailSheet: View {
    @ObservedObject var viewModel: SessionViewModel
    public let participant: FfiParticipant
    @Environment(\.dismiss) private var dismiss

    @State private var details: FfiClientDetails?
    @State private var gainValue: Double = 1.0
    @State private var pmText: String = ""
    @State private var pokeReason: String = ""
    @State private var moveChannelId: Int32 = 0
    @State private var pendingKick: KickConfirmation?
    @State private var kickReason: String = ""

    public init(viewModel: SessionViewModel, participant: FfiParticipant) {
        self.viewModel = viewModel
        self.participant = participant
    }

    private var isOwn: Bool {
        participant.id == viewModel.snapshot?.ownClientId
    }

    private var expectedUid: String? {
        participant.uniqueIdentifier.isEmpty ? nil : participant.uniqueIdentifier
    }

    public var body: some View {
        NavigationStack {
            Form {
                Section("Member") {
                    LabeledContent("Nickname", value: participant.nickname)
                    LabeledContent("Talk Power", value: "\(participant.talkPower)")
                    if let version = details?.version {
                        LabeledContent("Client", value: version)
                    }
                    if let platform = details?.platform {
                        LabeledContent("Platform", value: platform)
                    }
                    if let country = details?.country, !country.isEmpty {
                        LabeledContent("Region", value: country)
                    }
                    if let desc = details?.description, !desc.isEmpty {
                        Text(desc).font(.callout)
                    }
                }

                if !isOwn {
                    Section("Local Audio") {
                        Toggle(
                            "Mute Locally",
                            isOn: Binding(
                                get: { viewModel.mutedClientIds.contains(participant.id) },
                                set: { _ in viewModel.toggleParticipantMute(participant.id) }
                            )
                        )
                        VStack(alignment: .leading) {
                            HStack {
                                Text("Volume")
                                Spacer()
                                Text("\(Int((gainValue * 100).rounded()))%")
                                    .monospacedDigit()
                            }
                            Slider(value: $gainValue, in: 0.0...2.0, step: 0.05) { _ in
                                viewModel.setParticipantGain(participant.id, gain: Float(gainValue))
                            }
                        }
                    }

                    Section("Direct Message & Poke") {
                        HStack {
                            TextField("Private message...", text: $pmText)
                            Button("Send") {
                                viewModel.sendPrivateMessage(
                                    to: participant.id,
                                    expectedUid: expectedUid,
                                    body: pmText
                                )
                                pmText = ""
                            }
                            .disabled(pmText.trimmingCharacters(in: .whitespaces).isEmpty)
                        }
                        HStack {
                            TextField("Poke reason (optional)", text: $pokeReason)
                            Button("Poke") {
                                viewModel.pokeParticipant(
                                    clientId: participant.id,
                                    expectedUid: expectedUid,
                                    reason: pokeReason
                                )
                                pokeReason = ""
                            }
                        }
                    }

                    Section("Moderation (UID-Verified)") {
                        Button(participant.isTalker ? "Revoke Talker" : "Grant Talker") {
                            viewModel.setClientTalker(
                                clientId: participant.id,
                                expectedUid: expectedUid,
                                grant: !participant.isTalker
                            )
                        }

                        if let channels = viewModel.snapshot?.channels, !channels.isEmpty {
                            Picker("Move To Channel", selection: $moveChannelId) {
                                ForEach(channels, id: \.id) { ch in
                                    Text(ch.name).tag(ch.id)
                                }
                            }
                            Button("Move Member") {
                                viewModel.moveClient(
                                    clientId: participant.id,
                                    expectedUid: expectedUid,
                                    toChannelId: moveChannelId
                                )
                            }
                            .disabled(moveChannelId <= 0 || moveChannelId == participant.channelId)
                        }

                        TextField("Kick reason (optional)", text: $kickReason)
                        Button("Kick from Channel", role: .destructive) {
                            requestKick(.channel)
                        }
                        Button("Kick from Server", role: .destructive) {
                            requestKick(.server)
                        }
                        if let notice = viewModel.lastActionNotice {
                            Text(notice).font(.callout)
                        }
                    }
                } else {
                    Section("Talk Power") {
                        Button("Request Talk Power") {
                            viewModel.requestTalkPower(requested: true, message: "Requesting talk power")
                        }
                        Button("Cancel Talk Power Request") {
                            viewModel.requestTalkPower(requested: false)
                        }
                    }
                }
            }
            .navigationTitle(participant.nickname)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .alert(item: $pendingKick) { target in
            Alert(
                title: Text(target.title),
                primaryButton: .destructive(Text("Kick")) { viewModel.confirmKick(target) },
                secondaryButton: .cancel()
            )
        }
        .onAppear {
            gainValue = Double(viewModel.gainForParticipant(participant.id))
            moveChannelId = viewModel.ownChannelId ?? participant.channelId
        }
        .task {
            let res = await viewModel.fetchClientInfo(participant.id)
            details = res.details
        }
    }

    private func requestKick(_ scope: FfiKickScope) {
        pendingKick = KickConfirmation(
            participant: participant, scope: scope, reason: kickReason,
            epoch: viewModel.coordinator.connectionEpoch
        )
    }
}
