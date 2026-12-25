import Foundation
import Ts3CoreBindings

public struct ChatMessageRecord: Identifiable, Equatable, Sendable {
    public let id: UUID
    public let targetMode: Int32
    public let invokerId: Int32
    public let invokerName: String
    public let invokerUid: String
    public let targetClientId: Int32?
    public let message: String
    public let attachment: FfiChannelAttachment?
    public let receivedAt: Date

    public init(
        id: UUID = UUID(),
        targetMode: Int32,
        invokerId: Int32,
        invokerName: String,
        invokerUid: String,
        targetClientId: Int32?,
        message: String,
        attachment: FfiChannelAttachment?,
        receivedAt: Date = Date()
    ) {
        self.id = id
        self.targetMode = targetMode
        self.invokerId = invokerId
        self.invokerName = invokerName
        self.invokerUid = invokerUid
        self.targetClientId = targetClientId
        self.message = message
        self.attachment = attachment
        self.receivedAt = receivedAt
    }
}

public struct PokeRecord: Identifiable, Equatable, Sendable {
    public let id: UUID
    public let invokerId: Int32
    public let invokerName: String
    public let invokerUid: String
    public let message: String
    public let receivedAt: Date

    public init(
        id: UUID = UUID(),
        invokerId: Int32,
        invokerName: String,
        invokerUid: String,
        message: String,
        receivedAt: Date = Date()
    ) {
        self.id = id
        self.invokerId = invokerId
        self.invokerName = invokerName
        self.invokerUid = invokerUid
        self.message = message
        self.receivedAt = receivedAt
    }
}

extension ChatMessageRecord {
    init(event: FfiTextMessageEvent) {
        self.init(
            targetMode: event.targetMode, invokerId: event.invokerId,
            invokerName: event.invokerName, invokerUid: event.invokerUid,
            targetClientId: event.targetClientId, message: event.message,
            attachment: Self.extractAttachment(from: event.message)
        )
    }

    private static func extractAttachment(from body: String) -> FfiChannelAttachment? {
        if let direct = parseChannelAttachment(
            reference: body.trimmingCharacters(in: .whitespacesAndNewlines))
        {
            return direct
        }
        guard let start = body.range(of: "[url="),
            let end = body[start.upperBound...].firstIndex(of: "]")
        else {
            return nil
        }
        return parseChannelAttachment(reference: String(body[start.upperBound..<end]))
    }
}

extension PokeRecord {
    init(event: FfiPokeEvent) {
        self.init(
            invokerId: event.invokerId, invokerName: event.invokerName,
            invokerUid: event.invokerUid, message: event.message
        )
    }
}
