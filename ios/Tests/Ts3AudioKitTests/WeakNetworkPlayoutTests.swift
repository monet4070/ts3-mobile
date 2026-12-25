import Foundation
import Ts3AudioKit
import XCTest

final class WeakNetworkPlayoutTests: XCTestCase {
    private let start: UInt64 = 1_000_000_000
    private let tick: UInt64 = 20_000_000
    private let samples = Ts3AudioFormat.frameSamples

    private func buffer() throws -> TalkerJitterBuffer {
        try TalkerJitterBuffer(policy: ReceivePolicy(fixedDelayMs: 20))
    }

    private func tone(samples: Int = 960, frequency: Double = 440) throws -> Data {
        let pcm = (0..<samples).map { i in
            Int16(sin(2 * Double.pi * frequency * Double(i) / 48_000) * 10_000)
        }
        return try OpusVoiceEncoder(inbandFec: false).encode(pcm: pcm)
    }

    func testMarkerArrivingFirstLeavesTimeForEarlierAudioDuringPriming() throws {
        let player = try TalkerJitterBuffer(policy: ReceivePolicy(fixedDelayMs: 60))
        let audio = try tone()
        _ = player.enqueue(packetId: 0, payload: Data(), arrivalNanos: start)
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start))
        _ = player.enqueue(packetId: 65_535, payload: audio, arrivalNanos: start + tick)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + 2 * tick))
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 3 * tick))
        XCTAssertEqual(player.packetsLate, 0)
        XCTAssertEqual(player.plcFramesGenerated, 0)
    }

    func testAlreadyQueuedNextTalkspurtUsesItsOwnPrimingDeadline() throws {
        let player = try TalkerJitterBuffer(policy: ReceivePolicy(fixedDelayMs: 60))
        let audio = try tone()
        _ = player.enqueue(packetId: 10, payload: audio, arrivalNanos: start)
        _ = player.enqueue(packetId: 11, payload: Data(), arrivalNanos: start + tick)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + 2 * tick))
        _ = player.enqueue(packetId: 12, payload: audio, arrivalNanos: start + 3 * tick)
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 3 * tick))
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 4 * tick))
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + 6 * tick))
    }

    func testMissingFrameArrivingAfterMarkerCannotRestartSpeech() throws {
        let audio = try tone()
        let player = try buffer()
        _ = player.enqueue(packetId: 65_535, payload: audio, arrivalNanos: start)
        _ = player.enqueue(packetId: 1, payload: Data(), arrivalNanos: start + tick)
        for time in [start, start + tick] {
            XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: time))
        }
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 2 * tick))
        XCTAssertEqual(player.plcFramesGenerated, 1)
        _ = player.enqueue(packetId: 0, payload: audio, arrivalNanos: start + 3 * tick)
        XCTAssertEqual(player.packetsLate, 1)
        XCTAssertEqual(player.bufferedBytes, 0)
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 4 * tick))
        _ = player.enqueue(packetId: 2, payload: audio, arrivalNanos: start + 5 * tick)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + 6 * tick))
    }

    func testLostMarkerBoundsConcealmentAndRetiresTheGapUntilIdle() throws {
        let player = try buffer()
        let audio = try tone()
        _ = player.enqueue(packetId: 10, payload: audio, arrivalNanos: start)
        for step in 0..<4 {
            XCTAssertNotNil(
                player.pullSamples(count: samples, nowNanos: start + UInt64(step) * tick))
        }
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 4 * tick))
        XCTAssertEqual(player.plcFramesGenerated, 3)
        _ = player.enqueue(packetId: 12, payload: audio, arrivalNanos: start + 5 * tick)
        _ = player.enqueue(packetId: 10, payload: audio, arrivalNanos: start + 6 * tick)
        XCTAssertEqual(player.packetsLate, 1)
        XCTAssertEqual(player.packetsDuplicate, 1)
        XCTAssertEqual(player.lastActivityNanos, start)
        XCTAssertEqual(player.bufferedBytes, 0)
        let resume = start + ReceivePolicy.talkerIdleNanos + tick
        XCTAssertTrue(player.isIdle(nowNanos: resume))
        // A speaker ID can be reused even if the audio engine suspended its idle sweep.
        _ = player.enqueue(packetId: 10, payload: audio, arrivalNanos: resume)
        XCTAssertEqual(player.packetsReceived, 2)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: resume))
    }

    func testFutureTenMillisecondFrameCannotShortenMissingTwentyMillisecondFrame() throws {
        let player = try buffer()
        let long = try tone()
        let short = try tone(samples: 480)
        _ = player.enqueue(packetId: 1, payload: long, arrivalNanos: start)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start))
        _ = player.enqueue(packetId: 3, payload: short, arrivalNanos: start + tick)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + tick))
        XCTAssertEqual(player.plcFramesGenerated, 1)
        XCTAssertEqual(player.bufferedBytes, short.count)
        XCTAssertNotNil(player.pullSamples(count: 480, nowNanos: start + 2 * tick))
        XCTAssertEqual(player.bufferedBytes, 0)
    }

    func testBadPacketsCannotMoveTheUnwrapperOrRefreshTheIdleDeadline() throws {
        let player = try buffer()
        let audio = try tone()
        _ = player.enqueue(packetId: 1, payload: audio, arrivalNanos: start)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start))
        for id: UInt16 in [32_000, 64_000] {
            _ = player.enqueue(packetId: id, payload: Data([0xff]), arrivalNanos: start + tick)
        }
        XCTAssertEqual(player.lastActivityNanos, start)
        _ = player.enqueue(packetId: 2, payload: audio, arrivalNanos: start + 2 * tick)
        XCTAssertNotNil(player.pullSamples(count: samples, nowNanos: start + 2 * tick))
        XCTAssertEqual(player.plcFramesGenerated, 0)
        XCTAssertEqual(player.bufferedBytes, 0)
    }

    func testReorderedAudioAcrossWrapMatchesSequentialDecoderExactly() throws {
        let player = try buffer()
        let frames = try [320.0, 440.0, 580.0, 710.0].map { try tone(frequency: $0) }
        for (arrival, index) in [1, 3, 0, 1, 2].enumerated() {
            _ = player.enqueue(
                packetId: 65_534 &+ UInt16(index), payload: frames[index],
                arrivalNanos: start + UInt64(arrival) * 1_000_000)
        }
        _ = player.enqueue(packetId: 2, payload: Data(), arrivalNanos: start + tick)
        let reference = try OpusVoiceDecoder()
        for (index, frame) in frames.enumerated() {
            let pcm = player.pullSamples(count: samples, nowNanos: start + UInt64(index + 1) * tick)
            let expected = try reference.decode(frame)
            XCTAssertTrue(pcm == expected, "PCM mismatch in frame \(index)")
        }
        XCTAssertNil(player.pullSamples(count: samples, nowNanos: start + 5 * tick))
        XCTAssertEqual(player.packetsDuplicate, 1)
        XCTAssertEqual(player.plcFramesGenerated + player.fecFramesRecovered, 0)
    }
}
