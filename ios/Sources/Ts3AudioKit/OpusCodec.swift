import COpus
import Foundation

public enum Ts3AudioFormat {
    public static let sampleRate: Int = 48_000
    public static let channels: Int = 1
    public static let frameDurationMs: Int = 20
    public static let frameSamples: Int = 960
    public static let defaultBitrate: Int32 = 32_000
    public static let maxEncodedBytes: Int = 1_275
    public static let maxDecodeSamples: Int = 5_760
}

public enum OpusCodecError: Error, Equatable, Sendable {
    case invalidFrameSize(Int)
    case invalidPacketSize(Int)
    case invalidPacketFraming
    case nativeError(operation: String, code: Int32, message: String)
}

public struct OpusPacketInfo: Equatable, Sendable {
    public let samples: Int
    public let hasFec: Bool
    public let timingUncertain: Bool

    public init(samples: Int, hasFec: Bool = false, timingUncertain: Bool = false) {
        self.samples = samples
        self.hasFec = hasFec
        self.timingUncertain = timingUncertain
    }
}

public enum OpusInfo {
    public static var versionString: String {
        guard let ptr = opus_get_version_string() else { return "unknown" }
        return String(cString: ptr)
    }

    public static func inspectPacket(_ packet: Data) throws -> OpusPacketInfo {
        guard (1...61_440).contains(packet.count) else {
            throw OpusCodecError.invalidPacketSize(packet.count)
        }
        return try packet.withUnsafeBytes { rawBuffer in
            let ptr = rawBuffer.bindMemory(to: UInt8.self).baseAddress!
            let length = Int32(packet.count)
            var toc: UInt8 = 0
            var frames = Array<UnsafePointer<UInt8>?>(repeating: nil, count: 48)
            var sizes = Array<Int16>(repeating: 0, count: 48)
            var payloadOffset: Int32 = 0
            let parsed = opus_packet_parse(ptr, length, &toc, &frames, &sizes, &payloadOffset)
            guard parsed > 0 else {
                throw OpusCodecError.invalidPacketFraming
            }
            let samples = Int(opus_packet_get_nb_samples(ptr, length, Int32(Ts3AudioFormat.sampleRate)))
            let fec = opus_packet_has_lbrr(ptr, length)
            guard (120...Ts3AudioFormat.maxDecodeSamples).contains(samples),
                  samples % 120 == 0,
                  fec >= 0 else {
                throw OpusCodecError.invalidPacketFraming
            }
            return OpusPacketInfo(samples: samples, hasFec: fec > 0)
        }
    }
}

/// Thread-confined Opus VOIP encoder matching Android's `opus_jni.cpp` parameters.
public final class OpusVoiceEncoder {
    private var handle: OpaquePointer?

    public init(
        sampleRate: Int = Ts3AudioFormat.sampleRate,
        channels: Int = Ts3AudioFormat.channels,
        bitrate: Int32 = Ts3AudioFormat.defaultBitrate,
        inbandFec: Bool = true,
        expectedPacketLossPercent: Int32 = 5
    ) throws {
        var error: Int32 = OPUS_OK
        guard let encoder = opus_encoder_create(
            Int32(sampleRate),
            Int32(channels),
            OPUS_APPLICATION_VOIP,
            &error
        ), error == OPUS_OK else {
            throw OpusCodecError.nativeError(
                operation: "opus_encoder_create",
                code: error,
                message: Self.errorString(error)
            )
        }
        let cfgErr = ts3_opus_encoder_configure_voip(encoder, bitrate)
        guard cfgErr == OPUS_OK else {
            opus_encoder_destroy(encoder)
            throw OpusCodecError.nativeError(
                operation: "ts3_opus_encoder_configure_voip",
                code: cfgErr,
                message: Self.errorString(cfgErr)
            )
        }
        let fecErr = ts3_opus_encoder_set_inband_fec(encoder, inbandFec ? 1 : 0, expectedPacketLossPercent)
        guard fecErr == OPUS_OK else {
            opus_encoder_destroy(encoder)
            throw OpusCodecError.nativeError(
                operation: "ts3_opus_encoder_set_inband_fec",
                code: fecErr,
                message: Self.errorString(fecErr)
            )
        }
        self.handle = encoder
    }

    deinit {
        if let handle {
            opus_encoder_destroy(handle)
        }
    }

