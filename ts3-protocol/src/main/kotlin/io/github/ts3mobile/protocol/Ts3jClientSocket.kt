package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.command.SingleCommand
import com.github.manevolent.ts3j.command.parameter.CommandSingleParameter
import com.github.manevolent.ts3j.event.TS3Listener
import com.github.manevolent.ts3j.identity.LocalIdentity
import com.github.manevolent.ts3j.protocol.PacketKind
import com.github.manevolent.ts3j.protocol.ProtocolRole
import com.github.manevolent.ts3j.protocol.packet.PacketBody0Voice
import com.github.manevolent.ts3j.protocol.packet.PacketBody1VoiceWhisper
import com.github.manevolent.ts3j.protocol.packet.statistics.PacketStatistics
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import java.net.InetSocketAddress
import java.util.concurrent.locks.ReentrantLock

internal interface Ts3jClientSocket {
    val channelFiles: Ts3jChannelFiles? get() = null

    fun updateAvatarFlag(
        version: String,
        canSubmit: () -> Boolean,
    ): TextSendOutcome = TextSendOutcome.Unsupported

    val serverIcon: ServerImage.Icon? get() = null
    val serverUid: VirtualServerUid? get() = null
    val welcomeMessage: String? get() = null
    val serverGroupIcons: Map<Int, GroupIconRef> get() = emptyMap()
    val channelGroupIcons: Map<Int, GroupIconRef> get() = emptyMap()
    val serverGroups: Map<Int, Ts3GroupInfo> get() = emptyMap()
    val channelGroups: Map<Int, Ts3GroupInfo> get() = emptyMap()
    val handshakeRejection: Ts3jHandshakeRejectedException? get() = null

    fun requestGroupLists(canSubmit: () -> Boolean = { true }) = Unit

    fun setIdentity(identity: LocalIdentity)

    fun setNickname(nickname: String)

    fun setHWID(hwid: String)

    fun setMicrophone(microphone: Microphone?)

    fun setExceptionHandler(handler: (Throwable) -> Unit)

    fun setVoiceHandler(handler: (PacketBody0Voice) -> Unit)

    fun setWhisperHandler(handler: (PacketBody1VoiceWhisper) -> Unit)

    fun addListener(listener: TS3Listener)

    fun connect(
        address: InetSocketAddress,
        password: String?,
        timeoutMs: Long,
    )

    fun subscribeAll(canSubmit: () -> Boolean = { true })

    /**
     * Runs one bounded, read-only control round trip.
     *
     * Returns true when the server answered within [timeoutMs], including an
     * error response such as a permission refusal: any response proves the
     * session is alive. Returns false only on timeout or a transport failure.
     * The request never changes server state.
     */
    fun probeLiveness(timeoutMs: Long): Boolean

    fun probeLivenessResult(timeoutMs: Long): LivenessProbeResult =
        when {
            probeLiveness(timeoutMs) -> LivenessProbeResult.SERVER_REPLIED
            !isConnected -> LivenessProbeResult.TRANSPORT_CLOSED
            else -> LivenessProbeResult.UNCONFIRMED
        }

    val isConnected: Boolean

    /**
     * True while the transport has already accepted a server-issued disconnect for
     * this client but the matching listener notification has not been delivered
     * yet, so a poll of [isConnected] cannot mistake a kick or ban for a silent
     * transport loss. Implementations that cannot observe this report false.
     */
    val disconnectNotificationPending: Boolean
        get() = false

    val clientId: Int

    fun joinChannel(
        channelId: Int,
        password: String,
        canSubmit: () -> Boolean = { true },
    )

