import Foundation
import Ts3AudioKit
import XCTest

final class JitterAndMixerTests: XCTestCase {
    private func encodeToneFrames(count: Int, freq: Double = 520.0) throws -> [Data] {
        let encoder = try OpusVoiceEncoder()
        return try (0..<count).map { idx in
            let pcm: [Int16] = (0..<Ts3AudioFormat.frameSamples).map { i in
                let t = Double(idx * Ts3AudioFormat.frameSamples + i) / Double(Ts3AudioFormat.sampleRate)
                return Int16((sin(2.0 * .pi * freq * t) * 10_000.0).rounded())
            }
            return try encoder.encode(pcm: pcm)
        }
    }

    func testPacketSequenceUnwrapperHandles16BitRolloverAndReorder() {
        var unwrapper = PacketSequenceUnwrapper()
        XCTAssertEqual(unwrapper.unwrap(65_534), 65_534)
        XCTAssertEqual(unwrapper.unwrap(65_535), 65_535)
        XCTAssertEqual(unwrapper.unwrap(0), 65_536)
        XCTAssertEqual(unwrapper.unwrap(2), 65_538)
        // Reordered packet 1 arrives after 2.
        XCTAssertEqual(unwrapper.unwrap(1), 65_537)
        // Duplicate 65535 still unwraps behind highest without advancing highest.
        XCTAssertEqual(unwrapper.unwrap(65_535), 65_535)
    }

    func testJitterBufferReordersDeduplicatesConcealsAndEndsCleanly() throws {
        let frames = try encodeToneFrames(count: 6)
        let buffer = try TalkerJitterBuffer(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 40))

        let t0: UInt64 = 1_000_000_000
        // Deliver packets out of order (0, 2, 1) plus duplicate 1, skip packet 3 (loss), then 4 + end marker.
        _ = buffer.enqueue(packetId: 65_535, payload: frames[0], arrivalNanos: t0)
        _ = buffer.enqueue(packetId: 1, payload: frames[2], arrivalNanos: t0 + 20_000_000)
        _ = buffer.enqueue(packetId: 0, payload: frames[1], arrivalNanos: t0 + 25_000_000)
        _ = buffer.enqueue(packetId: 0, payload: frames[1], arrivalNanos: t0 + 26_000_000) // duplicate
        _ = buffer.enqueue(packetId: 3, payload: frames[4], arrivalNanos: t0 + 80_000_000) // gap at pkt 2
        _ = buffer.enqueue(packetId: 4, payload: Data(), arrivalNanos: t0 + 100_000_000)   // end marker

        XCTAssertEqual(buffer.packetsDuplicate, 1)

