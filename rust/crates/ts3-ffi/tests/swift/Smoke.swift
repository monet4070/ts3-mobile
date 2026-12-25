import Foundation

private let silence = Data([8, 11, 228, 185, 160, 188, 132])

private enum Callback: Sendable {
    case status(FfiConnectionPhase)
    case snapshot
    case voice(FfiVoiceFrame)
    case invalidVoice(UInt64)
}

private final class Listener: FfiSessionListener {
    let callbacks = AsyncStream<Callback>.makeStream(bufferingPolicy: .bufferingOldest(256))

    func onStatusChanged(status: FfiConnectionStatus) {
        callbacks.continuation.yield(.status(status.phase))
    }
    func onSnapshotChanged(snapshot: FfiSessionSnapshot) {
        if snapshot.currentChannelId != nil { callbacks.continuation.yield(.snapshot) }
    }
    func onVoiceFrame(frame: FfiVoiceFrame) {
        callbacks.continuation.yield(.voice(frame))
    }
    func onVoicePacketReadFailure(reason: String) {
        let category = classifyVoiceReadFailure(reason: reason)
        callbacks.continuation.yield(
            .invalidVoice(voiceReadFailureDiagnosticCode(reason: category)))
    }
    func onTextMessage(event: FfiTextMessageEvent) {}
    func onPoke(event: FfiPokeEvent) {}
    func onOwnChannelMoved(targetChannelId: Int32) {}
}

private enum Failure: Error {
    case arguments, login, submission, callback, timeout, disconnect, cancellation
}

private struct Endpoint: Sendable {
    let listener: Listener
    let client: FfiTs3Client
    let id: Int32

    init(port: UInt16, name: String) async throws {
        let listener = Listener()
        let client = FfiTs3Client(listener: listener)
        let material = try await generateIdentityAsync(securityLevel: 10)
        let identity = try inspectIdentity(material: material)
        guard !identity.uid.isEmpty, identity.securityLevel >= 10 else { throw Failure.login }
        let config = FfiServerConfig(
            host: "127.0.0.1", port: port, nickname: name, password: "",
            defaultChannelId: nil, channelPassword: ""
        )
        let snapshot = try await client.connect(config: config, identityMaterial: material)
        guard let id = snapshot.ownClientId, snapshot.currentChannelId != nil,
            !snapshot.channels.isEmpty, await client.isConnected(),
            client.isTransportConnectedSync(),
            client.transportDiagnostics().connected,
            await client.verifyLiveness(timeoutMs: 3000) == .serverReplied
        else {
            throw Failure.login
        }
        self.listener = listener
        self.client = client
        self.id = id
    }

    func submit(marker: Bool) throws {
        let result =
            marker
            ? client.trySendVoiceEndMarker(codec: .opusVoice)
            : client.trySendVoiceFrame(codec: .opusVoice, encodedData: silence)
        guard result == .queued else { throw Failure.submission }
    }

    func leave() async throws {
        guard await client.disconnectBounded(timeoutMs: 3000, reason: nil) == .serverConfirmed,
            !(await client.isConnected()),
            client.trySendVoiceEndMarker(codec: .opusVoice) == .closed
        else {
            throw Failure.disconnect
        }
        for await event in listener.callbacks.stream {
            switch event {
            case .snapshot: continue
            case .status(.disconnected): return
            default: throw Failure.callback
            }
        }
        throw Failure.callback
    }

    func checkStream(from peer: Int32, frames: UInt16) async throws {
        var statuses = [FfiConnectionPhase]()
        var hasSnapshot = false
        var next: UInt16 = 1
        for await event in listener.callbacks.stream {
            switch event {
            case .snapshot:
                hasSnapshot = true
            case .status(let phase):
                statuses.append(phase)
                guard statuses == [.connecting] || statuses == [.connecting, .connected]
                else { throw Failure.callback }
            case .voice(let frame):
                guard hasSnapshot, statuses.last == .connected,
                    frame.clientId == peer, frame.packetId == next,
                    !frame.isWhisper, frame.codec == .opusVoice,
                    frame.encodedData == (next <= frames ? silence : Data())
                else { throw Failure.callback }
                if next == frames + 1 { return }
                next += 1
            case .invalidVoice:
                throw Failure.callback
            }
        }
        throw Failure.callback
    }

    func checkVoiceFixture(_ expected: VoiceFixture) async throws {
        var codes = [UInt64]()
        var index = 0
        for await event in listener.callbacks.stream {
            switch event {
            case .snapshot: continue
            case .status(let phase):
                guard phase == .connecting || phase == .connected else { throw Failure.callback }
            case .invalidVoice(let code):
                codes.append(code)
            case .voice(let frame):
                let next = expected.frames[index]
                guard codes == expected.failureCodes, frame.clientId == 11,
                    !frame.isWhisper, frame.codec == .opusVoice,
                    frame.packetId == next.sequence, frame.encodedData == next.audio
                else { throw Failure.callback }
                index += 1
                if index == expected.frames.count {
                    let stats = client.transportDiagnostics()
                    guard stats.voicePacketsReceived == expected.receivedPackets,
                        stats.voiceReadFailures == expected.wireFailures,
                        await client.verifyLiveness(timeoutMs: 3000) == .serverReplied
                    else { throw Failure.callback }
                    return
                }
            }
        }
        throw Failure.callback
    }
}

