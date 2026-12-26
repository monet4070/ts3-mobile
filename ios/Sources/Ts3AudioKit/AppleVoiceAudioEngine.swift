import AVFoundation
import Foundation

public enum AudioOutputRoute: String, CaseIterable, Sendable {
    case receiver
    case speaker
}

public enum AppleAudioEngineError: Error, Sendable, Equatable {
    case invalidAudioFormat
    case converterCreationFailed
    case microphonePermissionDenied
    case engineStartFailed(String)
}

/// Pure route policy so the speaker/receiver category-option semantics are testable
/// on macOS while iOS applies them to `AVAudioSession`.
struct AudioRoutePolicy: Equatable {
    let includesDefaultToSpeaker: Bool
    let overridesToSpeaker: Bool

    static func forRoute(_ route: AudioOutputRoute) -> AudioRoutePolicy {
        switch route {
        case .speaker:
            return AudioRoutePolicy(includesDefaultToSpeaker: true, overridesToSpeaker: true)
        case .receiver:
            return AudioRoutePolicy(includesDefaultToSpeaker: false, overridesToSpeaker: false)
        }
    }
}

/// Real-time full-duplex `AVAudioEngine` driver for iOS/iPadOS (and macOS).
///
/// - Playback: a dedicated non-real-time mix queue fills a lock-free SPSC ring;
///   `AVAudioSourceNode` only consumes that ring on the real-time render thread.
/// - Capture: hardware input tap resamples via `AVAudioConverter` to 48 kHz mono,
///   chunks into 20 ms frames via `PcmFrameAssembler`, encodes with `libopus`, and
///   delivers encoded frames (and empty end-of-talkspurt markers) synchronously.
public final class AppleVoiceAudioEngine: @unchecked Sendable {
    public typealias EncodedFrameHandler = @Sendable (Data) -> Void
    public typealias InputLevelHandler = @Sendable (Float) -> Void

    private let receivePipeline: VoiceReceivePipeline
    private let stateLock = NSLock()
    private let captureQueue = DispatchQueue(label: "io.github.ts3mobile.audio.capture", qos: .userInteractive)
    private let captureQueueKey = DispatchSpecificKey<UInt8>()
    private let mixQueue = DispatchQueue(label: "io.github.ts3mobile.audio.mix", qos: .userInitiated)
    private let mixQueueKey = DispatchSpecificKey<UInt8>()
    private let controlQueue = DispatchQueue(label: "io.github.ts3mobile.audio.control", qos: .userInitiated)
    private let controlQueueKey = DispatchSpecificKey<UInt8>()
    private let controlOperationQueue: OperationQueue

    private var engine: AVAudioEngine?
    private var sourceNode: AVAudioSourceNode?
    private var encoder: OpusVoiceEncoder?
    private var captureAdmission = CaptureAdmission()
    private var assembler = PcmFrameAssembler()
    private var vad = VoiceActivityDetector()
    private var transmitMode: TransmitMode = .pushToTalk
    private var pttActive: Bool = false
    private var inputMuted: Bool = false
    private var running: Bool = false
    private var lifecycleGeneration: UInt64 = 0
    private var hasCaptureTap: Bool = false
    private var outputRoute: AudioOutputRoute = .speaker
    private var onEncodedFrame: EncodedFrameHandler?
    private var onInputLevel: InputLevelHandler?
    private var observers: [NSObjectProtocol] = []
    private var producerTimer: DispatchSourceTimer?

    public init(receivePipeline: VoiceReceivePipeline) {
        self.receivePipeline = receivePipeline
        captureQueue.setSpecific(key: captureQueueKey, value: 1)
        mixQueue.setSpecific(key: mixQueueKey, value: 1)
        controlQueue.setSpecific(key: controlQueueKey, value: 1)
        let operationQueue = OperationQueue()
        operationQueue.name = "io.github.ts3mobile.audio.control.operations"
        operationQueue.underlyingQueue = controlQueue
        operationQueue.maxConcurrentOperationCount = 1
        self.controlOperationQueue = operationQueue
    }

    deinit {
        stop()
    }

    public func setHandlers(
        onEncodedFrame: EncodedFrameHandler?,
        onInputLevel: InputLevelHandler? = nil
    ) {
        stateLock.lock()
        self.onEncodedFrame = onEncodedFrame
        self.onInputLevel = onInputLevel
        stateLock.unlock()
    }

