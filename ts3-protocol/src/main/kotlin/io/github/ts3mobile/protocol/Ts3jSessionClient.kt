package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.command.CommandException
import com.github.manevolent.ts3j.event.DisconnectedEvent
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.protocol.PacketKind
import com.github.manevolent.ts3j.util.Ts3Crypt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.TimeoutException

class Ts3jSessionClient : Ts3SessionClient {
    private val socketFactory: Ts3jClientSocketFactory
    private val clockNanos: () -> Long
    private val generation = SessionGenerationGate()
    private val snapshotStore = SessionSnapshotStore()
    private val snapshotDelivery = Any()
    private val snapshotQueue = ArrayDeque<QueuedSnapshot>()
    private var snapshotDelivering = false
    private val sessionWorkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Accessed only inside the generation gate.
    private var groupRefresh: Job? = null
    private var bulkSnapshot: Job? = null

    constructor() : this(Ts3jClientSocketFactory { LocalTeamspeakClientSocketAdapter() })

    constructor(voiceTiming: VoiceTimingCollector) :
        this(Ts3jClientSocketFactory { LocalTeamspeakClientSocketAdapter(voiceTiming = voiceTiming) })

    constructor(voiceTiming: VoiceTimingCollector, verifyAttachmentIdentity: Boolean) : this(
        Ts3jClientSocketFactory {
            LocalTeamspeakClientSocketAdapter(voiceTiming = voiceTiming, verifyAttachmentIdentity = verifyAttachmentIdentity)
        },
    )

    internal constructor(socketFactory: Ts3jClientSocketFactory, clockNanos: () -> Long = System::nanoTime) {
        this.socketFactory = socketFactory
        this.clockNanos = clockNanos
    }

    @Volatile
    private var socket: Ts3jClientSocket? = null

    /**
     * Set inside the session gate whenever a failure or server-issued disconnect is
     * reported for the current generation, so [transportConnected] cannot report
     * the same event a second time as an unexplained transport loss.
     */
    @Volatile
    private var failureReported = false

    @Volatile
    private var listener: Ts3SessionListener? = null

    @Volatile
    private var voiceSource: EncodedVoiceSource? = null

    @Volatile
    private var closed = false

    private data class QueuedSnapshot(
        val token: Long,
        val listener: Ts3SessionListener,
        val snapshot: SessionSnapshot,
    )