        var renderedFrames = 0
        for step in 0..<10 {
            let now = t0 + UInt64(step) * 20_000_000
            if let pcm = buffer.pullSamples(count: Ts3AudioFormat.frameSamples, nowNanos: now) {
                XCTAssertEqual(pcm.count, Ts3AudioFormat.frameSamples)
                renderedFrames += 1
            }
        }
        // Expect 5 audible frames (packets 65535, 0, 1, recovered/PLC 2, 3), then silence after end marker.
        XCTAssertEqual(renderedFrames, 5)
        XCTAssertGreaterThanOrEqual(buffer.plcFramesGenerated + buffer.fecFramesRecovered, 1)
        XCTAssertNil(buffer.pullSamples(count: Ts3AudioFormat.frameSamples, nowNanos: t0 + 300_000_000))
    }

    func testParticipantMixerPriorityDuckingAndSoftLimiter() {
        var mixer = ParticipantGainMixer()
        let loudTone = [Int16](repeating: 25_000, count: Ts3AudioFormat.frameSamples)
        let normalTone = [Int16](repeating: 10_000, count: Ts3AudioFormat.frameSamples)

        // Two loud inputs must be safely limited without overflow.
        let limited = mixer.mix(
            inputs: [
                .init(clientId: 1, samples: loudTone, gain: 1.0),
                .init(clientId: 2, samples: loudTone, gain: 1.0),
            ],
            sampleCount: Ts3AudioFormat.frameSamples,
            priorityDuckingEnabled: false
        )
        XCTAssertEqual(limited.count, Ts3AudioFormat.frameSamples)
        let maxAbs = limited.map { abs(Int32($0)) }.max() ?? 0
        XCTAssertLessThanOrEqual(maxAbs, Int32(PcmLimiter.ceiling) + 2)

        // Priority speaker must duck non-priority speaker by ~-10 dB.
        mixer.reset()
        let ducked = mixer.mix(
            inputs: [
                .init(clientId: 10, samples: [Int16](repeating: 1_000, count: Ts3AudioFormat.frameSamples), gain: 1.0, prioritySpeaker: true),
                .init(clientId: 11, samples: normalTone, gain: 1.0, prioritySpeaker: false),
            ],
            sampleCount: Ts3AudioFormat.frameSamples,
            priorityDuckingEnabled: true
        )
        let tailSample = Int32(ducked.last ?? 0)
        // 1000 (priority) + ~3162 (10000 * 0.3162) ~= 4162, well below unducked 11000.
        XCTAssertLessThan(tailSample, 5_500)
        XCTAssertGreaterThan(tailSample, 3_500)
    }

    func testVoiceReceivePipelineMultiSpeakerMuteAndFloatRender() throws {
        let framesA = try encodeToneFrames(count: 5, freq: 440.0)
        let framesB = try encodeToneFrames(count: 5, freq: 880.0)
        let pipeline = VoiceReceivePipeline(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 40))

        let t0: UInt64 = 5_000_000_000
        for i in 0..<5 {
            pipeline.enqueue(clientId: 1, packetId: UInt16(i + 1), encodedData: framesA[i], arrivalNanos: t0 + UInt64(i) * 20_000_000)
            pipeline.enqueue(clientId: 2, packetId: UInt16(i + 1), encodedData: framesB[i], arrivalNanos: t0 + UInt64(i) * 20_000_000)
        }
        pipeline.setMuted(clientId: 2, isMuted: true)

        var floatOut = [Float](repeating: 0, count: 512)
        XCTAssertTrue(pipeline.produceRealtimeFrame(nowNanos: t0 + 100_000_000))
        XCTAssertGreaterThan(pipeline.realtimeBufferedSamples, 0)
        floatOut.withUnsafeMutableBufferPointer { buf in
            pipeline.renderFloat(into: buf, nowNanos: t0 + 100_000_000)
        }
        let maxFloat = floatOut.map { abs($0) }.max() ?? 0
        XCTAssertGreaterThan(maxFloat, 0.05)
        XCTAssertLessThanOrEqual(maxFloat, 1.0)
        XCTAssertEqual(pipeline.stats().trackedSpeakers, 2)
        XCTAssertTrue(pipeline.stats().activeSpeakerIds.contains(1))

        // After idle timeout, idle speakers are evicted cleanly.
        for _ in 0..<20 {
            _ = pipeline.pullMixedPcm(nowNanos: t0 + 4_000_000_000)
        }
        XCTAssertEqual(pipeline.stats().trackedSpeakers, 0)
    }

    func testPcmFrameAssemblerChunks960SamplesAndEmitsEndMarker() {
        var assembler = PcmFrameAssembler(frameSamples: 960)
        let chunk500 = [Float](repeating: 0.5, count: 500)

        let r1 = chunk500.withUnsafeBufferPointer { assembler.appendFloatSamples($0, transmitting: true) }
        XCTAssertEqual(r1.frames.count, 0)
        XCTAssertFalse(r1.emitEndMarker)
        XCTAssertEqual(r1.rmsLevel, 0.5, accuracy: 0.001)

        let r2 = chunk500.withUnsafeBufferPointer { assembler.appendFloatSamples($0, transmitting: true) }
        XCTAssertEqual(r2.frames.count, 1)
        XCTAssertEqual(r2.frames[0].count, 960)
        XCTAssertFalse(r2.emitEndMarker)

        // Stopping transmission emits exactly one end-of-talkspurt marker.
        let r3 = chunk500.withUnsafeBufferPointer { assembler.appendFloatSamples($0, transmitting: false) }
        XCTAssertTrue(r3.emitEndMarker)
        let r4 = chunk500.withUnsafeBufferPointer { assembler.appendFloatSamples($0, transmitting: false) }
        XCTAssertFalse(r4.emitEndMarker)
    }
}
