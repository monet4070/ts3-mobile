import Foundation
import XCTest

@testable import Ts3AudioKit

final class AudioEngineHardeningTests: XCTestCase {
    func testRoutePolicyRemovesDefaultToSpeakerForReceiver() {
        let receiver = AudioRoutePolicy.forRoute(.receiver)
        XCTAssertFalse(receiver.includesDefaultToSpeaker)
        XCTAssertFalse(receiver.overridesToSpeaker)

        let speaker = AudioRoutePolicy.forRoute(.speaker)
        XCTAssertTrue(speaker.includesDefaultToSpeaker)
        XCTAssertTrue(speaker.overridesToSpeaker)
    }

    func testInvalidCaptureFormatIsExplicitErrorInsteadOfSilentNoTap() {
        XCTAssertThrowsError(
            try AppleVoiceAudioEngine.validateCaptureFormat(sampleRate: 0, channelCount: 1)
        ) { error in
            XCTAssertEqual(error as? AppleAudioEngineError, .invalidAudioFormat)
        }
        XCTAssertThrowsError(
            try AppleVoiceAudioEngine.validateCaptureFormat(sampleRate: 48_000, channelCount: 0)
        ) { error in
            XCTAssertEqual(error as? AppleAudioEngineError, .invalidAudioFormat)
        }
        XCTAssertNoThrow(
            try AppleVoiceAudioEngine.validateCaptureFormat(sampleRate: 48_000, channelCount: 1)
        )
    }

    func testStopAdvancesLifecycleGenerationAndIsIdempotent() {
        let pipeline = VoiceReceivePipeline()
        let engine = AppleVoiceAudioEngine(receivePipeline: pipeline)
        let initial = engine.lifecycleGenerationForTesting
        engine.stop()
        let afterFirst = engine.lifecycleGenerationForTesting
        engine.stop()
        let afterSecond = engine.lifecycleGenerationForTesting
        XCTAssertGreaterThan(afterFirst, initial)
        XCTAssertGreaterThan(afterSecond, afterFirst)
        XCTAssertFalse(engine.isRunning)
    }

    func testOutputRouteUpdatesWithoutStartingStoppedEngine() {
        let pipeline = VoiceReceivePipeline()
        let engine = AppleVoiceAudioEngine(receivePipeline: pipeline)
        engine.setOutputRoute(.receiver)
        engine.setOutputRoute(.speaker)
        XCTAssertFalse(engine.isRunning)
    }
}
