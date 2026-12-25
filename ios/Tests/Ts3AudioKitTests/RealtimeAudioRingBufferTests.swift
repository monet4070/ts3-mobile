import Foundation
import XCTest

@testable import Ts3AudioKit

final class RealtimeAudioRingBufferTests: XCTestCase {
    private let scale: Float = 1.0 / 32_768.0

    private func render(_ ring: SpscAudioRingBuffer, count: Int) -> [Float] {
        var output = [Float](repeating: 99, count: count)
        output.withUnsafeMutableBufferPointer { buffer in
            ring.renderFloat(into: buffer.baseAddress!, count: count, scale: scale)
        }
        return output
    }

    func testContinuousFramesPreserveOrderAndFillUnderrunsWithSilence() {
        let ring = SpscAudioRingBuffer(capacity: 8)
        XCTAssertEqual(render(ring, count: 4), [0, 0, 0, 0])

        let first: [Int16] = [1, 2, 3, 4]
        let second: [Int16] = [11, 12, 13, 14]
        first.withUnsafeBufferPointer { XCTAssertTrue(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        second.withUnsafeBufferPointer { XCTAssertFalse(ring.writeFrame($0.baseAddress!, count: 8)) }
        second.withUnsafeBufferPointer { XCTAssertTrue(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        XCTAssertEqual(ring.availableSamples, 8)

        let firstHalf = render(ring, count: 4)
        XCTAssertEqual(firstHalf, first.map { Float($0) * scale })
        let secondHalf = render(ring, count: 4)
        XCTAssertEqual(secondHalf, second.map { Float($0) * scale })
        XCTAssertEqual(render(ring, count: 2), [0, 0])
        XCTAssertEqual(ring.availableSamples, 0)
    }

    func testOverflowDropsWholeFramesAndPartialWritesAreBounded() {
        let ring = SpscAudioRingBuffer(capacity: 8)
        let frame: [Int16] = [5, 6, 7, 8]
        for _ in 0..<2 {
            frame.withUnsafeBufferPointer { XCTAssertTrue(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        }
        frame.withUnsafeBufferPointer { XCTAssertFalse(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        XCTAssertEqual(ring.availableSamples, 8)

        _ = render(ring, count: 8)
        let overflow: [Int16] = Array(repeating: 7, count: 12)
        let accepted = overflow.withUnsafeBufferPointer { ring.write($0.baseAddress!, count: $0.count) }
        XCTAssertEqual(accepted, 8)
        let rejected = overflow.withUnsafeBufferPointer { ring.write($0.baseAddress!, count: $0.count) }
        XCTAssertEqual(rejected, 0)
        XCTAssertEqual(render(ring, count: 8), Array(repeating: Float(7) * scale, count: 8))
        XCTAssertEqual(render(ring, count: 8), Array(repeating: Float(0), count: 8))
    }

    func testRingClearDiscardsQueuedAudioWithoutDeallocationAndRemainsReusable() {
        let ring = SpscAudioRingBuffer(capacity: 16)
        let frame: [Int16] = Array(repeating: 9, count: 8)
        frame.withUnsafeBufferPointer { XCTAssertTrue(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        XCTAssertEqual(ring.availableSamples, 8)

        ring.clear()

        XCTAssertEqual(ring.availableSamples, 0)
        XCTAssertEqual(render(ring, count: 8), Array(repeating: Float(0), count: 8))
        let replacement: [Int16] = Array(repeating: 3, count: 8)
        replacement.withUnsafeBufferPointer { XCTAssertTrue(ring.writeFrame($0.baseAddress!, count: $0.count)) }
        XCTAssertEqual(render(ring, count: 8), Array(repeating: Float(3) * scale, count: 8))
    }

    func testPipelineResetAndClearEmptyOnlyTheRealtimeBuffer() throws {
        let encoder = try OpusVoiceEncoder()
        let packet = try encoder.encode(pcm: [Int16](repeating: 1_000, count: Ts3AudioFormat.frameSamples))
        let pipeline = VoiceReceivePipeline(policy: ReceivePolicy(adaptive: false, fixedDelayMs: 20))
        let t0: UInt64 = 2_000_000_000
        for index in 0..<4 {
            pipeline.enqueue(
                clientId: 1,
                packetId: UInt16(index + 1),
                encodedData: packet,
                arrivalNanos: t0 + UInt64(index) * 20_000_000
            )
        }
        XCTAssertTrue(pipeline.produceRealtimeFrame(nowNanos: t0 + 100_000_000))
        XCTAssertGreaterThan(pipeline.realtimeBufferedSamples, 0)

        var output = [Float](repeating: 1, count: 256)
        output.withUnsafeMutableBufferPointer { buffer in
            pipeline.renderFloat(into: buffer)
        }
        XCTAssertGreaterThan(output.map { abs($0) }.max() ?? 0, 0)

        pipeline.clearRealtimeBuffer()
        XCTAssertEqual(pipeline.realtimeBufferedSamples, 0)
        output = [Float](repeating: 1, count: 256)
        output.withUnsafeMutableBufferPointer { buffer in
            pipeline.renderFloat(into: buffer)
        }
        XCTAssertEqual(output, Array(repeating: Float(0), count: 256))

        pipeline.reset()
        XCTAssertEqual(pipeline.realtimeBufferedSamples, 0)
        let t1 = t0 + 1_000_000_000
        pipeline.enqueue(clientId: 1, packetId: 10, encodedData: packet, arrivalNanos: t1)
        XCTAssertTrue(pipeline.produceRealtimeFrame(nowNanos: t1 + 100_000_000))
        XCTAssertGreaterThan(pipeline.realtimeBufferedSamples, 0)
        pipeline.reset()
        XCTAssertEqual(pipeline.realtimeBufferedSamples, 0)
    }

    private final class RingTestState: @unchecked Sendable {
        private let lock = NSLock()
        private var underrunCount = 0
        private var orderingIsValid = true
        private(set) var detail = ""

        func recordUnderrun() {
            lock.lock()
            underrunCount += 1
            lock.unlock()
        }

        func recordMismatch(_ detail: String) {
            lock.lock()
            orderingIsValid = false
            self.detail = detail
            lock.unlock()
        }

        func snapshot() -> (underruns: Int, orderingValid: Bool, detail: String) {
            lock.lock()
            defer { lock.unlock() }
            return (underrunCount, orderingIsValid, detail)
        }
    }

    func testConcurrentSingleProducerAndSingleConsumerPreserveFrameIntegrity() {
        let ring = SpscAudioRingBuffer(capacity: 1_024)
        let frameSamples = 64
        let frameCount = 10_000
        let scale = self.scale
        let start = DispatchSemaphore(value: 0)
        let finished = DispatchGroup()
        let state = RingTestState()

        DispatchQueue(label: "test.ring.producer").async {
            start.wait()
            defer { finished.leave() }
            var next = 0
            while next < frameCount {
                let value = Int16(next + 1)
                let frame = [Int16](repeating: value, count: frameSamples)
                let accepted = frame.withUnsafeBufferPointer {
                    ring.writeFrame($0.baseAddress!, count: frameSamples)
                }
                if accepted {
                    next += 1
                } else {
                    sched_yield()
                }
            }
        }
        DispatchQueue(label: "test.ring.consumer").async {
            start.wait()
            defer { finished.leave() }
            var expected = 1
            var output = [Float](repeating: 0, count: frameSamples)
            while expected <= frameCount {
                output.withUnsafeMutableBufferPointer { buffer in
                    ring.renderFloat(into: buffer.baseAddress!, count: frameSamples, scale: scale)
                }
                let decoded = output.map { Int16(($0 / scale).rounded()) }
                if decoded.allSatisfy({ $0 == 0 }) {
                    state.recordUnderrun()
                    sched_yield()
                    continue
                }
                let uniform = decoded.allSatisfy { $0 == decoded[0] }
                if !uniform || Int(decoded[0]) != expected {
                    state.recordMismatch("decoded=\(decoded[0]) expected=\(expected) uniform=\(uniform)")
                    return
                }
                expected += 1
            }
        }
        finished.enter()
        finished.enter()
        start.signal()
        start.signal()

        XCTAssertEqual(finished.wait(timeout: .now() + 5), .success)
        let snapshot = state.snapshot()
        XCTAssertTrue(snapshot.orderingValid, snapshot.detail)
        XCTAssertGreaterThanOrEqual(snapshot.underruns, 0)
        XCTAssertEqual(ring.availableSamples, 0)
    }
}
