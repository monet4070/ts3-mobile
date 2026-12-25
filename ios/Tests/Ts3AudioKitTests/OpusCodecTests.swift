import Foundation
import Ts3AudioKit
import XCTest

final class OpusCodecTests: XCTestCase {
    private func sineWaveFrame(frequencyHz: Double = 440.0, amplitude: Double = 12_000.0, offset: Int = 0) -> [Int16] {
        (0..<Ts3AudioFormat.frameSamples).map { i in
            let t = Double(i + offset) / Double(Ts3AudioFormat.sampleRate)
            return Int16((sin(2.0 * .pi * frequencyHz * t) * amplitude).rounded())
        }
    }

    func testPinnedOpusVersionAndRoundtripEncodeDecode() throws {
        XCTAssertTrue(OpusInfo.versionString.contains("1.6.1"), "unexpected opus version: \(OpusInfo.versionString)")

        let encoder = try OpusVoiceEncoder()
        let decoder = try OpusVoiceDecoder()

        var peakDecoded: Int32 = 0
        for frameIdx in 0..<8 {
            let pcm = sineWaveFrame(offset: frameIdx * Ts3AudioFormat.frameSamples)
            let packet = try encoder.encode(pcm: pcm)
            XCTAssertGreaterThan(packet.count, 0)
            XCTAssertLessThanOrEqual(packet.count, Ts3AudioFormat.maxEncodedBytes)

            let info = try OpusInfo.inspectPacket(packet)
            XCTAssertEqual(info.samples, Ts3AudioFormat.frameSamples)

            let decoded = try decoder.decode(packet, frameSize: info.samples)
            XCTAssertEqual(decoded.count, Ts3AudioFormat.frameSamples)
            for s in decoded {
                peakDecoded = max(peakDecoded, abs(Int32(s)))
            }
        }
        XCTAssertGreaterThan(peakDecoded, 4_000, "decoded sine signal should carry strong audio energy")
    }

    func testPlcAndResetProduceBoundedFramesWithoutError() throws {
        let encoder = try OpusVoiceEncoder()
        let decoder = try OpusVoiceDecoder()

        for frameIdx in 0..<4 {
            let packet = try encoder.encode(pcm: sineWaveFrame(offset: frameIdx * Ts3AudioFormat.frameSamples))
            _ = try decoder.decode(packet)
        }
        let concealed = try decoder.decodePlc(frameSize: Ts3AudioFormat.frameSamples)
        XCTAssertEqual(concealed.count, Ts3AudioFormat.frameSamples)

        try decoder.reset()
        let postReset = try decoder.decodePlc(frameSize: Ts3AudioFormat.frameSamples)
        XCTAssertEqual(postReset.count, Ts3AudioFormat.frameSamples)
    }

    func testInspectRejectsEmptyAndInvalidPackets() {
        XCTAssertThrowsError(try OpusInfo.inspectPacket(Data()))
        XCTAssertThrowsError(try OpusInfo.inspectPacket(Data(repeating: 0xFF, count: 61_441)))
    }
}