    public func encode(pcm: [Int16]) throws -> Data {
        guard let handle else {
            throw OpusCodecError.nativeError(operation: "encode", code: OPUS_INVALID_STATE, message: "closed")
        }
        guard (120...Ts3AudioFormat.maxDecodeSamples).contains(pcm.count) else {
            throw OpusCodecError.invalidFrameSize(pcm.count)
        }
        var output = Data(count: Ts3AudioFormat.maxEncodedBytes)
        let written: Int32 = pcm.withUnsafeBufferPointer { pcmPtr in
            output.withUnsafeMutableBytes { outPtr in
                let dst = outPtr.bindMemory(to: UInt8.self).baseAddress!
                return opus_encode(
                    handle,
                    pcmPtr.baseAddress!,
                    Int32(pcm.count),
                    dst,
                    Int32(Ts3AudioFormat.maxEncodedBytes)
                )
            }
        }
        guard written >= 0 else {
            throw OpusCodecError.nativeError(
                operation: "opus_encode",
                code: written,
                message: Self.errorString(written)
            )
        }
        output.count = Int(written)
        return output
    }

    private static func errorString(_ code: Int32) -> String {
        guard let cstr = opus_strerror(code) else { return "code \(code)" }
        return String(cString: cstr)
    }
}

/// Thread-confined Opus decoder supporting normal decode, in-band FEC, and PLC.
public final class OpusVoiceDecoder {
    private var handle: OpaquePointer?

    public init(
        sampleRate: Int = Ts3AudioFormat.sampleRate,
        channels: Int = Ts3AudioFormat.channels
    ) throws {
        var error: Int32 = OPUS_OK
        guard let decoder = opus_decoder_create(
            Int32(sampleRate),
            Int32(channels),
            &error
        ), error == OPUS_OK else {
            throw OpusCodecError.nativeError(
                operation: "opus_decoder_create",
                code: error,
                message: Self.errorString(error)
            )
        }
        self.handle = decoder
    }

    deinit {
        if let handle {
            opus_decoder_destroy(handle)
        }
    }

    public func decode(_ packet: Data, frameSize: Int = Ts3AudioFormat.frameSamples) throws -> [Int16] {
        guard !packet.isEmpty else {
            return try decodePlc(frameSize: frameSize)
        }
        return try runDecode(packet: packet, frameSize: frameSize, decodeFec: false)
    }

    public func decodeFec(_ packet: Data, frameSize: Int = Ts3AudioFormat.frameSamples) throws -> [Int16] {
        guard frameSize == 480 || frameSize == 960 else {
            throw OpusCodecError.invalidFrameSize(frameSize)
        }
        guard (1...61_440).contains(packet.count) else {
            throw OpusCodecError.invalidPacketSize(packet.count)
        }
        return try runDecode(packet: packet, frameSize: frameSize, decodeFec: true)
    }

    public func decodePlc(frameSize: Int = Ts3AudioFormat.frameSamples) throws -> [Int16] {
        try runDecode(packet: nil, frameSize: frameSize, decodeFec: false)
    }

    public func reset() throws {
        guard let handle else { return }
        let err = ts3_opus_decoder_reset(handle)
        guard err == OPUS_OK else {
            throw OpusCodecError.nativeError(
                operation: "opus_decoder_reset",
                code: err,
                message: Self.errorString(err)
            )
        }
    }

    private func runDecode(packet: Data?, frameSize: Int, decodeFec: Bool) throws -> [Int16] {
        guard let handle else {
            throw OpusCodecError.nativeError(operation: "decode", code: OPUS_INVALID_STATE, message: "closed")
        }
        guard (1...Ts3AudioFormat.maxDecodeSamples).contains(frameSize) else {
            throw OpusCodecError.invalidFrameSize(frameSize)
        }
        var pcm = [Int16](repeating: 0, count: frameSize)
        let decoded: Int32 = pcm.withUnsafeMutableBufferPointer { pcmBuf in
            if let packet {
                return packet.withUnsafeBytes { rawBuf in
                    let src = rawBuf.bindMemory(to: UInt8.self).baseAddress
                    return opus_decode(
                        handle,
                        src,
                        Int32(packet.count),
                        pcmBuf.baseAddress!,
                        Int32(frameSize),
                        decodeFec ? 1 : 0
                    )
                }
            } else {
                return opus_decode(handle, nil, 0, pcmBuf.baseAddress!, Int32(frameSize), 0)
            }
        }
        guard decoded >= 0 else {
            throw OpusCodecError.nativeError(
                operation: decodeFec ? "opus_decode_fec" : "opus_decode",
                code: decoded,
                message: Self.errorString(decoded)
            )
        }
        if Int(decoded) < pcm.count {
            pcm.removeLast(pcm.count - Int(decoded))
        }
        return pcm
    }

    private static func errorString(_ code: Int32) -> String {
        guard let cstr = opus_strerror(code) else { return "code \(code)" }
        return String(cString: cstr)
    }
}
