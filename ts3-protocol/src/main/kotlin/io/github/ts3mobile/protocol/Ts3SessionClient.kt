package io.github.ts3mobile.protocol

interface Ts3SessionListener {
    fun onStatusChanged(status: ConnectionStatus)

    fun onSnapshotChanged(snapshot: SessionSnapshot)

    fun onVoiceFrame(frame: VoiceFrame)

    fun onTextMessage(event: Ts3TextEvent) = Unit

    fun onPoke(event: Ts3PokeEvent) = Unit
}

interface Ts3SessionClient : AutoCloseable {
    val transportConnected: Boolean?
        get() = null

    fun connect(
        config: ServerConfig,
        identityMaterial: String,
        listener: Ts3SessionListener,
    )

    fun setVoiceSource(source: EncodedVoiceSource?)

    fun joinChannel(
        channelId: Int,
        password: String = "",
    )

    fun joinChannelIfCurrent(
        channelId: Int,
        password: String = "",
        isCurrent: () -> Boolean,
    ) {
        if (!isCurrent()) throw ChannelMoveNotSubmittedException()
        joinChannel(channelId, password)
    }

    fun disconnect(reason: String = "")

    suspend fun disconnectBounded(
        timeoutMs: Long,
        reason: String = "",
        onRequestSent: () -> Unit = {},
    ): DisconnectOutcome = DisconnectOutcome.UNSUPPORTED

    suspend fun verifyLiveness(timeoutMs: Long): Boolean = transportConnected != false

    suspend fun sendTextMessage(
        target: TextTarget,
        body: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean = { true },
    ): TextSendOutcome = TextSendOutcome.Unsupported

    suspend fun pokeClient(
        target: TextTarget.Private,
        reason: String,
        timeoutMs: Long,
        canSubmit: () -> Boolean = { true },
    ): TextSendOutcome = TextSendOutcome.Unsupported

    suspend fun updatePresence(
        desired: OwnPresence,
        timeoutMs: Long,
        canSubmit: () -> Boolean = { true },
    ): ControlOutcome = ControlOutcome(ControlStatus.UNSUPPORTED)

    fun channelFiles(channelId: Int): ChannelFiles? = null

    fun serverImages(): ServerImages? = null

    fun attachmentDownload(
        attachment: ChannelAttachment,
        isCurrent: () -> Boolean = { true },
    ): AttachmentDownload? = null

    override fun close()
}