    public func setTransmitting(_ active: Bool) {
        stateLock.lock()
        defer { stateLock.unlock() }
        guard pttActive != active else { return }
        pttActive = active
        if transmitMode == .pushToTalk { invalidateCaptureLocked() }
    }

    /// Forces the current talkspurt closed on interruptions or backgrounding.
    public func stopTransmitting() {
        stateLock.withLock {
            pttActive = false
            invalidateCaptureLocked()
        }
    }

    public func setTransmitMode(_ mode: TransmitMode) {
        stateLock.withLock {
            let changed = transmitMode != mode || (mode == .pushToTalk && pttActive)
            transmitMode = mode
            if mode == .pushToTalk { pttActive = false }
            if changed { invalidateCaptureLocked() }
        }
    }

    public func setVadThreshold(_ thresholdRms: Float) {
        captureQueue.async { [weak self] in
            self?.vad.thresholdRms = max(0.001, min(0.5, thresholdRms))
        }
    }

    public func setInputMuted(_ muted: Bool) {
        stateLock.withLock {
            guard inputMuted != muted else { return }
            inputMuted = muted
            invalidateCaptureLocked()
        }
    }

    // Enqueue the boundary before the next tap can acquire its ticket. No handler
    // runs on the caller's stack while holding the state lock.
    private func invalidateCaptureLocked() {
        captureAdmission.invalidate()
        let handler = onEncodedFrame
        captureQueue.async { [weak self] in
            guard let self else { return }
            self.vad.reset()
            if self.assembler.finishTalkspurt() { handler?(Data()) }
        }
    }

    public func setOutputRoute(_ route: AudioOutputRoute) {
        syncControlQueue {
            stateLock.lock()
            outputRoute = route
            let active = running
            stateLock.unlock()
            #if os(iOS)
            if active {
                applyIosAudioRoute(route)
            }
            #endif
        }
    }

