import Foundation
import XCTest

@testable import Ts3AudioKit

final class PlaybackMuteTests: XCTestCase {
    private func fill(_ p: VoiceReceivePipeline) throws {
        let packet = try OpusVoiceEncoder().encode(pcm: [Int16](repeating: 1_000, count: 960))
        for index in 0..<8 {
            p.enqueue(
                clientId: 1, packetId: UInt16(index + 1), encodedData: packet,
                arrivalNanos: 2_000_000_000 + UInt64(index) * 20_000_000)
        }
        for i in 0..<8 {
            _ = p.produceRealtimeFrame(nowNanos: 2_200_000_000 + UInt64(i) * 20_000_000)
        }
    }
    private func render(_ pipeline: VoiceReceivePipeline) -> [Float] {
        var buffer = [Float](repeating: 1, count: 7_680)
        buffer.withUnsafeMutableBufferPointer {
            pipeline.renderRealtime(into: $0.baseAddress!, sampleCount: $0.count)
        }
        return buffer
    }

    func testOutputMuteSilencesQueuedSamplesEvenWhenReleasedBeforeNextRender() throws {
        for release in [false, true] {
            let pipeline = VoiceReceivePipeline(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 20))
            try fill(pipeline)
            XCTAssertGreaterThan(pipeline.realtimeBufferedSamples, 0)
            pipeline.setOutputMuted(true)
            if release { pipeline.setOutputMuted(false) }
            XCTAssertFalse(render(pipeline).contains { $0 != 0 })
            pipeline.setOutputMuted(false)
            try fill(pipeline)
            XCTAssertTrue(render(pipeline).contains { $0 != 0 })
        }
    }

    func testMuteAndGainSurviveChannelChangeButNotClientIdReuseInNewSession() throws {
        for mute in [true, false] {
            let pipeline = VoiceReceivePipeline(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 20))
            if mute {
                pipeline.setMuted(clientId: 1, isMuted: true)
            } else {
                pipeline.setGain(clientId: 1, gain: 0)
            }
            pipeline.resetForChannelChange()
            try fill(pipeline)
            XCTAssertFalse(render(pipeline).contains { $0 != 0 })
            pipeline.reset()
            try fill(pipeline)
            XCTAssertTrue(render(pipeline).contains { $0 != 0 })
        }
    }
}
