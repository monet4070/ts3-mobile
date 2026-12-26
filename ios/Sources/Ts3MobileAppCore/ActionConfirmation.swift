import Foundation
import Ts3CoreBindings

struct FileDeletion: Identifiable {
    let id = UUID()
    let name: String
    let directory: String
    let channelId: Int32
    let epoch: UInt64
    let generation: UInt64
}

struct KickConfirmation: Identifiable {
    let id = UUID()
    let participant: FfiParticipant
    let scope: FfiKickScope
    let reason: String
    let epoch: UInt64

    var title: String {
        let destination = scope == .channel ? "channel" : "server"
        return "Kick \(participant.nickname) from the \(destination)?"
    }

    func matches(_ snapshot: FfiSessionSnapshot?, epoch current: UInt64) -> Bool {
        guard epoch == current, !participant.uniqueIdentifier.isEmpty,
            participant.id != snapshot?.ownClientId
        else { return false }
        return snapshot?.participants.contains {
            $0.id == participant.id && $0.uniqueIdentifier == participant.uniqueIdentifier
                && (scope == .server || $0.channelId == participant.channelId)
        } == true
    }
}

extension SessionViewModel {
    func prepareDeletion(named name: String) -> FileDeletion? {
        guard let channelId = ownChannelId else {
            fileErrorBanner = "No active channel. Reopen the file list."
            return nil
        }
        return FileDeletion(
            name: name, directory: currentFileDirectory, channelId: channelId,
            epoch: coordinator.connectionEpoch, generation: fileRequestGeneration
        )
    }

    func isCurrent(_ target: FileDeletion) -> Bool {
        fileRequestGeneration == target.generation && coordinator.connectionEpoch == target.epoch
            && ownChannelId == target.channelId && currentFileDirectory == target.directory
    }

    func confirmKick(_ target: KickConfirmation) {
        guard target.matches(snapshot, epoch: coordinator.connectionEpoch) else {
            lastActionNotice = "Cannot verify this member. Reopen the member list."
            return
        }
        kickClient(
            clientId: target.participant.id, expectedUid: target.participant.uniqueIdentifier,
            scope: target.scope, reason: target.reason, confirmation: target
        )
    }
}
