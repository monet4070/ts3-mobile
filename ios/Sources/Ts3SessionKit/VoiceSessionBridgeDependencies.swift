import Foundation
import Ts3AudioKit

protocol VoiceAudioEngineControlling: AnyObject, Sendable {
    var isRunning: Bool { get }

    func setHandlers(
        onEncodedFrame: AppleVoiceAudioEngine.EncodedFrameHandler?,
        onInputLevel: AppleVoiceAudioEngine.InputLevelHandler?
    )
    func setTransmitting(_ active: Bool)
    func setTransmitMode(_ mode: TransmitMode)
    func setVadThreshold(_ thresholdRms: Float)
    func setInputMuted(_ muted: Bool)
    func setOutputRoute(_ route: AudioOutputRoute)
    func start(enableCapture: Bool) throws
    func stop()
}

extension AppleVoiceAudioEngine: VoiceAudioEngineControlling {}

protocol NetworkPathObserving: AnyObject, Sendable {
    func start(onChange: @escaping NetworkPathObserver.ChangeHandler)
    func stop()
}

extension NetworkPathObserver: NetworkPathObserving {}
