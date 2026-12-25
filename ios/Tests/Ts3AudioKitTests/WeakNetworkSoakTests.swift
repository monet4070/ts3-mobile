import Foundation
import Ts3AudioKit
import XCTest

final class WeakNetworkSoakTests: XCTestCase {
    /// Advance a virtual 20 ms clock. Exercise the same 16-packet loss and
    /// reordering pattern as the Rust relay, plus duplicate delivery to the player.
    func testThreeHoursOfSimulatedPlayoutAcrossEightWraps() throws {
        let frames = 3 * 3600 * 50
        let player = try TalkerJitterBuffer(policy: ReceivePolicy(fixedDelayMs: 60))
        let audio = try OpusVoiceEncoder(inbandFec: false).encode(
            pcm: [Int16](repeating: 0, count: 960))
        let packet = try OpusInfo.inspectPacket(audio)
        XCTAssertEqual(packet.samples, 960)
        XCTAssertFalse(packet.hasFec)

        var peakBytes = 0
        for time in 1...(frames + 4) {
            let now = UInt64(time) * 20_000_000
            func offer(_ id: Int) {
                _ = player.enqueue(
                    packetId: UInt16(truncatingIfNeeded: id), payload: audio, arrivalNanos: now)
            }
            if time <= frames {
                switch time % 16 {
                case 6...8, 15: break
                case 0:
                    offer(time)
                    offer(time - 1)
                    offer(time)
                case 4:
                    offer(time)
                    offer(time)
                default: offer(time)
                }
            } else if time == frames + 1 {
                _ = player.enqueue(
                    packetId: UInt16(truncatingIfNeeded: time), payload: Data(), arrivalNanos: now)
            }
            peakBytes = max(peakBytes, player.bufferedBytes)
            let pcm = player.pullSamples(count: 960, nowNanos: now)
            // Three buffered frames start playout on tick 3. After the last
            // frame only the end marker remains, followed by silence.
            let expectedCount: Int? = (3...(frames + 2)).contains(time) ? 960 : nil
            guard pcm?.count == expectedCount else {
                return XCTFail("unexpected playout duration at tick \(time)")
            }
        }
        XCTAssertEqual(player.packetsReceived, UInt64(frames / 16 * 13 + 1))
        XCTAssertEqual(player.packetsDuplicate, UInt64(frames / 16 * 2))
        XCTAssertEqual(player.plcFramesGenerated, UInt64(frames / 16 * 3))
        XCTAssertEqual(player.fecFramesRecovered, 0)
        XCTAssertEqual(player.packetsLate, 0)
        XCTAssertEqual(player.bufferedBytes, 0)
        XCTAssertLessThanOrEqual(peakBytes, 4 * audio.count)
    }
}