    override fun connect(
        config: ServerConfig,
        identityMaterial: String,
        listener: Ts3SessionListener,
    ) {
        val normalized = config.normalized()
        val validationError = normalized.validationError()
        require(validationError == null) { validationError ?: "Invalid server configuration" }

        var rejectedClosed = false
        val (token, previousSocket) =
            generation.begin { nextToken ->
                if (closed) {
                    rejectedClosed = true
                    nextToken to null
                } else {
                    val previous = detachSocket()
                    failureReported = false
                    this.listener = listener
                    snapshotStore.clear()
                    nextToken to previous
                }
            }
        if (rejectedClosed) {
            val status = ConnectionStatus(ConnectionPhase.ERROR, "Session client is closed", retryable = false)
            runCatching { listener.onStatusChanged(status) }
            throw IllegalStateException("Session client is closed")
        }
        disconnectQuietly(previousSocket)
        emitStatus(token, ConnectionStatus(ConnectionPhase.CONNECTING))

        val identity =
            try {
                Ts3IdentityCodec.decode(identityMaterial)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                val reported = InvalidIdentityMaterial()
                logFailure("connection preparation failed", reported)
                reportConnectionFailure(token, ConnectionAttemptGate(), reported)
                generation.withCurrent(token) { failureReported = true }
                throw reported
            }
        var resolvedAddress: InetSocketAddress? = null
        for (attemptIndex in 0..MAX_HANDSHAKE_WIDTH_RETRIES) {
            if (!generation.isCurrent(token)) return
            val connectionAttempt = ConnectionAttemptGate()
            val canRetryHandshakeWidth = attemptIndex < MAX_HANDSHAKE_WIDTH_RETRIES
            var client: Ts3jClientSocket? = null
            var socketAssigned = false
            try {
                val created = socketFactory.create()
                client = created
                val voiceReceiver =
                    Ts3jVoiceReceiver(clockNanos, ::logDiagnostic, ::logFailure) {
                        generation.withCurrent(token) {
                            this.listener.takeIf { socket === created && created.isConnected }
                        }
                    }
                created.setIdentity(identity)
                created.setNickname(normalized.nickname)
                created.setHWID(identity.uid.toBase64())
                created.setExceptionHandler { error ->
                    if (created.handshakeRejection != null) return@setExceptionHandler
                    val voiceFailure = error.classifyNonFatalVoiceReadFailure()
                    if (voiceFailure != null) {
                        voiceReceiver.dropped(voiceFailure)
                        return@setExceptionHandler
                    }
                    val delivery =
                        generation.withCurrent(token) {
                            if (socket !== created) return@withCurrent null
                            connectionAttempt.recordFailure(
                                error,
                                suppressActiveEmission = canRetryHandshakeWidth && error.isTs3jHandshakeWidthFailure(),
                            )
                        } ?: return@setExceptionHandler
                    logFailure("background protocol failure", error)
                    if (delivery == ConnectionAttemptGate.FailureDelivery.EMIT_NOW) {
                        emitConnectionFailureStatus(token, error, expectedSocket = created)
                    }
                }
                created.setVoiceHandler(voiceReceiver::voice)
                created.setWhisperHandler(voiceReceiver::whisper)
                created.addListener(createEventAdapter(created, token, connectionAttempt))
                val registered =
                    generation.withCurrent(token) {
                        socket = created
                        failureReported = false
                        snapshotStore.clear()
                        created.setMicrophone(voiceSource?.toMicrophone(token, created))
                        socketAssigned = true
                        true
                    } == true
                if (!registered) {
                    runCatching { created.close() }
                    return
                }

                val address =
                    resolvedAddress ?: InetSocketAddress(
                        InetAddress.getByName(normalized.host),
                        normalized.port,
                    ).also { resolvedAddress = it }
                logDiagnostic("starting TeamSpeak UDP connection")
                created.connect(address, normalized.password.toTs3jServerPassword(), CONNECT_TIMEOUT_MS)
                if (shouldAbortCurrentSocket(token, created)) {
                    runCatching { created.close() }
                    return
                }
                try {
                    created.subscribeAll { generation.withCurrent(token) { socket === created } == true }
                } catch (error: CommandException) {
                    logDiagnostic("event subscriptions unavailable: ${error.conciseMessage()}")
                }
                if (shouldAbortCurrentSocket(token, created)) {
                    runCatching { created.close() }
                    return
                }
                val connectedEmissionStarted =
                    generation.withCurrent(token) {
                        if (socket !== created) false else connectionAttempt.beginConnectedEmission()
                    } ?: return
                if (!connectedEmissionStarted) {
                    throw checkNotNull(connectionAttempt.failureOrNull())
                }
                try {
                    publishSnapshot(token, expectedSocket = created)
                    emitStatus(token, ConnectionStatus(ConnectionPhase.CONNECTED))
                } finally {
                    when (val deferred = connectionAttempt.completeConnectedEmission()) {
                        is ConnectionAttemptGate.DeferredTerminalOutcome.Failure ->
                            emitConnectionFailureStatus(token, deferred.error)

                        is ConnectionAttemptGate.DeferredTerminalOutcome.ServerDisconnected ->
                            emitServerDisconnectedStatus(token, deferred.status)

                        null -> refreshGroupLists(token, created)
                    }
                }
                return
            } catch (error: Throwable) {
                val activeClient = client
                val reportedError =
                    activeClient?.handshakeRejection ?: connectionAttempt.failureOrNull() ?: activeClient?.let {
                        error.withNetworkDiagnostics(it)
                    } ?: error
                var currentGeneration = false
                val shouldClose =
                    activeClient != null &&
                        (
                            generation.withCurrent(token) {
                                currentGeneration = true
                                if (socket === activeClient) {
                                    socket = null
                                    true
                                } else {
                                    !socketAssigned
                                }
                            } ?: true
                        )
                if (shouldClose) runCatching { activeClient?.close() }
                if (error is CancellationException) throw error
                if (canRetryHandshakeWidth && currentGeneration && reportedError.isTs3jHandshakeWidthFailure()) {
                    logDiagnostic("retrying transient TeamSpeak handshake failure")
                    continue
                }
                logFailure("connection failed", reportedError)
                reportConnectionFailure(token, connectionAttempt, reportedError)
                generation.withCurrent(token) { failureReported = true }
                throw reportedError
            }
        }
    }

