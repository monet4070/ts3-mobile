enum ChannelFixture: String {
    case confirmed = "--channel-confirmed"
    case denied = "--channel-denied"
    case unconfirmed = "--channel-unconfirmed"

    private enum Failure: Error {
        case membership, permissions, disconnect
    }

    func check(_ client: FfiTs3Client) async throws {
        let result = await client.joinChannel(channelId: 2, password: "", timeoutMs: 800)
        let snapshot = await client.currentSnapshot()
        guard snapshot.currentChannelId == (self == .confirmed ? 2 : 1) else {
            throw Failure.membership
        }
        switch self {
        case .confirmed:
            let own = snapshot.participants.first { $0.id == snapshot.ownClientId }
            guard result.status == .accepted, own?.channelGroupId == 9, own?.talkPower == 25 else {
                throw Failure.permissions
            }
        case .denied:
            guard result.status == .rejected, result.errorCode == 2568 else {
                throw Failure.permissions
            }
        case .unconfirmed:
            guard result.status == .unknown else { throw Failure.membership }
        }
        guard await client.disconnectBounded(timeoutMs: 3000, reason: nil) == .serverConfirmed
        else {
            throw Failure.disconnect
        }
        await client.close()
        print("Swift channel fixture passed \(rawValue)")
    }
}