@main
struct Smoke {
    static func main() async {
        do {
            try await run()
        } catch FfiError.ConnectionFailed(let status) {
            print("Swift connection failed in category \(status.category)")
            exit(1)
        } catch let error as Failure {
            print("Swift smoke failed during \(error)")
            exit(1)
        } catch {
            print("Swift smoke failed with an unexpected error")
            exit(1)
        }
    }

    private static func checkCancellation(port: UInt16) async throws {
        let listener = Listener()
        let client = FfiTs3Client(listener: listener)
        let config = FfiServerConfig(
            host: "127.0.0.1", port: port, nickname: "SwiftCancel", password: "",
            defaultChannelId: nil, channelPassword: ""
        )
        let identity = try generateIdentity(securityLevel: 0)
        let login = Task { try await client.connect(config: config, identityMaterial: identity) }
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask {
                for await event in listener.callbacks.stream {
                    guard case .status(.connecting) = event else { throw Failure.cancellation }
                    login.cancel()
                    do {
                        _ = try await login.value
                        throw Failure.cancellation
                    } catch is CancellationError {
                        return
                    }
                }
                throw Failure.cancellation
            }
            group.addTask {
                try await Task.sleep(for: .seconds(3))
                throw Failure.timeout
            }
            defer { group.cancelAll() }
            try await group.next()
        }
        try await Task.sleep(for: .milliseconds(200))
        guard !(await client.isConnected()), !client.isTransportConnectedSync() else {
            throw Failure.cancellation
        }
        // Also verify pre-cancelled non-throwing async methods return their safe fallback immediately.
        let cancelledProbeTask = Task {
            try? await Task.sleep(for: .milliseconds(10))
            return await client.verifyLiveness(timeoutMs: 5000)
        }
        cancelledProbeTask.cancel()
        let probeOutcome = await cancelledProbeTask.value
        guard probeOutcome == .unconfirmed else { throw Failure.cancellation }
        await client.close()
        print("Swift cancellation stopped in-progress login and non-throwing async calls")
    }

    private static func checkNonThrowingInFlightCancellation(port: UInt16) async throws {
        let listener = Listener()
        let client = FfiTs3Client(listener: listener)
        let config = FfiServerConfig(
            host: "127.0.0.1", port: port, nickname: "SwiftCmdCancel", password: "",
            defaultChannelId: nil, channelPassword: ""
        )
        let identity = try await generateIdentityAsync(securityLevel: 0)
        _ = try await client.connect(config: config, identityMaterial: identity)
        let started = ContinuousClock.now
        let sendTask = Task {
            await client.sendTextMessage(target: .channel, body: "hang", timeoutMs: 5000)
        }
        try await Task.sleep(for: .milliseconds(30))
        sendTask.cancel()
        let outcome = await sendTask.value
        let elapsed = started.duration(to: .now)
        await client.close()
        guard case .unknown = outcome, elapsed < .seconds(1) else {
            throw Failure.cancellation
        }
        print("Swift in-flight non-throwing command cancellation returned promptly")
    }

    private static func run() async throws {
        let args = CommandLine.arguments
        if args.count == 1 {
            let material = try generateIdentity(securityLevel: 0)
            guard try !inspectIdentity(material: material).uid.isEmpty else { throw Failure.login }
            return
        }
        guard args.count == 3, let port = UInt16(args[2]), port > 0 else {
            throw Failure.arguments
        }
        if let move = ChannelFixture(rawValue: args[1]) {
            let endpoint = try await Endpoint(port: port, name: "SwiftMove")
            try await move.check(endpoint.client)
            return
        }
        let fixture = VoiceFixture(mode: args[1])
        guard
            fixture != nil
                || ["--echo", "--duplex", "--cancel", "--cancel-command"].contains(args[1])
        else { throw Failure.arguments }
        if args[1] == "--cancel" {
            try await checkCancellation(port: port)
            return
        }
        if args[1] == "--cancel-command" {
            try await checkNonThrowingInFlightCancellation(port: port)
            return
        }
        let a = try await Endpoint(port: port, name: "SwiftOne")
        let b = args[1] == "--duplex" ? try await Endpoint(port: port, name: "SwiftTwo") : nil
        let frames: UInt16 = 50
        if fixture != nil {
            try a.submit(marker: false)
        } else {
            for i in 0...frames {
                try a.submit(marker: i == frames)
                try b?.submit(marker: i == frames)
                try await Task.sleep(for: .milliseconds(20))
            }
        }
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask {
                if let fixture {
                    try await a.checkVoiceFixture(fixture)
                } else {
                    try await a.checkStream(from: b?.id ?? 11, frames: frames)
                    try await b?.checkStream(from: a.id, frames: frames)
                }
                try await a.leave()
                try await b?.leave()
            }
            group.addTask {
                try await Task.sleep(for: .seconds(10))
                throw Failure.timeout
            }
            defer { group.cancelAll() }
            try await group.next()
        }
        print("Swift callbacks verified through server-confirmed disconnect")
    }
}
