import Foundation

/// Expected callbacks from the synthetic UDP peer in ts3-session/tests/support/voice.rs.
struct VoiceFixture: Sendable {
    let frames: [(sequence: UInt16, audio: Data)]
    let failureCodes: [UInt64]
    let receivedPackets: UInt64
    let wireFailures: UInt64

    init?(mode: String) {
        switch mode {
        case "--legacy-bundle":
            frames = [
                (.max, Data([0x48, 1, 2])), (0, Data([0x48, 3, 4])),
                (1, Data([0x48, 5, 6])), (2, Data()),
            ]
            failureCodes = []
            receivedPackets = 2
            wireFailures = 0
        case "--voice-boundaries":
            var group = [(UInt16, Data)]()
            for (count, width) in [(3, 176), (4, 1276)] {
                for offset in 0..<count {
                    var audio = Data(repeating: UInt8(offset + 1), count: width)
                    audio[0] = 0x78
                    group.append((65534 &+ UInt16(offset), audio))
                }
            }
            // The peer sends the same pair of bundles encrypted and in plaintext.
            frames = group + group + [(2, Data())]
            failureCodes = []
            receivedPackets = 5
            wireFailures = 0
        case "--voice-copies":
            frames = [
                (.max, Data([0x48, 1, 2])), (0, Data([0x48, 3, 4])),
                (1, Data([0x48, 5, 6])), (3, Data([0x78, 3, 4])),
                (2, Data([0x78, 1, 2])), (4, Data()),
            ]
            failureCodes = []
            receivedPackets = 7
            wireFailures = 0
        case "--voice-failures":
            frames = [(9, Data([0x78, 1, 2])), (10, Data())]
            failureCodes = [5, 1, 3, 3, 3, 3, 3, 4]
            // The unsupported codec is rejected by the session after successful wire parsing.
            receivedPackets = 3
            wireFailures = 7
        default:
            return nil
        }
    }
}
