import Foundation

/// Extends TeamSpeak's wrapping 16-bit voice packet ID into a stable signed sequence.
public struct PacketSequenceUnwrapper: Sendable {
    private var highestRaw: Int?
    private var highestExtended: Int64 = 0

    public init() {}

    public mutating func unwrap(_ packetId: UInt16) -> Int64 {
        let raw = Int(packetId)
        guard let previousRaw = highestRaw else {
            highestRaw = raw
            highestExtended = Int64(raw)
            return highestExtended
        }
        let delta = Self.signedPacketDistance16(previous: previousRaw, current: raw)
        let extended = highestExtended + Int64(delta)
        if delta > 0 {
            highestRaw = raw
            highestExtended = extended
        }
        return extended
    }

    public mutating func reset() {
        highestRaw = nil
        highestExtended = 0
    }

    public static func signedPacketDistance16(previous: Int, current: Int) -> Int {
        ((current - previous + 0x8000) & 0xFFFF) - 0x8000
    }
}