    fun sendTextMessage(
        target: TextTarget,
        body: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome = TextSendOutcome.Unsupported

    fun pokeClient(
        target: TextTarget.Private,
        reason: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome = TextSendOutcome.Unsupported

    fun updatePresence(
        presence: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        ControlOutcome(
            ControlStatus.UNSUPPORTED,
        )

    fun updateTalkPowerRequest(
        request: TalkPowerRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome =
        ControlOutcome(
            ControlStatus.UNSUPPORTED,
        )

    fun channelInfo(
        channelId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ChannelInfoResult =
        ChannelInfoResult(
            ControlOutcome(ControlStatus.UNSUPPORTED),
        )

    fun clientInfo(
        clientId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ClientInfoResult = ClientInfoResult(ControlOutcome(ControlStatus.UNSUPPORTED))

    fun moveClient(
        request: MoveClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome = ControlOutcome(ControlStatus.UNSUPPORTED)

    fun setClientTalker(
        request: TalkerGrantRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome = ControlOutcome(ControlStatus.UNSUPPORTED)

    fun kickClient(
        request: KickClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome = ControlOutcome(ControlStatus.UNSUPPORTED)

    fun createTemporaryChannel(
        request: CreateChannelRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): ControlOutcome = ControlOutcome(ControlStatus.UNSUPPORTED)

    fun disconnect(reason: String)

    /**
     * Leaves the current session inside [timeoutMs] and reports how far it got.
     *
     * Implementations must send the protocol leave request through the library's
     * reliable command path, never treat a UDP acknowledgement as confirmation,
     * and release the transport before the budget expires. The default reports
     * [DisconnectOutcome.UNSUPPORTED] and performs no I/O so transports without a
     * graceful leave stay source-compatible.
     */
    fun disconnectBounded(
        timeoutMs: Long,
        reason: String,
        onRequestSent: () -> Unit = {},
    ): DisconnectOutcome = DisconnectOutcome.UNSUPPORTED

    fun close()

    fun getStatistics(packetKind: PacketKind): PacketStatistics
}

internal fun interface Ts3jClientSocketFactory {
    fun create(): Ts3jClientSocket
}

internal class LocalTeamspeakClientSocketAdapter(
    private val delegate: LocalTeamspeakClientSocket = StateAwareTeamspeakClientSocket(),
    voiceTiming: VoiceTimingCollector? = null,
    private val verifyAttachmentIdentity: Boolean = false,
    channelCommandTimeoutMs: Long = CHANNEL_COMMAND_TIMEOUT_MS,
) : Ts3jClientSocket {
    private val timing =
        voiceTiming?.let { collector ->
            (delegate as? StateAwareTeamspeakClientSocket)?.let { socket ->
                Ts3jVoiceTiming(collector).also { socket.voiceTiming = it }
            }
        }
    private val microphoneBinding = Ts3jMicrophoneBinding(delegate)
    private val submissionLock = ReentrantLock(true)
    private val commandOperation: (() -> Unit) -> Unit = { block -> withOperation(block) }
    private val textCommands = Ts3jTextCommands(delegate, commandOperation, submissionLock)
    private val livenessCommands = BoundedSessionCommands(delegate, commandOperation, submissionLock)
    private val channelCommandRunner = BoundedSessionCommands(delegate, commandOperation, submissionLock)
    private val channelCommands = Ts3jChannelCommands(channelCommandRunner, { clientId }, channelCommandTimeoutMs)
    private val groupCommandRunner = BoundedSessionCommands(delegate, commandOperation, submissionLock)
    private val groupCommands =
        Ts3jGroupCommands(groupCommandRunner) {
            textCommands.isBusy || channelCommandRunner.isBusy || livenessCommands.isBusy
        }
    private val controlCommands = Ts3jControlCommands(textCommands)
    private val moderationCommands = Ts3jModerationCommands(textCommands)

    override fun updateAvatarFlag(
        version: String,
        canSubmit: () -> Boolean,
    ) = controlCommands.updateAvatarFlag(version, canSubmit)

    override val serverIcon: ServerImage.Icon? get() = (delegate as? StateAwareTeamspeakClientSocket)?.serverIcon
    override val welcomeMessage: String? get() = (delegate as? StateAwareTeamspeakClientSocket)?.welcomeMessage
    override val serverGroupIcons: Map<Int, GroupIconRef>
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.serverGroupIcons ?: emptyMap()
    override val channelGroupIcons: Map<Int, GroupIconRef>
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.channelGroupIcons ?: emptyMap()
    override val serverGroups: Map<Int, Ts3GroupInfo>
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.serverGroups ?: emptyMap()
    override val channelGroups: Map<Int, Ts3GroupInfo>
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.channelGroups ?: emptyMap()
    override val handshakeRejection: Ts3jHandshakeRejectedException?
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.handshakeRejection

    override fun requestGroupLists(canSubmit: () -> Boolean) {
        groupCommands.requestLists { isConnected && canSubmit() }
    }

    @Volatile private var queriedServerUid: VirtualServerUid? = null
    override val serverUid: VirtualServerUid? get() = (delegate as? StateAwareTeamspeakClientSocket)?.serverUid ?: queriedServerUid
    override val channelFiles: Ts3jChannelFiles? =
        (delegate as? StateAwareTeamspeakClientSocket)?.let { socket ->
            Ts3jChannelFiles(socket.channelFileReplies, { socket.remoteSocketAddress?.address }, { command, timeout, canSubmit ->
                textCommands.execute(command, timeout, canSubmit)
            }).also { socket.closeChannelFiles = it::close }
        }

    override fun updatePresence(
        presence: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = controlCommands.updatePresence(
        presence,
        timeoutMs,
        canSubmit,
    )

    override fun updateTalkPowerRequest(
        request: TalkPowerRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = controlCommands.updateTalkPowerRequest(
        request,
        timeoutMs,
        canSubmit,
    )

    override fun channelInfo(
        channelId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = controlCommands.channelInfo(
        channelId,
        timeoutMs,
        canSubmit,
    )

    override fun clientInfo(
        clientId: Int,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = controlCommands.clientInfo(
        clientId,
        timeoutMs,
        canSubmit,
    )

    override fun moveClient(
        request: MoveClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = moderationCommands.moveClient(request, timeoutMs, canSubmit)

    override fun setClientTalker(
        request: TalkerGrantRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = moderationCommands.setClientTalker(request, timeoutMs, canSubmit)

    override fun kickClient(
        request: KickClientRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = moderationCommands.kickClient(request, timeoutMs, canSubmit)

    override fun createTemporaryChannel(
        request: CreateChannelRequest,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ) = moderationCommands.createTemporaryChannel(request, timeoutMs, canSubmit)

    override fun sendTextMessage(
        target: TextTarget,
        body: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome = textCommands.send(target, body, timeoutMs, canSubmit)

    override fun pokeClient(
        target: TextTarget.Private,
        reason: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean,
    ): TextSendOutcome = textCommands.poke(target, reason, timeoutMs, canSubmit)

    override fun setIdentity(identity: LocalIdentity) {
        delegate.setIdentity(identity)
    }

    override fun setNickname(nickname: String) {
        delegate.setNickname(nickname)
    }

    override fun setHWID(hwid: String) {
        delegate.setHWID(hwid)
    }

    override fun setMicrophone(microphone: Microphone?) {
        (microphone as? TalkspurtMicrophone)?.voiceTiming = timing
        microphoneBinding.bind(microphone)
    }

    override fun setExceptionHandler(handler: (Throwable) -> Unit) {
        delegate.setExceptionHandler { error -> handler(error) }
    }

    override fun setVoiceHandler(handler: (PacketBody0Voice) -> Unit) {
        delegate.setVoiceHandler { packet ->
            if (packet.codecData?.isNotEmpty() == true) timing?.received(packet)
            handler(packet)
        }
    }

    override fun setWhisperHandler(handler: (PacketBody1VoiceWhisper) -> Unit) {
        delegate.setWhisperHandler { packet ->
            if (packet.codecData?.isNotEmpty() == true) timing?.received(packet)
            handler(packet)
        }
    }

    override fun addListener(listener: TS3Listener) {
        delegate.addListener(listener)
    }

    override fun connect(
        address: InetSocketAddress,
        password: String?,
        timeoutMs: Long,
    ) {
        withOperation { delegate.connect(address, password, timeoutMs) }
        if (verifyAttachmentIdentity && serverUid == null) {
            queriedServerUid = controlCommands.virtualServerUid(clientId) { isConnected }
        }
    }

    override fun subscribeAll(canSubmit: () -> Boolean) = channelCommands.subscribeAll { isConnected && canSubmit() }

    override fun probeLiveness(timeoutMs: Long): Boolean = probeLivenessResult(timeoutMs) == LivenessProbeResult.SERVER_REPLIED

    override fun probeLivenessResult(timeoutMs: Long): LivenessProbeResult {
        val command = SingleCommand("clientinfo", ProtocolRole.CLIENT, CommandSingleParameter("clid", clientId.toString()))
        val outcome =
            livenessCommands.execute(
                command,
                timeoutMs,
                canSubmit = { isConnected },
                waitForWorker = true,
                submitWithinMs = PROBE_ADMISSION_MS,
            )
        return when {
            !isConnected -> LivenessProbeResult.TRANSPORT_CLOSED
            outcome == TextSendOutcome.Accepted || outcome is TextSendOutcome.Rejected -> LivenessProbeResult.SERVER_REPLIED
            outcome is TextSendOutcome.NotSent -> LivenessProbeResult.NOT_SUBMITTED
            else -> LivenessProbeResult.UNCONFIRMED
        }
    }

    override val isConnected: Boolean
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.transportConnected ?: delegate.isConnected

    override val disconnectNotificationPending: Boolean
        get() = (delegate as? StateAwareTeamspeakClientSocket)?.isDisconnectNotificationPending ?: false

    override val clientId: Int
        get() = delegate.clientId

    override fun joinChannel(
        channelId: Int,
        password: String,
        canSubmit: () -> Boolean,
    ) = channelCommands.join(channelId, password) { isConnected && canSubmit() }

    override fun disconnect(reason: String) {
        delegate.disconnect(reason)
    }

    override fun disconnectBounded(
        timeoutMs: Long,
        reason: String,
        onRequestSent: () -> Unit,
    ): DisconnectOutcome {
        val target =
            delegate as? StateAwareTeamspeakClientSocket
                ?: return DisconnectOutcome.UNSUPPORTED
        return BOUNDED_DISCONNECT.run(target, reason, timeoutMs, onRequestSent)
    }

    override fun close() {
        microphoneBinding.close()
        delegate.close()
    }

    override fun getStatistics(packetKind: PacketKind): PacketStatistics = delegate.getStatistics(packetKind)

    private fun <T> withOperation(block: () -> T): T {
        val target = delegate as? StateAwareTeamspeakClientSocket
        return if (target == null) block() else target.withOperation(block)
    }

    private companion object {
        val BOUNDED_DISCONNECT = BoundedClientDisconnect()
        const val CHANNEL_COMMAND_TIMEOUT_MS = 4_000L
        const val PROBE_ADMISSION_MS = 500L
    }
}
