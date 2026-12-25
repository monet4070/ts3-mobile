import Foundation
import Ts3CoreBindings

extension VoiceSessionBridge {
    public func sendTextMessage(target: FfiTextTarget, body: String, timeoutMs: UInt64 = 5_000)
        async -> FfiTextSendOutcome
    {
        await client.sendTextMessage(target: target, body: body, timeoutMs: timeoutMs)
    }

    public func pokeClientChecked(
        clientId: Int32,
        expectedUid: String?,
        reason: String,
        timeoutMs: UInt64 = 5_000
    ) async -> FfiTextSendOutcome {
        await client.pokeClientChecked(
            clientId: clientId,
            expectedUid: expectedUid,
            reason: reason,
            timeoutMs: timeoutMs
        )
    }

    public func updatePresence(_ presence: FfiOwnPresence, timeoutMs: UInt64 = 5_000) async
        -> FfiControlOutcome
    {
        await client.updatePresence(presence: presence, timeoutMs: timeoutMs)
    }

    public func updateTalkPowerRequest(_ request: FfiTalkPowerRequest, timeoutMs: UInt64 = 5_000)
        async -> FfiControlOutcome
    {
        await client.updateTalkPowerRequest(request: request, timeoutMs: timeoutMs)
    }

    public func channelInfo(channelId: Int32, timeoutMs: UInt64 = 5_000) async
        -> FfiChannelInfoResult
    {
        await client.channelInfo(channelId: channelId, timeoutMs: timeoutMs)
    }

    public func clientInfo(clientId: Int32, timeoutMs: UInt64 = 5_000) async -> FfiClientInfoResult
    {
        await client.clientInfo(clientId: clientId, timeoutMs: timeoutMs)
    }

    public func moveClient(_ request: FfiMoveClientRequest, timeoutMs: UInt64 = 5_000) async
        -> FfiControlOutcome
    {
        await client.moveClient(request: request, timeoutMs: timeoutMs)
    }

    public func setClientTalker(_ request: FfiTalkerGrantRequest, timeoutMs: UInt64 = 5_000) async
        -> FfiControlOutcome
    {
        await client.setClientTalker(request: request, timeoutMs: timeoutMs)
    }

    public func kickClient(_ request: FfiKickClientRequest, timeoutMs: UInt64 = 5_000) async
        -> FfiControlOutcome
    {
        await client.kickClient(request: request, timeoutMs: timeoutMs)
    }

    public func createTemporaryChannel(
        _ request: FfiCreateChannelRequest, timeoutMs: UInt64 = 5_000
    ) async -> FfiControlOutcome {
        await client.createTemporaryChannel(request: request, timeoutMs: timeoutMs)
    }

    public func listChannelFiles(
        channelId: Int32,
        path: String,
        channelPassword: String = "",
        timeoutMs: UInt64 = 8_000
    ) async throws -> [FfiChannelFileEntry] {
        try await client.listChannelFiles(
            channelId: channelId,
            path: path,
            channelPassword: channelPassword,
            timeoutMs: timeoutMs
        )
    }

    public func downloadChannelFileToPath(
        channelId: Int32,
        remotePath: String,
        channelPassword: String = "",
        destinationPath: String,
        maxBytes: UInt64 = 20 * 1_024 * 1_024,
        timeoutMs: UInt64 = 60_000,
        observer: FfiTransferProgressObserver? = nil
    ) async throws {
        try await client.downloadChannelFileToPath(
            channelId: channelId,
            remotePath: remotePath,
            channelPassword: channelPassword,
            destinationPath: destinationPath,
            maxBytes: maxBytes,
            timeoutMs: timeoutMs,
            observer: observer
        )
    }

    public func uploadChannelFileFromPath(
        channelId: Int32,
        remotePath: String,
        channelPassword: String = "",
        sourcePath: String,
        overwrite: Bool = false,
        timeoutMs: UInt64 = 60_000,
        observer: FfiTransferProgressObserver? = nil
    ) async throws {
        try await client.uploadChannelFileFromPath(
            channelId: channelId,
            remotePath: remotePath,
            channelPassword: channelPassword,
            sourcePath: sourcePath,
            overwrite: overwrite,
            timeoutMs: timeoutMs,
            observer: observer
        )
    }

    public func createChannelDirectory(
        channelId: Int32,
        remotePath: String,
        channelPassword: String = "",
        timeoutMs: UInt64 = 8_000
    ) async throws {
        try await client.createChannelDirectory(
            channelId: channelId,
            remotePath: remotePath,
            channelPassword: channelPassword,
            timeoutMs: timeoutMs
        )
    }

    public func deleteChannelFile(
        channelId: Int32,
        remotePath: String,
        channelPassword: String = "",
        timeoutMs: UInt64 = 8_000
    ) async throws {
        try await client.deleteChannelFile(
            channelId: channelId,
            remotePath: remotePath,
            channelPassword: channelPassword,
            timeoutMs: timeoutMs
        )
    }

    public func downloadServerImage(_ image: FfiServerImage, timeoutMs: UInt64 = 15_000)
        async throws -> Data
    {
        try await client.downloadServerImage(image: image, timeoutMs: timeoutMs)
    }

    public func uploadOwnAvatar(_ imageBytes: Data, timeoutMs: UInt64 = 15_000) async throws
        -> FfiServerImage
    {
        try await client.uploadOwnAvatar(imageBytes: imageBytes, timeoutMs: timeoutMs)
    }

    public func clearOwnAvatar(timeoutMs: UInt64 = 5_000) async throws {
        try await client.clearOwnAvatar(timeoutMs: timeoutMs)
    }
}