    public var isRunning: Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return running
    }

    public func start(enableCapture: Bool = true) throws {
        try syncControlQueue {
            try startOnControlQueue(enableCapture: enableCapture)
        }
    }

    private func startOnControlQueue(enableCapture: Bool) throws {
        stateLock.lock()
        if running {
            stateLock.unlock()
            return
        }
        lifecycleGeneration &+= 1
        captureAdmission.invalidate()
        let generation = lifecycleGeneration
        let route = outputRoute
        stateLock.unlock()

        var avEngine: AVAudioEngine?
        var installedTap = false
        do {
            if enableCapture {
                #if os(iOS)
                if #available(iOS 17.0, *) {
                    if AVAudioApplication.shared.recordPermission == .denied {
                        throw AppleAudioEngineError.microphonePermissionDenied
                    }
                } else if AVAudioSession.sharedInstance().recordPermission == .denied {
                    throw AppleAudioEngineError.microphonePermissionDenied
                }
                #endif
            }

            #if os(iOS)
            try configureIosAudioSession(route: route)
            installIosNotifications(generation: generation)
            #endif

            let opusEncoder = try OpusVoiceEncoder()
            let createdEngine = AVAudioEngine()
            avEngine = createdEngine
            guard let format = AVAudioFormat(
                commonFormat: .pcmFormatFloat32,
                sampleRate: Double(Ts3AudioFormat.sampleRate),
                channels: AVAudioChannelCount(Ts3AudioFormat.channels),
                interleaved: false
            ) else {
                throw AppleAudioEngineError.invalidAudioFormat
            }

            let pipeline = receivePipeline
            let createdNode = AVAudioSourceNode(format: format) { _, _, frameCount, audioBufferList -> OSStatus in
                let abl = UnsafeMutableAudioBufferListPointer(audioBufferList)
                guard let first = abl.first, let rawData = first.mData else {
                    return noErr
                }
                let ptr = rawData.assumingMemoryBound(to: Float.self)
                pipeline.renderRealtime(into: ptr, sampleCount: Int(frameCount))
                return noErr
            }
            createdEngine.attach(createdNode)
            createdEngine.connect(createdNode, to: createdEngine.mainMixerNode, format: format)

            if enableCapture {
                let inputNode = createdEngine.inputNode
                #if os(iOS)
                try? inputNode.setVoiceProcessingEnabled(true)
                #endif
                let hwFormat = inputNode.outputFormat(forBus: 0)
                try Self.validateCaptureFormat(
                    sampleRate: hwFormat.sampleRate,
                    channelCount: Int(hwFormat.channelCount)
                )
                guard let converter = AVAudioConverter(from: hwFormat, to: format) else {
                    throw AppleAudioEngineError.converterCreationFailed
                }
                let bufferSize = AVAudioFrameCount(max(256, Int(hwFormat.sampleRate * 0.020)))
                inputNode.installTap(onBus: 0, bufferSize: bufferSize, format: hwFormat) { [weak self] buffer, _ in
                    self?.handleCapturedBuffer(
                        buffer, converter: converter, targetFormat: format, generation: generation
                    )
                }
                installedTap = true
            }

            createdEngine.prepare()
            do {
                try createdEngine.start()
            } catch {
                throw AppleAudioEngineError.engineStartFailed(error.localizedDescription)
            }

            stateLock.lock()
            guard lifecycleGeneration == generation, !running else {
                stateLock.unlock()
                cleanupCreatedEngine(avEngine: createdEngine, installedTap: installedTap)
                avEngine = nil
                installedTap = false
                cleanupFailedStartSession()
                throw AppleAudioEngineError.engineStartFailed("Audio engine was stopped while starting.")
            }
            engine = createdEngine
            sourceNode = createdNode
            encoder = opusEncoder
            hasCaptureTap = installedTap
            running = true
            stateLock.unlock()
        } catch {
            cleanupCreatedEngine(avEngine: avEngine, installedTap: installedTap)
            cleanupFailedStartSession()
            throw error
        }
        startReceiveProducer()
    }

    static func validateCaptureFormat(sampleRate: Double, channelCount: Int) throws {
        guard sampleRate > 0, channelCount > 0 else {
            throw AppleAudioEngineError.invalidAudioFormat
        }
    }

    var lifecycleGenerationForTesting: UInt64 {
        stateLock.withLock { lifecycleGeneration }
    }

    private func cleanupCreatedEngine(avEngine: AVAudioEngine?, installedTap: Bool) {
        guard let avEngine else { return }
        if installedTap {
            avEngine.inputNode.removeTap(onBus: 0)
        }
        avEngine.stop()
    }

    private func cleanupFailedStartSession() {
        #if os(iOS)
        removeIosNotifications()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        #endif
    }

    public func stop() {
        syncControlQueue {
            stopOnControlQueue()
        }
    }

    private func stopOnControlQueue() {
        stateLock.lock()
        lifecycleGeneration &+= 1
        captureAdmission.invalidate()
        let activeEngine = engine
        let hadCaptureTap = hasCaptureTap
        let wasTransmitting = pttActive || transmitMode == .voiceActivation
        let handler = onEncodedFrame
        engine = nil
        sourceNode = nil
        encoder = nil
        hasCaptureTap = false
        pttActive = false
        running = false
        stateLock.unlock()

        #if os(iOS)
        removeIosNotifications()
        #endif
        stopReceiveProducer()

        if let activeEngine {
            if hadCaptureTap {
                activeEngine.inputNode.removeTap(onBus: 0)
            }
            activeEngine.stop()
        }
        receivePipeline.clearRealtimeBuffer()

        syncCaptureQueue {
            vad.reset()
            if wasTransmitting && assembler.finishTalkspurt() {
                handler?(Data())
            }
            assembler.reset()
        }

        #if os(iOS)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        #endif
    }

    private func startReceiveProducer() {
        let timer = DispatchSource.makeTimerSource(queue: mixQueue)
        timer.schedule(deadline: .now(), repeating: .milliseconds(5), leeway: .milliseconds(1))
        let pipeline = receivePipeline
        let metronome = RenderProducerMetronome(startNanos: DispatchTime.now().uptimeNanoseconds)
        timer.setEventHandler {
            let now = DispatchTime.now().uptimeNanoseconds
            let due = metronome.dueFrames(nowNanos: now)
            guard due > 0 else { return }
            for _ in 0..<due {
                guard pipeline.produceRealtimeFrame(nowNanos: now) else { break }
            }
        }
        stateLock.lock()
        let previous = producerTimer
        producerTimer = timer
        stateLock.unlock()
        previous?.cancel()
        timer.resume()
    }

    private func stopReceiveProducer() {
        stateLock.lock()
        let timer = producerTimer
        producerTimer = nil
        stateLock.unlock()
        timer?.cancel()
        if DispatchQueue.getSpecific(key: mixQueueKey) == nil {
            mixQueue.sync {}
        }
    }

    private func syncCaptureQueue(_ body: () -> Void) {
        AudioQueueSync.run(on: captureQueue, key: captureQueueKey, body)
    }

    private func syncControlQueue<T>(_ body: () throws -> T) rethrows -> T {
        if DispatchQueue.getSpecific(key: controlQueueKey) != nil {
            return try body()
        }
        return try controlQueue.sync(execute: body)
    }

    var isPttTransmitting: Bool {
        stateLock.withLock { pttActive }
    }

    private func handleCapturedBuffer(
        _ inputBuffer: AVAudioPCMBuffer,
        converter: AVAudioConverter,
        targetFormat: AVAudioFormat,
        generation: UInt64
    ) {
        let ticket = stateLock.withLock { () -> UInt64? in
            guard running, hasCaptureTap, lifecycleGeneration == generation else { return nil }
            return captureAdmission.begin()
        }
        guard let ticket else { return }
        var queued = false
        defer {
            if !queued { stateLock.withLock { captureAdmission.finish() } }
        }
        let ratio = targetFormat.sampleRate / max(1.0, inputBuffer.format.sampleRate)
        let capacity = AVAudioFrameCount(ceil(Double(inputBuffer.frameLength) * ratio)) + 32
        guard let converted = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: capacity) else {
            return
        }

        var fed = false
        var conversionError: NSError?
        converter.convert(to: converted, error: &conversionError) { _, outStatus in
            if fed {
                outStatus.pointee = .noDataNow
                return nil
            }
            fed = true
            outStatus.pointee = .haveData
            return inputBuffer
        }
        guard conversionError == nil,
              converted.frameLength > 0,
              let channelData = converted.floatChannelData else {
            return
        }

        let count = Int(converted.frameLength)
        let durationMs = max(1, (count * 1_000) / Ts3AudioFormat.sampleRate)
        let samplesCopy = Array(UnsafeBufferPointer(start: channelData[0], count: count))
        queued = true
        captureQueue.async { [weak self] in
            guard let self else { return }
            defer { self.stateLock.withLock { self.captureAdmission.finish() } }
            self.stateLock.lock()
            guard self.captureAdmission.accepts(ticket) else {
                self.stateLock.unlock()
                return
            }
            let mode = self.transmitMode
            let ptt = self.pttActive
            let muted = self.inputMuted
            let enc = self.encoder
            let frameHandler = self.onEncodedFrame
            let levelHandler = self.onInputLevel
            self.stateLock.unlock()

            var sumSquares: Double = 0
            for s in samplesCopy {
                let c = s.isFinite ? max(-1.0, min(1.0, s)) : 0
                sumSquares += Double(c * c)
            }
            let rms = samplesCopy.isEmpty ? 0 : Float(sqrt(sumSquares / Double(samplesCopy.count)))
            levelHandler?(muted ? 0 : rms)

            let active: Bool
            if muted {
                self.vad.reset()
                active = false
            } else if mode == .voiceActivation {
                active = self.vad.evaluate(rmsLevel: rms, durationMs: durationMs)
            } else {
                active = ptt
            }

            let result = samplesCopy.withUnsafeBufferPointer { buf in
                self.assembler.appendFloatSamples(buf, transmitting: active)
            }

            if let enc {
                for pcmFrame in result.frames {
                    if let encoded = try? enc.encode(pcm: pcmFrame) {
                        guard self.stateLock.withLock({ self.captureAdmission.accepts(ticket) }) else {
                            return
                        }
                        frameHandler?(encoded)
                    }
                }
            }
            if result.emitEndMarker {
                frameHandler?(Data())
            }
        }
    }

    #if os(iOS)
    private func configureIosAudioSession(route: AudioOutputRoute) throws {
        let session = AVAudioSession.sharedInstance()
        let policy = AudioRoutePolicy.forRoute(route)
        var options: AVAudioSession.CategoryOptions = [.allowBluetooth, .allowBluetoothA2DP]
        if policy.includesDefaultToSpeaker {
            options.insert(.defaultToSpeaker)
        }
        try session.setCategory(.playAndRecord, mode: .voiceChat, options: options)
        try session.setPreferredSampleRate(Double(Ts3AudioFormat.sampleRate))
        try session.setPreferredIOBufferDuration(0.020)
        try session.setActive(true)
        applyIosAudioRoute(route)
    }

    private func applyIosAudioRoute(_ route: AudioOutputRoute) {
        let session = AVAudioSession.sharedInstance()
        let policy = AudioRoutePolicy.forRoute(route)
        var options: AVAudioSession.CategoryOptions = [.allowBluetooth, .allowBluetoothA2DP]
        if policy.includesDefaultToSpeaker {
            options.insert(.defaultToSpeaker)
        }
        // Re-applying category options is required when moving speaker -> receiver:
        // overriding output to `.none` alone leaves `.defaultToSpeaker` active.
        try? session.setCategory(.playAndRecord, mode: .voiceChat, options: options)
        let override: AVAudioSession.PortOverride = policy.overridesToSpeaker ? .speaker : .none
        try? session.overrideOutputAudioPort(override)
    }

    private func installIosNotifications(generation: UInt64) {
        removeIosNotifications()
        let center = NotificationCenter.default
        let interrupt = center.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: controlOperationQueue
        ) { [weak self] notification in
            guard let self,
                  let rawType = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType) else { return }
            self.syncControlQueue {
                self.handleIosInterruption(type: type, generation: generation)
            }
        }
        let routeChange = center.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            queue: controlOperationQueue
        ) { [weak self] _ in
            guard let self else { return }
            self.syncControlQueue {
                self.handleIosRouteChange(generation: generation)
            }
        }
        observers = [interrupt, routeChange]
    }

    private func handleIosInterruption(
        type: AVAudioSession.InterruptionType,
        generation: UInt64
    ) {
        guard stateLock.withLock({ lifecycleGeneration == generation }) else { return }
        if type == .began {
            stopTransmitting()
            return
        }
        guard type == .ended else { return }
        restartIfCurrentGeneration(generation)
    }

    private func handleIosRouteChange(generation: UInt64) {
        restartIfCurrentGeneration(generation)
    }

    private func restartIfCurrentGeneration(_ generation: UInt64) {
        stateLock.lock()
        let current = lifecycleGeneration == generation
        let activeEngine = engine
        let isRunning = running
        let route = outputRoute
        stateLock.unlock()
        guard current, isRunning, let activeEngine, !activeEngine.isRunning else { return }
        try? configureIosAudioSession(route: route)
        try? activeEngine.start()
    }

    private func removeIosNotifications() {
        for obs in observers {
            NotificationCenter.default.removeObserver(obs)
        }
        observers.removeAll()
    }
    #endif
}