    override fun disconnect(reason: String) {
        val (current, targetListener) =
            generation.invalidate {
                val previous = detachSocket()
                snapshotStore.clear()
                previous to listener
            }
        if (current == null) {
            targetListener?.onStatusChanged(ConnectionStatus())
            return
        }
        targetListener?.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTING))
        try {
            runCatching { current.disconnect(reason) }
        } finally {
            runCatching { current.close() }
            targetListener?.onSnapshotChanged(SessionSnapshot.Empty)
            targetListener?.onStatusChanged(ConnectionStatus())
        }
    }

    override fun setVoiceSource(source: EncodedVoiceSource?) {
        val token = generation.currentToken()
        generation.withCurrent(token) {
            voiceSource = source
            val current = socket
            if (current != null) {
                current.setMicrophone(source?.toMicrophone(token, current))
            }
        }
    }

    /**
     * Bounded, server-confirmed disconnect.
     *
     * The current session is captured and invalidated before anything else, so
     * the old listener, generation and microphone stop being used immediately and
     * a replacement session started meanwhile is never touched. Only the captured
     * socket is closed afterwards, even when the caller cancels the surrounding
     * coroutine: the exit is already in flight, and leaving the socket open would
     * keep the server-side session alive.
     *
     * The result is the transport's own outcome, so a local close, a watchdog
     * transition or a lost acknowledgement is never reported as
     * [DisconnectOutcome.SERVER_CONFIRMED]. No status is emitted here; the caller
     * owns the user-visible state once the session is gone.
     */
    override suspend fun disconnectBounded(
        timeoutMs: Long,
        reason: String,
        onRequestSent: () -> Unit,
    ): DisconnectOutcome {
        val startedAt = clockNanos()
        require(timeoutMs > 0L) { "Disconnect timeout must be positive" }
        val captured =
            generation.invalidate {
                val previous = detachSocket()
                snapshotStore.clear()
                listener = null
                previous
            }
        if (captured == null) return DisconnectOutcome.NO_ACTIVE_SESSION

        // Stop the old socket's microphone before the exit, so no further voice
        // frame can be sent even if the server never answers the leave request.
        try {
            captured.setMicrophone(null)
        } catch (error: Throwable) {
            // The exit must not be blocked by a microphone that cannot be stopped,
            // but the failure is reported instead of hidden.
            logFailure("stopping the old microphone failed", error)
        }
        return try {
            withContext(Dispatchers.IO) {
                val remaining = timeoutMs - (clockNanos() - startedAt) / 1_000_000L
                if (remaining <= 0) {
                    DisconnectOutcome.TIMED_OUT
                } else {
                    captured.disconnectBounded(remaining, reason, onRequestSent)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logFailure("bounded disconnect failed", error)
            DisconnectOutcome.FAILED
        } finally {
            runCatching { captured.close() }
        }
    }

    override suspend fun sendTextMessage(
        target: TextTarget,
        body: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome =
        submitToCapturedSocket(target, canSubmit) { captured, valid ->
            captured.sendTextMessage(target, body, timeoutMs, valid)
        }

    override suspend fun pokeClient(
        target: TextTarget.Private,
        reason: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome =
        submitToCapturedSocket(target, canSubmit) { captured, valid ->
            captured.pokeClient(target, reason, timeoutMs, valid)
        }

    private suspend fun submitToCapturedSocket(
        target: TextTarget,
        canSubmit: () -> Boolean,
        submit: (Ts3jClientSocket, () -> Boolean) -> TextSendOutcome,
    ): TextSendOutcome {
        val token = generation.currentToken()
        val captured =
            generation.withCurrent(token) { socket?.takeIf { it.isConnected } }
                ?: return TextSendOutcome.NotSent(TextNotSentReason.NOT_CONNECTED)
        val visit =
            if (target is TextTarget.Channel) {
                snapshotStore.channelRevision(captured.clientId, target.channelId)
                    ?: return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            } else {
                null
            }
        val valid = {
            val currentTarget =
                generation.withCurrent(token) {
                    socket === captured && captured.isConnected &&
                        when (target) {
                            is TextTarget.Channel -> snapshotStore.channelRevision(captured.clientId, target.channelId) == visit
                            is TextTarget.Private ->
                                snapshotStore.participant(target.clientId)?.let {
                                    target.expectedUid == null || it.uniqueIdentifier == target.expectedUid
                                } == true
                        }
                } == true
            currentTarget && canSubmit()
        }
        return runInterruptible(Dispatchers.IO) {
            if (!valid()) {
                TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            } else {
                submit(captured, valid)
            }
        }
    }

    override suspend fun updatePresence(
        presence: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(
            canSubmit,
            ControlOutcome(ControlStatus.NOT_SENT),
        ) { client, valid -> client.updatePresence(presence, timeoutMs, valid) }

    override suspend fun updateTalkPowerRequest(
        request: TalkPowerRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(
            canSubmit,
            ControlOutcome(ControlStatus.NOT_SENT),
        ) { client, valid -> client.updateTalkPowerRequest(request, timeoutMs, valid) }

    override suspend fun channelInfo(
        channelId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ChannelInfoResult =
        capturedControl(
            canSubmit,
            ChannelInfoResult(ControlOutcome(ControlStatus.NOT_SENT)),
        ) { client, valid -> client.channelInfo(channelId, timeoutMs, valid) }

    override suspend fun clientInfo(
        clientId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ClientInfoResult =
        capturedControl(canSubmit, ClientInfoResult(ControlOutcome(ControlStatus.NOT_SENT))) { client, valid ->
            client.clientInfo(clientId, timeoutMs, valid)
        }

    override suspend fun moveClient(
        request: MoveClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(canSubmit, ControlOutcome(ControlStatus.NOT_SENT)) { client, valid ->
            client.moveClient(request, timeoutMs, valid)
        }

    override suspend fun setClientTalker(
        request: TalkerGrantRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(canSubmit, ControlOutcome(ControlStatus.NOT_SENT)) { client, valid ->
            client.setClientTalker(request, timeoutMs, valid)
        }

    override suspend fun kickClient(
        request: KickClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(canSubmit, ControlOutcome(ControlStatus.NOT_SENT)) { client, valid ->
            client.kickClient(request, timeoutMs, valid)
        }

    override suspend fun createTemporaryChannel(
        request: CreateChannelRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        capturedControl(canSubmit, ControlOutcome(ControlStatus.NOT_SENT)) { client, valid ->
            client.createTemporaryChannel(request, timeoutMs, valid)
        }

    override fun channelFiles(channelId: Int): ChannelFiles? = channelFiles(channelId, "")

    override fun channelFiles(
        channelId: Int,
        channelPassword: String,
    ): ChannelFiles? {
        val token = generation.currentToken()
        return generation.withCurrent(token) {
            val captured = socket?.takeIf { it.isConnected } ?: return@withCurrent null
            val transport = captured.channelFiles ?: return@withCurrent null
            val clientId = captured.clientId
            val revision = snapshotStore.channelRevision(clientId, channelId) ?: return@withCurrent null
            val passwordHash = if (channelPassword.isEmpty()) "" else Ts3Crypt.hashPassword(channelPassword)
            BoundChannelFiles(transport, channelId, supportsUpload = true, passwordHash = passwordHash) {
                generation.withCurrent(token) {
                    socket === captured && captured.isConnected && snapshotStore.channelRevision(clientId, channelId) == revision
                } == true
            }
        }
    }

    override fun serverImages(): ServerImages? {
        val token = generation.currentToken()
        return generation.withCurrent(token) {
            val captured = socket?.takeIf { it.isConnected } ?: return@withCurrent null
            val transport = captured.channelFiles ?: return@withCurrent null
            BoundServerImages(transport) {
                generation.withCurrent(token) { socket === captured && captured.isConnected } == true
            }
        }
    }

    override fun ownAvatarControl(): OwnAvatarControl? {
        val token = generation.currentToken()
        return generation.withCurrent(token) {
            val captured = socket?.takeIf { it.isConnected } ?: return@withCurrent null
            val transport = captured.channelFiles ?: return@withCurrent null
            val clientId = captured.clientId
            val uid =
                snapshotStore.participant(clientId)?.uniqueIdentifier
                    ?.takeIf { it.isNotBlank() } ?: return@withCurrent null

            fun current(): Boolean = generation.withCurrent(token) { socket === captured && captured.isConnected } == true

            BoundOwnAvatar(transport, uid, ::current, captured::updateAvatarFlag) { avatar ->
                val changed =
                    generation.withCurrent(token) {
                        if (socket !== captured || !captured.isConnected) return@withCurrent false
                        snapshotStore.updateParticipant(clientId) { if (it.uniqueIdentifier == uid) it.copy(avatar = avatar) else it }
                        true
                    }
                if (changed == true) publishSnapshot(token, expectedSocket = captured)
            }
        }
    }

    override fun attachmentDownload(
        attachment: ChannelAttachment,
        canSubmit: () -> Boolean,
    ): AttachmentDownload? = attachmentDownload(attachment, "", canSubmit)

    override fun attachmentDownload(
        attachment: ChannelAttachment,
        channelPassword: String,
        canSubmit: () -> Boolean,
    ): AttachmentDownload? {
        if (!canSubmit()) return null
        val token = generation.currentToken()
        return generation.withCurrent(token) {
            val captured = socket?.takeIf { it.isConnected && it.serverUid == attachment.serverUid } ?: return@withCurrent null
            val transport = captured.channelFiles ?: return@withCurrent null
            val channelId = attachment.channelId
            val lifetime = snapshotStore.channelLifetime(channelId) ?: return@withCurrent null
            val passwordHash = if (channelPassword.isEmpty()) "" else Ts3Crypt.hashPassword(channelPassword)
            val files =
                BoundChannelFiles(transport, channelId, passwordHash = passwordHash) {
                    generation.withCurrent(token) {
                        socket === captured && captured.isConnected && captured.serverUid == attachment.serverUid &&
                            snapshotStore.channelLifetime(channelId) == lifetime
                    } == true && canSubmit()
                }
            object : AttachmentDownload {
                override suspend fun stage(privateDirectory: Path) = files.stageDownload(attachment.remotePath, privateDirectory)

                override suspend fun stage(
                    privateDirectory: Path,
                    maxBytes: Long,
                ) = files.stageDownload(attachment.remotePath, privateDirectory, maxBytes)

                override suspend fun stageAutomatic(
                    privateDirectory: Path,
                    maxBytes: Long,
                ) = files.stageDownload(attachment.remotePath, privateDirectory, maxBytes, automatic = true)

                override fun isCurrent(): Boolean = files.isCurrent()
            }
        }
    }

    private suspend fun <T> capturedControl(
        canSubmit: () -> Boolean,
        notSent: T,
        action: (Ts3jClientSocket, () -> Boolean) -> T,
    ): T {
        val token = generation.currentToken()
        val captured = generation.withCurrent(token) { socket?.takeIf { it.isConnected } } ?: return notSent
        val valid = { generation.withCurrent(token) { socket === captured && captured.isConnected } == true && canSubmit() }
        return runInterruptible(Dispatchers.IO) { if (valid()) action(captured, valid) else notSent }
    }

    override suspend fun verifyLiveness(timeoutMs: Long): Boolean = verifyLivenessResult(timeoutMs) == LivenessProbeResult.SERVER_REPLIED

    override suspend fun verifyLivenessResult(timeoutMs: Long): LivenessProbeResult {
        require(timeoutMs > 0L) { "Liveness timeout must be positive" }
        val token = generation.currentToken()
        val current =
            generation.withCurrent(token) {
                socket?.takeIf { it.isConnected }
            } ?: return LivenessProbeResult.TRANSPORT_CLOSED
        return try {
            runInterruptible(Dispatchers.IO) { current.probeLivenessResult(timeoutMs) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logFailure("liveness probe failed", error)
            if (current.isConnected) LivenessProbeResult.UNCONFIRMED else LivenessProbeResult.TRANSPORT_CLOSED
        }
    }

    /**
     * Transport-level view of the current attempt, or null when there is no usable
     * signal.
     *
     * The ts3j socket flips its own state to disconnected on its idle watchdog
     * without delivering a listener callback or an exception, so a latched
     * transport read is the only non-blocking way to observe that failure. A null
     * means the caller must not act: either the implementation does not expose
     * transport state, or a failure or server-issued disconnect for the current
     * generation is already being reported through the listener callbacks.
     *
     * It never probes the network and never writes to the socket.
     */
    override val transportConnected: Boolean?
        get() {
            val current = socket
            val transportState =
                when {
                    current == null -> false
                    current.disconnectNotificationPending -> null
                    else -> current.isConnected
                }
            // Re-check after reading the transport state so a failure reported while
            // we were reading wins. The gate rejects stale callbacks, so an older
            // session cannot set the flag for a newer one.
            return if (failureReported) null else transportState
        }

    override fun joinChannel(
        channelId: Int,
        password: String,
    ) = joinChannelIfCurrent(channelId, password) { true }

    override fun joinChannelIfCurrent(
        channelId: Int,
        password: String,
        canSubmit: () -> Boolean,
    ) {
        require(channelId > 0) { "Invalid channel ID" }
        val token = generation.currentToken()
        val current =
            generation.withCurrent(token) {
                socket?.takeIf { it.isConnected }
            }
                ?: error("Not connected to a TeamSpeak server")
        current.joinChannel(channelId, password) { generation.isCurrent(token) && canSubmit() }
        // Only server snapshots establish where the client can be heard. A successful
        // command may race a subsequent move or precede the self-move notification.
    }

    override fun close() {
        val current =
            generation.invalidate {
                closed = true
                val previous = detachSocket()
                snapshotStore.clear()
                voiceSource = null
                listener = null
                previous
            }
        runCatching { current?.close() }
    }

    /** Called inside the generation gate. Cancellation interrupts an in-flight optional query. */
    private fun detachSocket(): Ts3jClientSocket? {
        groupRefresh?.cancel()
        groupRefresh = null
        bulkSnapshot?.cancel()
        bulkSnapshot = null
        val previous = socket
        socket = null
        return previous
    }

    private fun refreshGroupLists(
        token: Long,
        client: Ts3jClientSocket,
    ) {
        val current = { generation.withCurrent(token) { socket === client && client.isConnected && !failureReported } == true }
        val job =
            sessionWorkScope.launch(start = CoroutineStart.LAZY) {
                try {
                    runInterruptible { client.requestGroupLists(current) }
                    if (current() && (client.serverGroups.isNotEmpty() || client.channelGroups.isNotEmpty())) {
                        publishSnapshot(token, expectedSocket = client)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logFailure("optional group list refresh failed", error)
                }
            }
        val registered =
            generation.withCurrent(token) {
                if (!current()) return@withCurrent false
                groupRefresh = job
                true
            } == true
        if (registered) job.start() else job.cancel()
    }

    private fun createEventAdapter(
        client: Ts3jClientSocket,
        token: Long,
        attempt: ConnectionAttemptGate,
    ): TS3Listener =
        Ts3jEventAdapter(
            token = token,
            generation = generation,
            snapshotStore = snapshotStore,
            client = client,
            isCurrentSocket = { socket === client },
            publishSnapshot = { publishSnapshot(token, expectedSocket = client) },
            publishBulkSnapshot = { scheduleBulkSnapshot(token, client) },
            handleDisconnected = { event -> handleServerDisconnect(client, token, attempt, event) },
            onText = { event ->
                val target =
                    generation.withCurrent(token) {
                        listener.takeIf { socket === client && client.isConnected }
                    }
                target?.onTextMessage(event)
            },
            onPoke = { event ->
                val target = generation.withCurrent(token) { listener.takeIf { socket === client && client.isConnected } }
                target?.onPoke(event)
            },
            onOwnChannelMoved = { targetChannelId ->
                val target = generation.withCurrent(token) { listener.takeIf { socket === client && client.isConnected } }
                target?.onOwnChannelMoved(targetChannelId)
            },
        )

    private fun handleServerDisconnect(
        client: Ts3jClientSocket,
        token: Long,
        attempt: ConnectionAttemptGate,
        event: DisconnectedEvent,
    ) {
        val retryable = event.reasonId !in TERMINAL_DISCONNECT_REASONS
        val status =
            ConnectionStatus(
                ConnectionPhase.DISCONNECTED,
                "Server closed the connection (${event.reasonId})",
                retryable = retryable,
            )
        val outcome =
            generation.withCurrent(token) {
                if (socket !== client) return@withCurrent null
                val delivery = attempt.recordServerDisconnect(status, ServerDisconnectedDuringConnectException(event.reasonId, retryable))
                failureReported = true
                detachSocket()
                snapshotStore.clear()
                delivery to listener
            } ?: return
        runCatching { client.close() }
        val (delivery, targetListener) = outcome
        if (delivery == ConnectionAttemptGate.FailureDelivery.EMIT_NOW && targetListener != null) {
            runCatching { targetListener.onStatusChanged(status) }
            runCatching { targetListener.onSnapshotChanged(SessionSnapshot.Empty) }
        }
    }

    private fun emitServerDisconnectedStatus(
        token: Long,
        status: ConnectionStatus,
    ) {
        val targetListener =
            generation.withCurrent(token) {
                failureReported = true
                listener
            } ?: return
        runCatching { targetListener.onStatusChanged(status) }
        runCatching { targetListener.onSnapshotChanged(SessionSnapshot.Empty) }
    }

    private fun scheduleBulkSnapshot(
        token: Long,
        client: Ts3jClientSocket,
    ) {
        generation.withCurrent(token) {
            if (socket !== client || failureReported || bulkSnapshot?.isActive == true) return@withCurrent
            bulkSnapshot =
                sessionWorkScope.launch {
                    try {
                        delay(BULK_SNAPSHOT_WINDOW_MS)
                        val current =
                            generation.withCurrent(token) {
                                val usable = socket === client && !failureReported && client.isConnected
                                if (socket === client) bulkSnapshot = null
                                usable
                            } == true
                        if (current) publishSnapshot(token, expectedSocket = client)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        logFailure("bulk snapshot delivery failed", error)
                    }
                }
        }
    }

    private fun publishSnapshot(
        token: Long,
        expectedSocket: Ts3jClientSocket? = null,
    ) {
        val first =
            synchronized(snapshotDelivery) {
                val pending =
                    generation.withCurrent(token) {
                        if (expectedSocket != null && socket !== expectedSocket) return@withCurrent null
                        val connected = socket?.takeIf { it.isConnected }
                        listener to
                            snapshotStore.snapshot().copy(
                                ownClientId = connected?.clientId,
                                serverIcon = connected?.serverIcon,
                                serverUid = connected?.serverUid,
                                welcomeMessage = connected?.welcomeMessage,
                                serverGroupIcons = connected?.serverGroupIcons ?: emptyMap(),
                                channelGroupIcons = connected?.channelGroupIcons ?: emptyMap(),
                                serverGroups = connected?.serverGroups ?: emptyMap(),
                                channelGroups = connected?.channelGroups ?: emptyMap(),
                            )
                    } ?: return@synchronized null
                val target = pending.first ?: return@synchronized null
                snapshotQueue.addLast(QueuedSnapshot(token, target, pending.second))
                if (snapshotDelivering) return@synchronized null
                snapshotDelivering = true
                snapshotQueue.removeFirst()
            } ?: return
        var next: QueuedSnapshot? = first
        while (next != null) {
            val queued = next
            if (generation.isCurrent(queued.token)) {
                runCatching { queued.listener.onSnapshotChanged(queued.snapshot) }
                    .onFailure { logFailure("snapshot callback failed", it) }
            }
            next =
                synchronized(snapshotDelivery) {
                    if (snapshotQueue.isEmpty()) {
                        snapshotDelivering = false
                        null
                    } else {
                        snapshotQueue.removeFirst()
                    }
                }
        }
    }

    private fun emitStatus(
        token: Long,
        status: ConnectionStatus,
    ) {
        generation.withCurrent(token) { listener }?.let { target ->
            runCatching { target.onStatusChanged(status) }
                .onFailure { logFailure("status callback failed", it) }
        }
    }

    private fun disconnectQuietly(current: Ts3jClientSocket?) {
        current ?: return
        runCatching { current.disconnect("Replacing connection") }
        runCatching { current.close() }
    }

    private fun shouldAbortCurrentSocket(
        token: Long,
        client: Ts3jClientSocket,
    ): Boolean = generation.withCurrent(token) { socket != null && socket !== client } != false

    private fun reportConnectionFailure(
        token: Long,
        attempt: ConnectionAttemptGate,
        error: Throwable,
    ) {
        val delivery =
            generation.withCurrent(token) {
                attempt.recordFailure(error)
            }
        if (delivery == ConnectionAttemptGate.FailureDelivery.EMIT_NOW) {
            emitConnectionFailureStatus(token, error)
        }
    }

    private fun emitConnectionFailureStatus(
        token: Long,
        error: Throwable,
        expectedSocket: Ts3jClientSocket? = null,
    ) {
        // Mark and fetch inside one gate block so a replacement generation can
        // never inherit the failure report of the session it replaced.
        val targetListener =
            generation.withCurrent(token) {
                if (expectedSocket != null && socket !== expectedSocket) return@withCurrent null
                failureReported = true
                groupRefresh?.cancel()
                groupRefresh = null
                listener
            } ?: return
        targetListener.onStatusChanged(
            ConnectionStatus(
                ConnectionPhase.ERROR,
                error.conciseMessage(),
                retryable = error.isRetryableConnectionFailure(),
                category = error.connectionFailureCategory(),
            ),
        )
    }

    private fun EncodedVoiceSource.toMicrophone(
        token: Long,
        client: Ts3jClientSocket,
    ): Microphone =
        TalkspurtMicrophone(this) { error ->
            logFailure("microphone source failed", error)
            emitConnectionFailureStatus(token, error, expectedSocket = client)
        }

    private fun Throwable.conciseMessage(): String {
        var cursor: Throwable? = this
        while (cursor != null) {
            cursor.message?.takeIf(String::isNotBlank)?.let { return it.take(180) }
            cursor = cursor.cause
        }
        return this::class.java.simpleName
    }

    private fun Throwable.withNetworkDiagnostics(client: Ts3jClientSocket): Throwable {
        if (this !is TimeoutException) return this

        val sentPackets = PacketKind.entries.sumOf { client.getStatistics(it).sentPackets }
        val receivedPackets = PacketKind.entries.sumOf { client.getStatistics(it).receivedPackets }
        val detail =
            if (receivedPackets == 0) {
                "the server sent no TeamSpeak response"
            } else {
                "sent $sentPackets and received $receivedPackets UDP packets before the handshake stalled"
            }
        return IOException("TeamSpeak handshake timed out: $detail", this)
    }

    private fun logDiagnostic(message: String) {
        System.err.println("TS3_DIAG: $message")
    }

    private fun logFailure(
        stage: String,
        error: Throwable,
    ) {
        val refusalCode = (error as? Ts3jHandshakeRejectedException)?.serverErrorId?.let { "; serverErrorId=$it" }.orEmpty()
        System.err.println(
            "TS3_DIAG: $stage; types=${error.sanitizedFailureTypes()}; " +
                "retryable=${error.isRetryableConnectionFailure()}$refusalCode",
        )
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val MAX_HANDSHAKE_WIDTH_RETRIES = 2
        const val BULK_SNAPSHOT_WINDOW_MS = 16L
        const val REGULAR_CLIENT_TYPE = 0
        val TERMINAL_DISCONNECT_REASONS = setOf(4, 5)
    }
}
