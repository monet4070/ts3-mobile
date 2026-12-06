package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.api.TextMessageTargetMode
import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.command.CommandProcessException
import com.github.manevolent.ts3j.event.ChannelCreateEvent
import com.github.manevolent.ts3j.event.ChannelDeletedEvent
import com.github.manevolent.ts3j.event.ChannelDescriptionEditedEvent
import com.github.manevolent.ts3j.event.ChannelEditedEvent
import com.github.manevolent.ts3j.event.ChannelMovedEvent
import com.github.manevolent.ts3j.event.ChannelPasswordChangedEvent
import com.github.manevolent.ts3j.event.ClientJoinEvent
import com.github.manevolent.ts3j.event.ClientLeaveEvent
import com.github.manevolent.ts3j.event.ClientMovedEvent
import com.github.manevolent.ts3j.event.ClientPokeEvent
import com.github.manevolent.ts3j.event.ClientUpdatedEvent
import com.github.manevolent.ts3j.event.DisconnectedEvent
import com.github.manevolent.ts3j.event.ServerEditedEvent
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.event.TextMessageEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class Ts3jSessionClient(
    private val voiceTiming: VoiceTimingCollector = VoiceTimingCollector(),
    private val channelFilesEnabled: Boolean = true,
    @Suppress("unused")
    private val verifyAttachmentIdentity: Boolean = false,
) : Ts3SessionClient {
    private val lock = Any()
    private val commandMutex = Mutex()
    private val fileTransferMutex = Mutex()
    private val generationCounter = AtomicLong(0L)

    @Volatile
    private var activeGeneration = 0L

    @Volatile
    private var socket: StateAwareTeamspeakClientSocket? = null

    @Volatile
    private var voiceSource: EncodedVoiceSource? = null

    @Volatile
    private var activeHost: String = ""

    @Volatile
    private var snapshotStore: SessionSnapshotStore? = null

    override val transportConnected: Boolean?
        get() = socket?.isConnected

    override fun connect(
        config: ServerConfig,
        identityMaterial: String,
        listener: Ts3SessionListener,
    ) {
        val normalized = config.normalized()
        normalized.validationError()?.let { message ->
            throw IllegalArgumentException(message)
        }
        val localIdentity = Ts3IdentityCodec.decode(identityMaterial)
        val generation = generationCounter.incrementAndGet()
        val clientSocket = StateAwareTeamspeakClientSocket()
        val store = SessionSnapshotStore()

        val previousSocket =
            synchronized(lock) {
                activeGeneration = generation
                activeHost = normalized.host
                snapshotStore = store
                val old = socket
                socket = clientSocket
                voiceSource?.let { src ->
                    clientSocket.microphone = TalkspurtMicrophone(src, voiceTiming)
                }
                old
            }
        runCatching { previousSocket?.close() }

        val terminalDelivered = AtomicBoolean(false)
        clientSocket.voiceFrameCallback = { frame ->
            if (isCurrent(generation, clientSocket)) {
                listener.onVoiceFrame(frame)
            }
        }
        clientSocket.addListener(
            SocketEventBridge(
                generation = generation,
                socket = clientSocket,
                store = store,
                listener = listener,
                terminalDelivered = terminalDelivered,
            ),
        )

        listener.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTING))
        try {
            clientSocket.setIdentity(localIdentity)
            clientSocket.nickname = normalized.nickname
            connectSocket(clientSocket, normalized)
            clientSocket.takeHandshakeRejection()?.let { throw it }
            if (!isCurrent(generation, clientSocket) || !clientSocket.isConnected || terminalDelivered.get()) {
                runCatching { clientSocket.close() }
                return
            }
            populateInitialState(clientSocket, store, normalized)
            if (!isCurrent(generation, clientSocket) || !clientSocket.isConnected || terminalDelivered.get()) {
                runCatching { clientSocket.close() }
                return
            }
            listener.onSnapshotChanged(store.snapshot())
            if (!terminalDelivered.get() && clientSocket.isConnected) {
                listener.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))
            }
        } catch (error: Throwable) {
            val rejection = clientSocket.takeHandshakeRejection() ?: error
            val category = rejection.connectionFailureCategory()
            val retryable = rejection.isRetryableConnectionFailure()
            if (isCurrent(generation, clientSocket) && terminalDelivered.compareAndSet(false, true)) {
                listener.onStatusChanged(
                    ConnectionStatus(
                        phase = ConnectionPhase.ERROR,
                        detail = rejection.sanitizedFailureTypes(),
                        retryable = retryable,
                        category = category,
                    ),
                )
            }
            runCatching { clientSocket.close() }
            throw rejection
        }
    }

    override fun setVoiceSource(source: EncodedVoiceSource?) {
        synchronized(lock) {
            voiceSource = source
            val currentSocket = socket ?: return
            currentSocket.microphone = source?.let { TalkspurtMicrophone(it, voiceTiming) }
        }
    }

    override fun joinChannel(
        channelId: Int,
        password: String,
    ) {
        joinChannelIfCurrent(channelId, password) { true }
    }

    override fun joinChannelIfCurrent(
        channelId: Int,
        password: String,
        isCurrent: () -> Boolean,
    ) {
        val capturedSocket = socket ?: throw ChannelMoveNotSubmittedException("No active TeamSpeak socket")
        val capturedStore = snapshotStore
        val generation = activeGeneration
        if (!isCurrent() || !isCurrent(generation, capturedSocket)) {
            throw ChannelMoveNotSubmittedException()
        }
        val ownClientId =
            capturedStore?.snapshot()?.ownClientId
                ?: runCatching { capturedSocket.clientId }.getOrNull()?.takeIf { it > 0 }
                ?: throw ChannelMoveNotSubmittedException("Own client ID is unknown")
        val params = ArrayList<Pair<String, String>>(3)
        params.add("clid" to ownClientId.toString())
        params.add("cid" to channelId.toString())
        if (password.isNotEmpty()) {
            params.add("cpw" to password)
        }
        try {
            capturedSocket.executeSingleCommand(
                name = "clientmove",
                parameters = params,
                timeoutMs = CHANNEL_MOVE_TIMEOUT_MS,
            )
            capturedStore?.recordChannelPassword(channelId, password)
            capturedStore?.updateOwnChannel(ownClientId, channelId)
        } catch (timeout: TimeoutException) {
            throw ChannelMoveUnconfirmedException("Timed out waiting for channel move confirmation", timeout)
        }
    }

    override fun disconnect(reason: String) {
        val captured = socket ?: return
        runCatching {
            val params = if (reason.isNotBlank()) listOf("reasonmsg" to reason.boundedText(100)) else emptyList()
            captured.executeSingleCommand("clientdisconnect", params, timeoutMs = 1_500L)
        }
        runCatching { captured.close() }
    }

    override suspend fun disconnectBounded(
        timeoutMs: Long,
        reason: String,
        onRequestSent: () -> Unit,
    ): DisconnectOutcome {
        val captured = socket ?: return DisconnectOutcome.NO_ACTIVE_SESSION
        if (!captured.isConnected) {
            onRequestSent()
            return DisconnectOutcome.NO_ACTIVE_SESSION
        }
        val budgetMs = timeoutMs.coerceIn(100L, 5_000L)
        val startedNanos = System.nanoTime()
        return withContext(Dispatchers.IO) {
            try {
                val params =
                    if (reason.isNotBlank()) {
                        listOf("reasonid" to "8", "reasonmsg" to reason.boundedText(100))
                    } else {
                        listOf("reasonid" to "8")
                    }
                runCatching {
                    captured.executeSingleCommand("clientdisconnect", params, timeoutMs = (budgetMs / 2L).coerceAtLeast(100L))
                }
                onRequestSent()
                val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
                val remainingMs = (budgetMs - elapsedMs).coerceAtLeast(10L)
                if (captured.awaitServerConfirmedLeave(remainingMs)) {
                    DisconnectOutcome.SERVER_CONFIRMED
                } else {
                    DisconnectOutcome.TIMED_OUT
                }
            } catch (_: Throwable) {
                onRequestSent()
                DisconnectOutcome.FAILED
            } finally {
                runCatching { captured.close() }
            }
        }
    }

    override suspend fun verifyLiveness(timeoutMs: Long): Boolean {
        val captured = socket ?: return false
        val generation = activeGeneration
        if (!captured.isConnected || !isCurrent(generation, captured)) return false
        return withContext(Dispatchers.IO) {
            runCatching {
                captured.executeSingleCommand("whoami", timeoutMs = timeoutMs.coerceIn(250L, 5_000L))
                isCurrent(generation, captured) && captured.isConnected
            }.getOrDefault(false)
        }
    }

    override suspend fun sendTextMessage(
        target: TextTarget,
        body: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome {
        val trimmedCheck = body.trim()
        if (trimmedCheck.isEmpty() || body.toByteArray(Charsets.UTF_8).size > MAX_TEXT_INPUT_BYTES) {
            return TextSendOutcome.NotSent(TextNotSentReason.INVALID_INPUT)
        }
        val capturedSocket = socket ?: return TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED)
        val capturedStore = snapshotStore ?: return TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED)
        val generation = activeGeneration
        if (!canSubmit() || !isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) {
            return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
        }
        return commandMutex.withLock {
            if (!canSubmit() || !isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) {
                return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            }
            val currentSnapshot = capturedStore.snapshot()
            val params =
                when (target) {
                    is TextTarget.Channel -> {
                        val cid = currentSnapshot.currentChannelId
                        if (cid == null || cid != target.channelId) {
                            return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
                        }
                        listOf("targetmode" to "2", "target" to target.channelId.toString(), "msg" to body)
                    }
                    is TextTarget.Private -> {
                        val peer =
                            currentSnapshot.participants.firstOrNull { it.id == target.clientId }
                                ?: return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
                        if (target.expectedUid != null && peer.uniqueIdentifier != target.expectedUid) {
                            return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
                        }
                        listOf("targetmode" to "1", "target" to target.clientId.toString(), "msg" to body)
                    }
                }
            withContext(Dispatchers.IO) {
                try {
                    capturedSocket.executeSingleCommand("sendtextmessage", params, timeoutMs = timeoutMs)
                    TextSendOutcome.Accepted
                } catch (error: CommandException) {
                    TextSendOutcome.Rejected(mapTextRejection(error.errorId), error.errorId)
                } catch (error: CommandProcessException) {
                    val code = error.serverErrorCode()
                    TextSendOutcome.Rejected(mapTextRejection(code ?: -1), code)
                } catch (_: TimeoutException) {
                    TextSendOutcome.Unknown
                } catch (_: IOException) {
                    TextSendOutcome.Unknown
                } catch (_: Exception) {
                    TextSendOutcome.Unknown
                }
            }
        }
    }

    override suspend fun pokeClient(
        target: TextTarget.Private,
        reason: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome {
        if (reason.toByteArray(Charsets.UTF_8).size > MAX_POKE_INPUT_BYTES) {
            return TextSendOutcome.NotSent(TextNotSentReason.INVALID_INPUT)
        }
        val capturedSocket = socket ?: return TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED)
        val capturedStore = snapshotStore ?: return TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED)
        val generation = activeGeneration
        if (!canSubmit() || !isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) {
            return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
        }
        return commandMutex.withLock {
            if (!canSubmit() || !isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) {
                return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            }
            val peer =
                capturedStore.snapshot().participants.firstOrNull { it.id == target.clientId }
                    ?: return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            if (target.expectedUid != null && peer.uniqueIdentifier != target.expectedUid) {
                return@withLock TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            }
            withContext(Dispatchers.IO) {
                try {
                    capturedSocket.executeSingleCommand(
                        name = "clientpoke",
                        parameters = listOf("clid" to target.clientId.toString(), "msg" to reason),
                        timeoutMs = timeoutMs,
                    )
                    TextSendOutcome.Accepted
                } catch (error: CommandException) {
                    TextSendOutcome.Rejected(mapTextRejection(error.errorId), error.errorId)
                } catch (error: CommandProcessException) {
                    val code = error.serverErrorCode()
                    TextSendOutcome.Rejected(mapTextRejection(code ?: -1), code)
                } catch (_: Exception) {
                    TextSendOutcome.Unknown
                }
            }
        }
    }

    override suspend fun updatePresence(
        desired: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome {
        val capturedSocket = socket ?: return ControlOutcome(ControlStatus.NOT_CONNECTED)
        val generation = activeGeneration
        if (!canSubmit() || !isCurrent(generation, capturedSocket)) {
            return ControlOutcome(ControlStatus.STALE)
        }
        if (!capturedSocket.isConnected) {
            return ControlOutcome(ControlStatus.NOT_CONNECTED)
        }
        if (!commandMutex.tryLock()) {
            return ControlOutcome(ControlStatus.BUSY)
        }
        return try {
            if (!canSubmit() || !isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) {
                return ControlOutcome(ControlStatus.STALE)
            }
            withContext(Dispatchers.IO) {
                try {
                    val awayMessage = if (desired.away) desired.awayMessage.boundedText(256) else ""
                    capturedSocket.executeSingleCommand(
                        name = "clientupdate",
                        parameters =
                            listOf(
                                "client_away" to if (desired.away) "1" else "0",
                                "client_away_message" to awayMessage,
                                "client_input_muted" to if (desired.inputMuted) "1" else "0",
                                "client_output_muted" to if (desired.outputMuted) "1" else "0",
                            ),
                        timeoutMs = timeoutMs,
                    )
                    snapshotStore?.updateOwnPresence(desired)
                    ControlOutcome(ControlStatus.ACCEPTED)
                } catch (_: CommandException) {
                    ControlOutcome(ControlStatus.REJECTED)
                } catch (_: CommandProcessException) {
                    ControlOutcome(ControlStatus.REJECTED)
                } catch (_: Exception) {
                    ControlOutcome(ControlStatus.UNKNOWN)
                }
            }
        } finally {
            commandMutex.unlock()
        }
    }

    override fun channelFiles(channelId: Int): ChannelFiles? {
        if (!channelFilesEnabled) return null
        val capturedSocket = socket ?: return null
        val capturedStore = snapshotStore ?: return null
        val generation = activeGeneration
        val host = activeHost
        if (!isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) return null
        if (capturedStore.snapshot().currentChannelId != channelId) return null
        val engine = Ts3jChannelFiles(capturedSocket, host, fileTransferMutex) { isCurrent(generation, capturedSocket) }
        return object : ChannelFiles {
            override fun isCurrent(): Boolean =
                this@Ts3jSessionClient.isCurrent(generation, capturedSocket) &&
                    capturedSocket.isConnected &&
                    capturedStore.snapshot().currentChannelId == channelId

            override suspend fun list(directory: String): ChannelFileResult<List<ChannelFileEntry>> =
                engine.listDirectory(channelId, capturedStore.channelPassword(channelId), directory, ::isCurrent)

            override suspend fun stageDownload(
                remotePath: String,
                cacheDirectory: Path,
            ): ChannelFileResult<Path> =
                engine.downloadToFile(
                    channelId = channelId,
                    channelPassword = capturedStore.channelPassword(channelId),
                    remotePath = remotePath,
                    cacheDirectory = cacheDirectory,
                    isCurrent = ::isCurrent,
                )
        }
    }

    override fun serverImages(): ServerImages? {
        val capturedSocket = socket ?: return null
        val generation = activeGeneration
        val host = activeHost
        if (!isCurrent(generation, capturedSocket) || !capturedSocket.isConnected) return null
        val engine = Ts3jChannelFiles(capturedSocket, host, fileTransferMutex) { isCurrent(generation, capturedSocket) }
        return ServerImages { image ->
            val path = serverAssetPath(image) ?: return@ServerImages ChannelFileResult.Failed(ChannelFileFailure.INVALID_RESPONSE)
            engine.downloadBytes(channelId = 0, remotePath = path) {
                isCurrent(generation, capturedSocket) && capturedSocket.isConnected
            }
        }
    }

    override fun attachmentDownload(
        attachment: ChannelAttachment,
        isCurrent: () -> Boolean,
    ): AttachmentDownload? {
        if (!channelFilesEnabled) return null
        val capturedSocket = socket ?: return null
        val capturedStore = snapshotStore ?: return null
        val generation = activeGeneration
        val host = activeHost
        val currentSnapshot = capturedStore.snapshot()
        if (currentSnapshot.serverUid != attachment.serverUid) return null
        if (currentSnapshot.channels.none { it.id == attachment.channelId }) return null
        val engine = Ts3jChannelFiles(capturedSocket, host, fileTransferMutex) { isCurrent(generation, capturedSocket) }
        return object : AttachmentDownload {
            override fun isCurrent(): Boolean =
                isCurrent() &&
                    this@Ts3jSessionClient.isCurrent(generation, capturedSocket) &&
                    capturedSocket.isConnected &&
                    capturedStore.snapshot().let { snap ->
                        snap.serverUid == attachment.serverUid && snap.channels.any { it.id == attachment.channelId }
                    }

            override suspend fun stage(cacheDirectory: Path): ChannelFileResult<Path> =
                engine.downloadToFile(
                    channelId = attachment.channelId,
                    channelPassword = capturedStore.channelPassword(attachment.channelId),
                    remotePath = attachment.remotePath,
                    cacheDirectory = cacheDirectory,
                    isCurrent = this::isCurrent,
                )
        }
    }

    override fun close() {
        val captured =
            synchronized(lock) {
                activeGeneration = generationCounter.incrementAndGet()
                snapshotStore = null
                socket.also { socket = null }
            }
        runCatching { captured?.microphone = null }
        runCatching { captured?.close() }
    }

    private fun isCurrent(
        generation: Long,
        expectedSocket: StateAwareTeamspeakClientSocket,
    ): Boolean = activeGeneration == generation && socket === expectedSocket

    private fun connectSocket(
        clientSocket: StateAwareTeamspeakClientSocket,
        config: ServerConfig,
    ) {
        val address = InetSocketAddress(config.host, config.port)
        clientSocket.connect(address, config.password.takeIf { it.isNotEmpty() }, CONNECT_TIMEOUT_MS)
    }

    private fun populateInitialState(
        clientSocket: StateAwareTeamspeakClientSocket,
        store: SessionSnapshotStore,
        config: ServerConfig,
    ) {
        runCatching { clientSocket.subscribeAll() }
        val initMeta = clientSocket.initServerMetadata()
        val whoami = runCatching { clientSocket.executeSingleCommand("whoami", timeoutMs = 4_000L).firstOrNull() }.getOrNull()
        val ownClientId =
            whoami?.get("client_id")?.toIntOrNull()
                ?: runCatching { clientSocket.clientId }.getOrNull()?.takeIf { it > 0 }
        val ownChannelId = whoami?.get("client_channel_id")?.toIntOrNull()
        val serverUid =
            VirtualServerUid.parse(whoami?.get("virtualserver_unique_identifier"))
                ?: VirtualServerUid.parse(initMeta["virtualserver_unique_identifier"])

        val serverInfo = runCatching { clientSocket.executeSingleCommand("serverinfo", timeoutMs = 4_000L).firstOrNull() }.getOrNull()
        val serverName = serverInfo?.get("virtualserver_name") ?: initMeta["virtualserver_name"]
        val resolvedUid = serverUid ?: VirtualServerUid.parse(serverInfo?.get("virtualserver_unique_identifier"))
        val serverIcon =
            parseIconId(serverInfo?.get("virtualserver_icon_id"))
                ?: parseIconId(initMeta["virtualserver_icon_id"])

        val channelRows =
            runCatching {
                clientSocket.executeSingleCommand(
                    name = "channellist",
                    options = listOf("topic", "flags", "limits", "icon"),
                    timeoutMs = 5_000L,
                )
            }.getOrElse { emptyList() }

        val clientRows =
            runCatching {
                clientSocket.executeSingleCommand(
                    name = "clientlist",
                    options = listOf("uid", "away", "voice", "icon"),
                    timeoutMs = 5_000L,
                )
            }.getOrElse { emptyList() }

        store.replaceInitial(
            ownClientId = ownClientId,
            ownChannelId = ownChannelId,
            serverName = serverName,
            serverUid = resolvedUid,
            serverIcon = serverIcon,
            channelRows = channelRows,
            clientRows = clientRows,
        )

        val desiredChannel = config.defaultChannelId
        if (desiredChannel != null && desiredChannel > 0 && store.snapshot().currentChannelId != desiredChannel) {
            runCatching {
                val params = ArrayList<Pair<String, String>>(3)
                params.add("clid" to (ownClientId ?: return@runCatching).toString())
                params.add("cid" to desiredChannel.toString())
                if (config.channelPassword.isNotEmpty()) params.add("cpw" to config.channelPassword)
                clientSocket.executeSingleCommand("clientmove", params, timeoutMs = 4_000L)
                store.recordChannelPassword(desiredChannel, config.channelPassword)
                store.updateOwnChannel(ownClientId, desiredChannel)
            }
        }
    }

    private fun mapTextRejection(errorId: Int): TextRejection =
        when (errorId) {
            2568 -> TextRejection.PERMISSION
            1541, 1542, 513 -> TextRejection.INVALID_INPUT
            else -> TextRejection.SERVER
        }

    private fun serverAssetPath(image: ServerImage): String? =
        when (image) {
            is ServerImage.Icon -> {
                val unsigned = image.id and 0xFFFF_FFFFL
                if (unsigned == 0L) null else "/icon_$unsigned"
            }
            is ServerImage.Avatar -> {
                val avatarName = encodeAvatarIdentifier(image.clientUid) ?: return null
                "/avatar_$avatarName"
            }
        }

    private fun encodeAvatarIdentifier(uidBase64: String): String? {
        val raw =
            try {
                Base64.getDecoder().decode(uidBase64.trim())
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (raw.isEmpty() || raw.size > 64) return null
        val out = StringBuilder(raw.size * 2)
        for (byte in raw) {
            val unsigned = byte.toInt() and 0xFF
            out.append(('a'.code + (unsigned ushr 4)).toChar())
            out.append(('a'.code + (unsigned and 0x0F)).toChar())
        }
        return out.toString()
    }

    private inner class SocketEventBridge(
        private val generation: Long,
        private val socket: StateAwareTeamspeakClientSocket,
        private val store: SessionSnapshotStore,
        private val listener: Ts3SessionListener,
        private val terminalDelivered: AtomicBoolean,
    ) : TS3Listener {
        override fun onTextMessage(event: TextMessageEvent) {
            if (!isCurrent(generation, socket)) return
            val mode =
                when (event.targetMode) {
                    TextMessageTargetMode.CLIENT -> TextTargetMode.PRIVATE
                    TextMessageTargetMode.CHANNEL -> TextTargetMode.CHANNEL
                    TextMessageTargetMode.SERVER -> TextTargetMode.SERVER
                    else -> TextTargetMode.UNKNOWN
                }
            val rawMessage = runCatching { event.message }.getOrNull()
            val issue =
                when {
                    rawMessage == null -> TextEventIssue.MISSING_BODY
                    rawMessage.toByteArray(Charsets.UTF_8).size > MAX_TEXT_EVENT_BYTES -> TextEventIssue.TRUNCATED
                    else -> null
                }
            val boundedBody = rawMessage.orEmpty().boundedText(MAX_TEXT_EVENT_BYTES)
            val targetClientId =
                if (mode == TextTargetMode.PRIVATE) {
                    runCatching { event.targetClientId.takeIf { it > 0 } ?: event.map["target"]?.toIntOrNull() }.getOrNull()
                } else {
                    null
                }
            listener.onTextMessage(
                Ts3TextEvent(
                    mode = mode,
                    targetId = targetClientId,
                    invokerId = runCatching { event.invokerId }.getOrNull()?.takeIf { it > 0 },
                    invokerUid = runCatching { event.invokerUniqueId }.getOrNull()?.takeIf { it.isNotBlank() },
                    invokerName = runCatching { event.invokerName }.getOrNull(),
                    body = boundedBody,
                    issue = issue,
                ),
            )
        }

        override fun onClientPoke(event: ClientPokeEvent) {
            if (!isCurrent(generation, socket)) return
            val rawMessage = runCatching { event.message }.getOrNull()
            val issue =
                when {
                    rawMessage != null && rawMessage.toByteArray(Charsets.UTF_8).size > MAX_TEXT_EVENT_BYTES -> TextEventIssue.TRUNCATED
                    else -> null
                }
            listener.onPoke(
                Ts3PokeEvent(
                    invokerId = runCatching { event.invokerId }.getOrNull()?.takeIf { it > 0 },
                    invokerUid = runCatching { event.invokerUniqueId }.getOrNull()?.takeIf { it.isNotBlank() },
                    invokerName = runCatching { event.invokerName }.getOrNull(),
                    body = rawMessage.orEmpty().boundedText(MAX_TEXT_EVENT_BYTES),
                    issue = issue,
                ),
            )
        }

        override fun onClientJoin(event: ClientJoinEvent) {
            if (!isCurrent(generation, socket)) return
            store.onClientJoin(event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onClientLeave(event: ClientLeaveEvent) {
            if (!isCurrent(generation, socket)) return
            val leftId = event.clientId
            val ownId = store.snapshot().ownClientId
            if (ownId != null && leftId == ownId) {
                socket.markServerConfirmedLeave()
                val reasonId = event.map["reasonid"]?.toIntOrNull() ?: 0
                val category =
                    when (reasonId) {
                        6 -> ConnectionFailureCategory.BANNED
                        else -> ConnectionFailureCategory.NONE
                    }
                val retryable = reasonId !in setOf(4, 5, 6, 8)
                if (terminalDelivered.compareAndSet(false, true)) {
                    listener.onStatusChanged(
                        ConnectionStatus(
                            phase = if (category == ConnectionFailureCategory.NONE) ConnectionPhase.DISCONNECTED else ConnectionPhase.ERROR,
                            detail = "clientleftview:$reasonId",
                            retryable = retryable,
                            category = category,
                        ),
                    )
                }
                return
            }
            store.onClientLeave(leftId)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onClientMoved(event: ClientMovedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onClientMoved(event.clientId, event.targetChannelId)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onClientChanged(event: ClientUpdatedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onClientUpdated(event.clientId, event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onChannelCreate(event: ChannelCreateEvent) {
            if (!isCurrent(generation, socket)) return
            store.onChannelUpsert(event.channelId, event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onChannelEdit(event: ChannelEditedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onChannelUpsert(event.channelId, event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onChannelDescriptionChanged(event: ChannelDescriptionEditedEvent) = Unit

        override fun onChannelMoved(event: ChannelMovedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onChannelMoved(event.channelId, event.channelParentId, event.channelOrder)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onChannelDeleted(event: ChannelDeletedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onChannelDeleted(event.channelId)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onChannelPasswordChanged(event: ChannelPasswordChangedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onChannelUpsert(event.channelId, event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onServerEdit(event: ServerEditedEvent) {
            if (!isCurrent(generation, socket)) return
            store.onServerEdited(event.map)
            listener.onSnapshotChanged(store.snapshot())
        }

        override fun onDisconnected(event: DisconnectedEvent) {
            if (!isCurrent(generation, socket)) return
            if (terminalDelivered.compareAndSet(false, true)) {
                val rejection = socket.takeHandshakeRejection()
                val category = rejection?.connectionFailureCategory() ?: ConnectionFailureCategory.NETWORK
                val retryable = rejection?.isRetryableConnectionFailure() ?: true
                listener.onStatusChanged(
                    ConnectionStatus(
                        phase = if (rejection != null) ConnectionPhase.ERROR else ConnectionPhase.DISCONNECTED,
                        detail = rejection?.sanitizedFailureTypes() ?: "disconnected",
                        retryable = retryable,
                        category = category,
                    ),
                )
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val CHANNEL_MOVE_TIMEOUT_MS = 5_000L
    }
}

internal class SessionSnapshotStore {
    private val channels = LinkedHashMap<Int, Ts3Channel>()
    private val participants = LinkedHashMap<Int, Ts3Participant>()
    private val channelPasswords = HashMap<Int, String>()
    private var ownClientId: Int? = null
    private var currentChannelId: Int? = null
    private var serverName: String? = null
    private var serverUid: VirtualServerUid? = null
    private var serverIcon: ServerImage.Icon? = null

    @Synchronized
    fun replaceInitial(
        ownClientId: Int?,
        ownChannelId: Int?,
        serverName: String?,
        serverUid: VirtualServerUid?,
        serverIcon: ServerImage.Icon?,
        channelRows: Iterable<Map<String, String>>,
        clientRows: Iterable<Map<String, String>>,
    ) {
        this.ownClientId = ownClientId
        this.currentChannelId = ownChannelId
        this.serverName = serverName
        this.serverUid = serverUid
        this.serverIcon = serverIcon
        channels.clear()
        participants.clear()
        for (row in channelRows) {
            val cid = row["cid"]?.toIntOrNull() ?: continue
            channels[cid] = parseChannel(cid, row, null)
        }
        for (row in clientRows) {
            if ((row["client_type"]?.toIntOrNull() ?: 0) != 0) continue
            val clid = row["clid"]?.toIntOrNull() ?: continue
            val participant = parseParticipant(clid, row, null)
            participants[clid] = participant
        }
        if (ownClientId != null && ownChannelId != null && ownClientId !in participants) {
            participants[ownClientId] = Ts3Participant(id = ownClientId, channelId = ownChannelId, nickname = "Client $ownClientId")
        }
        recomputeChannelCounts()
    }

    @Synchronized
    fun recordChannelPassword(
        channelId: Int,
        password: String,
    ) {
        if (password.isEmpty()) {
            channelPasswords.remove(channelId)
        } else {
            channelPasswords[channelId] = password
        }
    }

    @Synchronized
    fun channelPassword(channelId: Int): String = channelPasswords[channelId].orEmpty()

    @Synchronized
    fun updateOwnChannel(
        clientId: Int,
        channelId: Int,
    ) {
        if (ownClientId == clientId) {
            currentChannelId = channelId
        }
        participants[clientId]?.let { existing ->
            participants[clientId] = existing.copy(channelId = channelId)
        }
        recomputeChannelCounts()
    }

    @Synchronized
    fun updateOwnPresence(desired: OwnPresence) {
        val ownId = ownClientId ?: return
        participants[ownId]?.let { existing ->
            participants[ownId] =
                existing.copy(
                    isAway = desired.away,
                    awayMessage = if (desired.away) desired.awayMessage else "",
                    isInputMuted = desired.inputMuted,
                    isOutputMuted = desired.outputMuted,
                )
        }
    }

    @Synchronized
    fun onClientJoin(map: Map<String, String>) {
        if ((map["client_type"]?.toIntOrNull() ?: 0) != 0) return
        val clid = map["clid"]?.toIntOrNull() ?: return
        participants[clid] = parseParticipant(clid, map, participants[clid])
        recomputeChannelCounts()
    }

    @Synchronized
    fun onClientLeave(clientId: Int) {
        participants.remove(clientId)
        recomputeChannelCounts()
    }

    @Synchronized
    fun onClientMoved(
        clientId: Int,
        targetChannelId: Int,
    ) {
        participants[clientId]?.let { existing ->
            participants[clientId] = existing.copy(channelId = targetChannelId)
        }
        if (clientId == ownClientId) {
            currentChannelId = targetChannelId
        }
        recomputeChannelCounts()
    }

    @Synchronized
    fun onClientUpdated(
        clientId: Int,
        map: Map<String, String>,
    ) {
        val existing = participants[clientId] ?: return
        participants[clientId] = parseParticipant(clientId, map, existing)
    }

    @Synchronized
    fun onChannelUpsert(
        channelId: Int,
        map: Map<String, String>,
    ) {
        channels[channelId] = parseChannel(channelId, map, channels[channelId])
        recomputeChannelCounts()
    }

    @Synchronized
    fun onChannelMoved(
        channelId: Int,
        parentId: Int,
        order: Int,
    ) {
        val existing = channels[channelId] ?: return
        channels[channelId] = existing.copy(parentId = parentId, order = order)
    }

    @Synchronized
    fun onChannelDeleted(channelId: Int) {
        channels.remove(channelId)
        channelPasswords.remove(channelId)
    }

    @Synchronized
    fun onServerEdited(map: Map<String, String>) {
        map["virtualserver_name"]?.let { serverName = it }
        if ("virtualserver_icon_id" in map) {
            serverIcon = parseIconId(map["virtualserver_icon_id"])
        }
    }

    @Synchronized
    fun snapshot(): SessionSnapshot =
        SessionSnapshot(
            channels = channels.values.toList(),
            participants = participants.values.toList(),
            ownClientId = ownClientId,
            serverName = serverName,
            serverUid = serverUid,
            serverIcon = serverIcon,
        )

    private fun recomputeChannelCounts() {
        val counts = HashMap<Int, Int>()
        for (participant in participants.values) {
            counts[participant.channelId] = (counts[participant.channelId] ?: 0) + 1
        }
        for ((id, channel) in channels.entries) {
            val count = counts[id] ?: 0
            if (channel.clientCount != count) {
                channels[id] = channel.copy(clientCount = count)
            }
        }
    }

    private fun parseChannel(
        cid: Int,
        map: Map<String, String>,
        existing: Ts3Channel?,
    ): Ts3Channel {
        val parentId = map["pid"]?.toIntOrNull() ?: existing?.parentId ?: 0
        val order = map["channel_order"]?.toIntOrNull() ?: existing?.order ?: 0
        val name = map["channel_name"] ?: existing?.name ?: "Channel $cid"
        val isDefault = map["channel_flag_default"]?.let { it == "1" } ?: existing?.isDefault ?: false
        val hasPassword = map["channel_flag_password"]?.let { it == "1" } ?: existing?.hasPassword ?: false
        val topic = if ("channel_topic" in map) map["channel_topic"]?.takeIf { it.isNotEmpty() } else existing?.topic
        val icon = if ("channel_icon_id" in map) parseIconId(map["channel_icon_id"]) else existing?.icon
        return Ts3Channel(
            id = cid,
            parentId = parentId,
            order = order,
            name = name,
            clientCount = existing?.clientCount ?: 0,
            isDefault = isDefault,
            hasPassword = hasPassword,
            topic = topic,
            icon = icon,
        )
    }

    private fun parseParticipant(
        clid: Int,
        map: Map<String, String>,
        existing: Ts3Participant?,
    ): Ts3Participant {
        val channelId = map["cid"]?.toIntOrNull() ?: map["ctid"]?.toIntOrNull() ?: existing?.channelId ?: 0
        val nickname = map["client_nickname"] ?: existing?.nickname ?: "Client $clid"
        val isTalking = map["client_flag_talking"]?.let { it == "1" } ?: existing?.isTalking ?: false
        val inputMuted =
            map["client_input_muted"]?.let { it == "1" }
                ?: map["client_input_hardware"]?.let { it == "0" }
                ?: existing?.isInputMuted
                ?: false
        val outputMuted =
            map["client_output_muted"]?.let { it == "1" }
                ?: map["client_output_hardware"]?.let { it == "0" }
                ?: existing?.isOutputMuted
                ?: false
        val uid = map["client_unique_identifier"]?.takeIf { it.isNotBlank() } ?: existing?.uniqueIdentifier.orEmpty()
        val isAway = map["client_away"]?.let { it == "1" } ?: existing?.isAway ?: false
        val awayMessage = if ("client_away_message" in map) map["client_away_message"].orEmpty() else existing?.awayMessage.orEmpty()
        val avatar =
            if ("client_flag_avatar" in map) {
                ServerImage.avatar(uid, map["client_flag_avatar"])
            } else {
                existing?.avatar
            }
        return Ts3Participant(
            id = clid,
            channelId = channelId,
            nickname = nickname,
            isTalking = isTalking,
            isInputMuted = inputMuted,
            isOutputMuted = outputMuted,
            uniqueIdentifier = uid,
            isAway = isAway,
            awayMessage = awayMessage,
            avatar = avatar,
        )
    }
}

private fun parseIconId(raw: String?): ServerImage.Icon? = ServerImage.icon(raw)