enum AudioQueueSync {
    static func run(
        on queue: DispatchQueue,
        key: DispatchSpecificKey<UInt8>,
        _ body: () -> Void
    ) {
        if DispatchQueue.getSpecific(key: key) != nil {
            body()
        } else {
            queue.sync(execute: body)
        }
    }
}

/// Monotonic 20 ms production metronome. The 5 ms timer only polls this clock;
/// frames are never pulled ahead of wall-clock schedule or drained per poll.
final class RenderProducerMetronome: @unchecked Sendable {
    static let frameIntervalNanos: UInt64 = 20_000_000

    private let lock = NSLock()
    private var nextStepNanos: UInt64

    init(startNanos: UInt64) {
        self.nextStepNanos = startNanos
    }

    /// Returns how many 20 ms frames are due at `nowNanos` (0...2), advancing or
    /// resynchronizing the monotonic schedule without producing ahead of time.
    func dueFrames(nowNanos: UInt64) -> Int {
        lock.withLock {
            guard nowNanos >= nextStepNanos else { return 0 }
            let lateness = nowNanos - nextStepNanos
            if lateness > 2 * Self.frameIntervalNanos {
                nextStepNanos = nowNanos + Self.frameIntervalNanos
                return 1
            }
            var due = 0
            while due < 2 && nowNanos >= nextStepNanos {
                due += 1
                nextStepNanos += Self.frameIntervalNanos
            }
            if due == 2 && nextStepNanos <= nowNanos {
                nextStepNanos = nowNanos + Self.frameIntervalNanos
            }
            return due
        }
    }
}
