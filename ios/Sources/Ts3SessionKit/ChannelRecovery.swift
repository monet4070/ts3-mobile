import Ts3CoreBindings

/// The control operations that can suspend while a session is being replaced.
@MainActor
protocol SessionLink: AnyObject {
    func connect(config: FfiServerConfig, identityMaterial: String) async throws
        -> FfiSessionSnapshot
    func currentSnapshot() async -> FfiSessionSnapshot
    func joinChannel(channelId: Int32, password: String, timeoutMs: UInt64) async
        -> FfiControlOutcome
    func disconnect(timeoutMs: UInt64, reason: String?) async -> FfiDisconnectOutcome
    func disconnectForHandoff() async
    func isTransportConnectedSync() -> Bool
}

/// A credential is valid only for the confirmed visit to this virtual server and channel.
struct ChannelRecovery {
    let serverUid: String?
    let channelId: Int32
    let password: String

    init?(_ snapshot: FfiSessionSnapshot, password: String = "") {
        guard let id = snapshot.currentChannelId, id > 0 else { return nil }
        serverUid = snapshot.serverUid
        channelId = id
        self.password = password
    }

    func matches(_ snapshot: FfiSessionSnapshot) -> Bool {
        serverUid == snapshot.serverUid && channelId == snapshot.currentChannelId
    }

    func canRestore(on snapshot: FfiSessionSnapshot) -> Bool {
        guard let serverUid, !serverUid.isEmpty, snapshot.serverUid == serverUid else {
            return false
        }
        return snapshot.channels.contains { $0.id == channelId }
    }

    static func loginConfig(_ config: FfiServerConfig) -> FfiServerConfig {
        var login = config
        login.defaultChannelId = nil
        login.channelPassword = ""
        return login
    }
}

extension VoiceSessionBridge: SessionLink {}
