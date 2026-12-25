package io.github.ts3mobile.app.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.bookmarks.BookmarkChannelSelection
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.bookmarks.bookmarkContext
import io.github.ts3mobile.app.chat.ChatConversationKey
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.chat.PokeRecipient
import io.github.ts3mobile.app.chat.SessionChatController
import io.github.ts3mobile.app.history.SuccessServerHistoryStore
import io.github.ts3mobile.app.history.successServerHistoryStore
import io.github.ts3mobile.app.identity.IdentityRepository
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.MicrophonePreferenceController
import io.github.ts3mobile.app.settings.MicrophonePreferenceField
import io.github.ts3mobile.app.settings.MicrophonePreferenceState
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import io.github.ts3mobile.app.settings.microphonePreferenceStore
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.audio.opus.AudioDeviceRouter
import io.github.ts3mobile.audio.opus.AudioRoutingState
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import io.github.ts3mobile.audio.opus.OpusAudioPlayer
import io.github.ts3mobile.audio.opus.OpusMicrophoneCapture
import io.github.ts3mobile.audio.opus.PlaybackStatus
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3jSessionClient
import io.github.ts3mobile.protocol.VoiceFrame
import io.github.ts3mobile.protocol.VoiceTimingCollector
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinator state/generation must be current before waking reconnect waiters via
 * [publishAvailable]. Reordering these steps lets a first 521 read a stale/null generation.
 */
internal fun applyDefaultNetworkUpdate(
    network: DefaultNetworkState,
    currentAvailable: Boolean,
    onCoordinatorChanged: (DefaultNetworkState) -> Unit,
    onDiagnostic: (DiagnosticEventKind, Long) -> Unit,
    publishAvailable: (Boolean) -> Unit,
) {
    val nextAvailable =
        when {
            network.isBlocked -> false
            network.isPending -> currentAvailable
            else -> network.isAvailable
        }
    val kind =
        when {
            network.isBlocked -> DiagnosticEventKind.NETWORK_BLOCKED
            network.isPending -> DiagnosticEventKind.NETWORK_PENDING
            !network.isAvailable -> DiagnosticEventKind.NETWORK_UNAVAILABLE
            else -> DiagnosticEventKind.NETWORK_CHANGED
        }
    onCoordinatorChanged(network)
    onDiagnostic(kind, network.generation)
    publishAvailable(nextAvailable)
}

internal class TeamSpeakService : Service(), ConnectionCoordinatorHost {
    override val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val sessionMutex = Mutex()
    override val reconnectPolicy = ReconnectPolicy(jitterRatio = RECONNECT_JITTER_RATIO)
    override val diagnosticsRecorder = DiagnosticsRecorder()
    override val sessionGeneration = SessionGeneration()
    override val mutableState = MutableStateFlow(TeamSpeakServiceState())
    override val networkAvailable = MutableStateFlow(false)

    @Volatile private var appVisible = false
    private val state = mutableState.asStateFlow()
    private val binder = SessionBinder()
    private lateinit var chatController: SessionChatController
    private lateinit var sessionControls: SessionControlsController
    private lateinit var channelActions: SessionChannelActions
    private lateinit var moderationActions: SessionModerationActions
    private lateinit var connectionCoordinator: ConnectionCoordinator

    private lateinit var identities: IdentityRepository
    private lateinit var audioPlayer: OpusAudioPlayer
    private lateinit var participantAudio: SessionParticipantAudio
    private lateinit var audioFeedback: SessionAudioFeedbackCoordinator
    private val captureRoutes = CaptureRouteTracker()
    private val voiceTiming = VoiceTimingCollector()
    private val floatingPttSpeakers = FloatingPttSpeakerActivity(SystemClock::elapsedRealtime)
    private val sessionSpeakers =
        SessionSpeakerActivity(serviceScope, SystemClock::elapsedRealtime) { speakers ->
            if (!destroyed) {
                mutableState.update { current ->
                    if (current.activeSpeakerIds == speakers) current else current.copy(activeSpeakerIds = speakers)
                }
            }
        }

    @Volatile private var destroyed = false
    private lateinit var microphoneController: MicrophoneController
    private var connectedPtt: ConnectedPttPreparation? = null
    private lateinit var microphonePreferences: MicrophonePreferenceController
    private val microphoneTrialDelegate =
        lazy {
            val scope = CoroutineScope(serviceScope.coroutineContext + Dispatchers.Main.immediate)
            val trial =
                MicrophoneTrial(scope, Dispatchers.IO) {
                    val capture = OpusMicrophoneCapture.localMeter(applicationContext)
                    capture.setInputRoute(audioRouter.preferredInputDevice(), audioRouter.isBluetoothCallActive())
                    LocalMicrophoneTrialSource(capture)
                }
            LocalMicrophoneTrial(scope, state, trial, microphoneController::isInputReleasedForTrial) {
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        }
    private val microphoneTrial by microphoneTrialDelegate
    private var pendingModeRequestId = 0L
    private lateinit var audioRouter: AudioDeviceRouter
    private lateinit var audioDeviceReadout: AudioDeviceReadout
    private lateinit var historyStore: SuccessServerHistoryStore

    @Volatile private var audioDiagnostics: ServiceAudioDiagnostics? = null
    private val audioDiagnosticsAttachment by lazy {
        AudioDiagnosticsAttachment(
            (application as Ts3MobileApplication).audioDiagnostics,
            Dispatchers.Main.immediate,
            { destroyed },
        ) { repository ->
            audioDiagnostics =
                ServiceAudioDiagnostics(repository, serviceScope, mutableState, networkMonitor.state, audioPlayer) {
                    voiceTiming.takeWindow(microphoneController.takeCaptureOverflow())
                }
        }
    }
    private lateinit var sessionDiagnostics: SessionDiagnostics
    private lateinit var backgroundRuntime: BackgroundRuntimeController
    private lateinit var notifications: SessionNotifications
    private lateinit var pokeAlerts: PokeAlertObserver
    private val chatNotificationRegistry = ChatNotificationRegistry(SystemClock::elapsedRealtime)
    private lateinit var privateMessageAlerts: PrivateMessageAlertObserver
    private lateinit var networkMonitor: DefaultNetworkMonitor

    /** Re-checks request ownership on the main thread before teardown side effects. */
    private val mainHandler = Handler(Looper.getMainLooper())
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        val app = application as Ts3MobileApplication
        sessionDiagnostics = SessionDiagnostics(applicationContext, serviceScope, app.sessionDiagnosticWriter)
        sessionDiagnostics.start(state)
        historyStore = successServerHistoryStore(applicationContext)
        notifications =
            SessionNotifications(this) { types ->
                sessionDiagnostics.record(DiagnosticEventKind.FOREGROUND_TYPES, types.toLong())
            }
        identities = app.identities
        chatController = SessionChatController(serviceScope, history = app.chatHistory)
        sessionControls =
            SessionControlsController(serviceScope, mutableState) {
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
        channelActions = SessionChannelActions(state)
        moderationActions = SessionModerationActions(state)
        val playbackStatus =
            PlaybackStatusController(
                mutableState,
                { sessionDiagnostics.record(DiagnosticEventKind.PLAYBACK_FAILED) },
                ::updateNotification,
            )
        audioPlayer =
            OpusAudioPlayer(
                applicationContext,
                { microphoneController.invalidateRouting() },
                { status ->
                    audioRouter.setPlaybackActive(status == PlaybackStatus.PLAYING)
                    playbackStatus.update(status)
                },
                { audioRouter.onBluetoothRouteLost() },
                { audioRouter.prepareForPlayback(audioPlayer::beginBluetoothCallRecovery) },
            )
        participantAudio = SessionParticipantAudio(app.participantAudioPreferences, audioPlayer, mutableState)
        audioFeedback =
            SessionAudioFeedbackCoordinator(applicationContext, app.soundCuePreferences, app.hapticFeedback) {
                if (!destroyed) audioRouter.onBluetoothRouteLost()
            }
        microphoneController =
            MicrophoneController(
                context = applicationContext,
                scope = serviceScope,
                state = mutableState,
                diagnosticsRecorder = diagnosticsRecorder,
                refreshDiagnostics = ::refreshDiagnostics,
                updateForegroundType = ::updateForegroundType,
                updateNotification = ::updateNotification,
                conciseMessage = { conciseMessage(it) },
                recordEvent = { sessionDiagnostics.record(it) },
                trialInputReleased = { microphoneTrial.isInputReleased },
            )
        connectedPtt =
            ConnectedPttPreparation(
                microphone = microphoneController,
                sessionActive = { !sessionGeneration.isDisconnectRequested },
                speakers = floatingPttSpeakers,
                foregroundMicActive = notifications::hasMicrophoneForegroundType,
                onEvent = { reason -> recordDiagnostic(DiagnosticEventKind.FLOATING_PTT_EVENT, reason.code) },
                onTogglePlaybackMute = {
                    val toggle = {
                        if (!destroyed && !sessionGeneration.isDisconnectRequested && !audioRouter.state.safetyMuted) {
                            setPlaybackMuted(!state.value.playbackMuted)
                        }
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) toggle() else mainHandler.post(toggle)
                },
            ) { ready ->
                notifications.setPttPrepared(state.value, ready) { microphoneController.floatingPttInputReleased }
            }
        audioDeviceReadout = AudioDeviceReadout(applicationContext, serviceScope, mutableState, audioPlayer)
        microphonePreferences =
            MicrophonePreferenceController(serviceScope, microphonePreferenceStore(applicationContext)) { settings ->
                // Queue every application, including UI edits, in the controller's
                // publication order so an IO load cannot overtake a newer UI edit.
                mainHandler.post {
                    if (!destroyed) {
                        microphoneController.setSettings(settings)
                        if (microphoneTrialDelegate.isInitialized()) microphoneTrial.reconfigure(settings)
                    }
                }
            }
        audioRouter =
            AudioDeviceRouter(
                context = applicationContext,
                onRoutingChanged = ::onAudioRoutingChanged,
                hasProtectedPlayback = { audioPlayer.hasProtectedOutput() || audioFeedback.hasProtectedOutput() },
                protectedPlayback = { audioPlayer.protectedOutput() },
            )
        participantAudio.start(serviceScope)
        audioFeedback.start(serviceScope, state)
        microphoneTrial.watchSession()
        connectionCoordinator =
            ConnectionCoordinator(
                this, clockMs = SystemClock::elapsedRealtime, chat = chatController, identityGate = identities.gate,
                sessionFactory = { Ts3jSessionClient(voiceTiming, resources.getBoolean(R.bool.channel_files_probe_enabled)) },
            )
        networkMonitor =
            DefaultNetworkMonitor(applicationContext) { network ->
                applyDefaultNetworkUpdate(
                    network = network,
                    currentAvailable = networkAvailable.value,
                    onCoordinatorChanged = connectionCoordinator::onNetworkChanged,
                    onDiagnostic = { kind, code -> sessionDiagnostics.record(kind, code) },
                    publishAvailable = { networkAvailable.value = it },
                )
            }
        networkMonitor.start()
        backgroundRuntime =
            BackgroundRuntimeController(
                applicationContext,
                serviceScope,
                mutableState,
                networkAvailable,
                networkMonitor.state,
                sessionGeneration,
                { kind, code -> sessionDiagnostics.record(kind, code) },
            )
        backgroundRuntime.start()
        audioDiagnosticsAttachment.start(serviceScope)
        val playbackPreferences = app.playbackPreferences
        serviceScope.launch {
            playbackPreferences.state.mapNotNull { it.profile }.distinctUntilChanged().collect { profile ->
                sessionMutex.withLock {
                    if (!destroyed && playbackPreferences.state.value.profile == profile) audioPlayer.setReceiveDelayProfile(profile)
                }
            }
        }
        val pokeNotifications = PokeNotifications(applicationContext)
        pokeAlerts =
            PokeAlertObserver(
                serviceScope,
                chatController.state,
                onPoke = { appVisible -> audioFeedback.onPokeReceived(appVisible, state, pokeNotifications) },
                clearAlert = pokeNotifications::clear,
            )
        val privateMessageNotifications = PrivateMessageNotifications(applicationContext)
        privateMessageAlerts =
            PrivateMessageAlertObserver(
                serviceScope, chatController.state, chatNotificationRegistry,
                privateMessageNotifications::show, privateMessageNotifications::clear,
            )
        runCatching { audioRouter.watchDevices() }.onFailure { error ->
            System.err.println("TS3_AUDIO: unable to list devices: ${error.sanitizedFailureTypes()}")
        }
        app.quickTile.attachToggleHandler(::togglePlaybackFromTile)
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.appLocale.language.collect { refreshLocale() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshLocale()
    }

    private fun refreshLocale() {
        if (destroyed) return
        notifications.update { state.value }
        requestQuickTileRefresh()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CONNECT -> {
                val config = intent.toServerConfig()
                if (config == null) {
                    rejectConnectionStart(R.string.status_disconnected, startId)
                    return START_NOT_STICKY
                }
                val fromInvite = intent.getBooleanExtra(EXTRA_FROM_INVITE, false)
                val requireIdle = fromInvite || intent.getBooleanExtra(EXTRA_REQUIRE_IDLE, false)
                val identityProfileId = intent.getStringExtra(EXTRA_IDENTITY_PROFILE_ID)?.takeIf { it.isNotBlank() }
                if (requireIdle && !mutableState.value.status.phase.allowsOfflineActions) {
                    rejectConnectionStart(R.string.status_disconnected, startId)
                    return START_NOT_STICKY
                }
                if (!microphoneTrial.stop()) {
                    rejectConnectionStart(R.string.microphone_trial_failed, startId)
                    mutableState.update { it.copy(statusMessage = UserMessage.MicrophoneTrialReleaseFailed) }
                    return START_NOT_STICKY
                }
                sessionDiagnostics.record(DiagnosticEventKind.CONNECT_REQUESTED)
                if (connectionCoordinator.beginConnection(config, rememberEndpoint = !fromInvite, identityProfileId = identityProfileId)) {
                    notifications.startConnecting(config.host)
                } else {
                    // A bound Service survives stopSelfResult; satisfy the promotion deadline
                    // with a truthful maintenance notification, then remove it immediately.
                    rejectConnectionStart(R.string.status_identity_maintenance, startId)
                    mutableState.update { it.copy(statusMessage = UserMessage.IdentityMaintenance) }
                }
            }

            ACTION_DISCONNECT -> {
                microphoneTrial.stop()
                sessionDiagnostics.record(DiagnosticEventKind.USER_DISCONNECT)
                connectionCoordinator.requestDisconnect()
                backgroundRuntime.releaseForDisconnect()
            }
            ACTION_MUTE_MICROPHONE -> {
                microphoneController.setMode(MicrophoneMode.OFF)
                if (state.value.status.phase.allowsOfflineActions) stopSelfResult(startId)
            }
            ACTION_SET_PLAYBACK_MUTED -> {
                applyPlaybackShortcut(intent.data?.schemeSpecificPart)
                if (state.value.status.phase.allowsOfflineActions) stopSelfResult(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun rejectConnectionStart(
        message: Int,
        startId: Int,
    ) {
        if (notifications.rejectStart(message)) stopSelfResult(startId)
    }

    /**
     * The task was removed from the recents list.
     *
     * Only the fixed category is recorded here; the journal append is in-memory and
     * the exit request is registered synchronously, so neither disk nor network
     * blocks the main thread. The bounded exit itself runs on IO.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        connectedPtt?.disarm(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
        sessionDiagnostics.record(DiagnosticEventKind.TASK_REMOVED)
        connectionCoordinator.requestExit(ExitTrigger.TASK_REMOVED)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runIsolatedTeardown("connected PTT disarm") {
            connectedPtt?.disarm(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
        }
        destroyed = true
        notifications.suspendUpdates()
        // A queued exit teardown must not touch a destroyed service.
        mainHandler.removeCallbacksAndMessages(null)
        // Destruction's asynchronous capture release outlives coordinator.close(). Keep
        // process ownership until the final Android audio/notification cleanup completes.
        val teardownOwner = identities.gate.beginConnection()
        runIsolatedTeardown("audio feedback") { audioFeedback.close() }
        runIsolatedTeardown("audio player") { audioPlayer.close() }
        runIsolatedTeardown("connection coordinator") { connectionCoordinator.close() }
        runIsolatedTeardown("background runtime") { backgroundRuntime.close() }
        runIsolatedTeardown("audio diagnostics") { audioDiagnostics?.close() }
        runIsolatedTeardown("audio device readout") { audioDeviceReadout.close() }
        // A pending installation is bound to this service: waiters must fail instead of hanging.
        runIsolatedTeardown("audio diagnostics attachment") { audioDiagnosticsAttachment.failIfPending() }
        runIsolatedTeardown("network monitor") { networkMonitor.close() }
        runIsolatedTeardown("session diagnostics") { sessionDiagnostics.close() }
        runIsolatedTeardown("session controls") { sessionControls.close() }
        runIsolatedTeardown("channel actions") { channelActions.close() }
        runIsolatedTeardown("moderation actions") { moderationActions.close() }
        runIsolatedTeardown("quick tile") { clearQuickTile() }
        runIsolatedTeardown("quick tile refresh") { requestQuickTileRefresh() }
        runIsolatedTeardown("poke alerts") { pokeAlerts.close() }
        runIsolatedTeardown("private message alerts") { privateMessageAlerts.close() }
        runIsolatedTeardown("microphone preferences") { microphonePreferences.close() }
        runIsolatedTeardown("microphone trial") { microphoneTrial.stop() }
        val finalCleanupPosted = AtomicBoolean(false)
        val postFinalCleanup = {
            if (finalCleanupPosted.compareAndSet(false, true)) {
                runIsolatedTeardown("final cleanup post") {
                    mainHandler.post {
                        runIsolatedTeardown("audio router") { audioRouter.close() }
                        runIsolatedTeardown("notifications") { notifications.stop() }
                        runIsolatedTeardown("identity lease") { teardownOwner?.let(identities.gate::finishConnection) }
                    }
                }
            }
        }
        val closeAudioPlayer = {
            val started =
                runIsolatedTeardown("audio player release") {
                    audioPlayer.closeAfterRelease { postFinalCleanup() }
                }
            if (!started) postFinalCleanup()
        }
        val microphoneReleaseStarted =
            runIsolatedTeardown("microphone release") {
                microphoneController.closeAfterRelease { closeAudioPlayer() }
            }
        if (!microphoneReleaseStarted) closeAudioPlayer()
        sessionSpeakers.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun conciseMessage(error: Throwable): String {
        var cursor: Throwable? = error
        while (cursor != null) {
            cursor.message?.takeIf(String::isNotBlank)?.let { return it.take(180) }
            cursor = cursor.cause
        }
        return error::class.java.simpleName
    }

    override fun refreshDiagnostics() {
        val snapshot = diagnosticsRecorder.snapshot()
        mutableState.update { current -> current.copy(diagnostics = snapshot) }
    }

    override fun refreshDiagnosticsOnTick() {
        if (appVisible) refreshDiagnostics()
    }

    override fun updateNotification() {
        if (destroyed) return
        notifications.update { state.value }
        syncQuickTile()
    }

    private fun syncQuickTile(disconnecting: Boolean = false) {
        val changed =
            synchronized(this) {
                if (destroyed) return
                val current = state.value
                val connected = !disconnecting && current.status.phase == ConnectionPhase.CONNECTED
                (application as Ts3MobileApplication).quickTile.update(current.quickTileSnapshot(connected))
            }
        if (changed) requestQuickTileRefresh()
    }

    @Synchronized
    private fun clearQuickTile() {
        (application as Ts3MobileApplication).quickTile.clear()
    }

    private fun togglePlaybackFromTile(): Boolean {
        // TileService dispatches clicks on the main thread. A deferred toggle cannot report its outcome.
        if (Looper.myLooper() != Looper.getMainLooper() || destroyed) return false
        val current = state.value
        if (current.status.phase != ConnectionPhase.CONNECTED || sessionGeneration.isDisconnectRequested || audioRouter.state.safetyMuted) {
            return false
        }
        setPlaybackMuted(!current.playbackMuted)
        return state.value.playbackMuted != current.playbackMuted
    }

    private fun requestQuickTileRefresh() {
        try {
            TileService.requestListeningState(this, ComponentName(this, Ts3QuickTileService::class.java))
        } catch (_: Exception) {
            // Tile may not be added or system service may reject refresh during teardown.
        }
    }

    private fun updateForegroundType(includeMicrophone: Boolean) {
        if (!destroyed) notifications.updateType({ mutableState.value }, includeMicrophone)
    }

    override fun onConnectionSucceeded(
        config: ServerConfig,
        rememberEndpoint: Boolean,
    ) {
        sessionDiagnostics.record(DiagnosticEventKind.CONNECTED)
        if (!rememberEndpoint) return
        serviceScope.launch {
            try {
                historyStore.recordSuccess(config.host, config.port)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                sessionDiagnostics.record(DiagnosticEventKind.HISTORY_WRITE_FAILED)
            }
        }
    }

    override fun onConnectionAttempt(reconnecting: Boolean) {
        sessionDiagnostics.record(
            if (reconnecting) DiagnosticEventKind.RECONNECT_ATTEMPT else DiagnosticEventKind.CONNECTION_ATTEMPT,
        )
    }

    override fun onManualConnectionStarted() = backgroundRuntime.startManualSession()

    override fun onConnectionFailure(status: ConnectionStatus) = sessionDiagnostics.recordFailure(status)

    override fun onTransportDisconnected() = sessionDiagnostics.record(DiagnosticEventKind.TRANSPORT_DISCONNECTED)

    override fun onWatchExecutionGap(gapSeconds: Long) = sessionDiagnostics.record(DiagnosticEventKind.WATCH_EXECUTION_GAP, gapSeconds)

    override fun beginParticipantAudioSession(replaceState: (Map<String, ParticipantAudioSettings>) -> Unit) =
        participantAudio.beginSession(replaceState)

    override fun resetParticipantGains() {
        sessionSpeakers.clear()
        participantAudio.controller.clearPlayerGains()
    }

    override fun resetMicrophoneForConnection() {
        microphoneController.resetForConnection()
    }

    override suspend fun stopMicrophoneCapture() {
        val trialReleased = microphoneTrial.stopAndAwait()
        microphoneController.stopSerialized()
        check(trialReleased) { "Local microphone test failed to release input" }
    }

    override suspend fun createIdentity(): String = identities.getOrCreateForConnection()

    override suspend fun createIdentity(identityProfileId: String?): String =
        if (identityProfileId.isNullOrBlank()) {
            identities.getOrCreateForConnection()
        } else {
            (application as Ts3MobileApplication).identityProfiles.readMaterialForConnection(identityProfileId)
        }

    override fun startAudioRouting() = audioRouter.start()

    override fun stopAudioRouting() {
        audioFeedback.cancelAll()
        audioRouter.stop()
    }

    override fun applySelectedPlaybackMuted() = applyPlaybackMute(mutableState.value.playbackMuted)

    override suspend fun startPlayback() {
        val preferences = (application as Ts3MobileApplication).playbackPreferences
        val selection =
            try {
                preferences.readSelection()
            } catch (_: java.io.IOException) {
                System.err.println("TS3_AUDIO: playback settings unavailable; using default selection")
                preferences.defaultSelection
            }
        if (destroyed) return
        audioPlayer.start(selection.profile, selection.comparison)
        if (!destroyed) audioDiagnostics?.sampleNow()
    }

    override fun stopPlayback() {
        sessionSpeakers.clear()
        audioPlayer.stop()
        check(audioPlayer.isReleased) { "Playback output has not been released" }
    }

    override fun clearPlaybackMuted() = applyPlaybackMute(false)

    override fun attachMicrophoneTo(session: Ts3SessionClient) {
        sessionControls.attach(session)
        channelActions.attach(session)
        moderationActions.attach(session)
        microphoneController.attachTo(session)
    }

    override fun stopMicrophoneImmediately() {
        microphoneController.stopImmediately()
    }

    override fun invalidateFloatingPtt() {
        val preparation = connectedPtt ?: return
        val movedByServer = mutableState.value.microphonePausedByServerMove
        microphoneController.disarmFloatingPtt()
        mainHandler.post {
            if (!destroyed && preparation.isActive) {
                preparation.disarm(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED)
                if (movedByServer) {
                    val localized = wrapAppLocaleContext(this)
                    Toast.makeText(localized, localized.getString(R.string.ptt_closed_channel_changed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun reconcileMicrophone() {
        microphoneController.reconcile()
    }

    override fun applyParticipantAudioSettings(snapshot: SessionSnapshot) {
        val currentChannelId = snapshot.currentChannelId
        if (currentChannelId == null) {
            sessionSpeakers.clear()
        } else {
            sessionSpeakers.retainOnly(
                snapshot.participants.asSequence().filter { it.channelId == currentChannelId }.map { it.id }.toSet(),
            )
        }
        participantAudio.controller.applySnapshot(snapshot)
    }

    override fun submitVoiceFrame(frame: VoiceFrame) {
        audioPlayer.submit(frame)
        floatingPttSpeakers.record(frame)
        sessionSpeakers.record(frame)
    }

    override fun removeForegroundNotification() {
        syncQuickTile(disconnecting = true)
        backgroundRuntime.releaseForDisconnect()
        notifications.stop()
    }

    override fun recordDiagnostic(
        kind: DiagnosticEventKind,
        code: Long,
    ) {
        sessionDiagnostics.record(kind, code)
    }

    /**
     * The exit asked to remove the notification and stop the service.
     *
     * The exit token is re-checked here, on the main thread, in the same action
     * that performs both side effects: a connect the main thread already processed
     * (or a later exit) owns the service now, and an older exit whose teardown was
     * still queued must not stop it. The newest start id is used, so a
     * notification action that arrived in between keeps the service alive.
     */
    override fun finishExitOnMainThread(exitToken: Long) {
        mainHandler.post {
            if (!connectionCoordinator.isLatestExit(exitToken)) return@post
            removeForegroundNotification()
            stopSelfResult(latestStartId)
        }
    }

    override fun finishTerminalOnMainThread(epoch: Long) {
        mainHandler.post {
            if (!sessionGeneration.isActive(epoch)) return@post
            removeForegroundNotification()
            stopSelfResult(latestStartId)
        }
    }

    /**
     * The bounded clone-limit recovery gave up. The epoch is re-checked on the main
     * thread; the service keeps running so the explanation stays readable and the
     * user can retry manually, and only the foreground notification is removed.
     */
    override fun removeForegroundNotificationOnMainThread(epoch: Long) {
        mainHandler.post {
            if (!sessionGeneration.isActive(epoch)) return@post
            removeForegroundNotification()
        }
    }

    override fun requestStopSelf() {
        stopSelf()
    }

    private fun setParticipantMuted(
        key: String,
        muted: Boolean,
    ) {
        participantAudio.controller.setMuted(key, muted)
    }

    private fun setParticipantVolume(
        key: String,
        volumePercent: Int,
    ) {
        participantAudio.controller.setVolume(key, volumePercent)
    }

    private fun onAudioRoutingChanged(routing: AudioRoutingState) {
        if (destroyed) return
        val output = audioRouter.preferredOutputDevice()
        audioFeedback.updateRouting(routing, output)
        if (routing.safetyMuted) {
            applyPlaybackMute(true)
            mutableState.update { it.copy(playbackMuted = true) }
        }
        audioPlayer.updateRouting(routing, output)
        val input = audioRouter.preferredInputDevice()
        captureRoutes.update(routing.selectedRouteId, input?.id)?.let { change ->
            val call = routing.selectedRoute.bluetoothCall
            val bluetoothMedia = output?.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || routing.selectedRoute.leAudio
            microphoneController.setInputRoute(input, call, bluetoothMedia)
            if (!change.inputChanged && call == mutableState.value.audioRouting.selectedRoute.bluetoothCall) {
                microphoneController.invalidateRouting()
            }
            mainHandler.post { if (!destroyed) microphoneTrial.inputChanged() }
        }
        mutableState.update { it.copy(audioRouting = routing) }
        updateNotification()
    }

    private fun setPlaybackMuted(muted: Boolean) {
        if (muted) return publishPlaybackMute(true)
        val routing = state.value.audioRouting
        // Shortcuts can resume an ordinary mute, but cannot acknowledge a safety mute.
        if (!routing.safetyMuted) audioRouter.resumePlayback(routing) { publishPlaybackMute(false) }
    }

    private fun publishPlaybackMute(muted: Boolean) {
        val effectiveMute = muted || audioRouter.state.safetyMuted
        applyPlaybackMute(effectiveMute)
        mutableState.update { it.copy(playbackMuted = effectiveMute) }
        updateNotification()
    }

    private fun applyPlaybackMute(muted: Boolean) {
        audioFeedback.setPlaybackMuted(muted)
        audioPlayer.setMuted(muted)
    }

    private fun applyPlaybackShortcut(id: String?) {
        if (!destroyed && !sessionGeneration.isDisconnectRequested) {
            notifications.consumePlaybackAction(id, state.value, audioRouter.state.safetyMuted)?.let { setPlaybackMuted(it) }
        }
    }

    private fun Intent.toServerConfig(): ServerConfig? {
        val host = getStringExtra(EXTRA_HOST) ?: return null
        val nickname = getStringExtra(EXTRA_NICKNAME) ?: return null
        return ServerConfig(
            host = host,
            port = getIntExtra(EXTRA_PORT, 9987),
            nickname = nickname,
            password = getStringExtra(EXTRA_PASSWORD).orEmpty(),
            defaultChannelId = getIntExtra(EXTRA_DEFAULT_CHANNEL, 0).takeIf { it > 0 },
            channelPassword = getStringExtra(EXTRA_CHANNEL_PASSWORD).orEmpty(),
        )
    }

    inner class SessionBinder : Binder() {
        internal val connectedPttPreparation: ConnectedPttPreparation? get() = connectedPtt
        internal val notificationChannelId: String get() = notifications.channelId

        fun validateBookmarkSelection(
            entry: ServerBookmark,
            selection: BookmarkChannelSelection,
        ): Boolean = state.value.bookmarkContext()?.accepts(entry, selection) == true

        val microphonePreferenceState: StateFlow<MicrophonePreferenceState> get() = microphonePreferences.state
        val microphoneLevels get() = microphoneController.levels
        val chatState: StateFlow<ChatState> get() = chatController.state

        fun submitChannelText() = chatController.submitChannel()

        fun submitText() = chatController.submit()

        fun poke(
            recipient: PokeRecipient,
            reason: String,
        ) = chatController.poke(recipient, reason)

        fun dismissPoke(id: Long) = chatController.dismissPoke(id)

        fun openPrivateChat(clientId: Int) = chatController.openPrivate(clientId)

        fun selectChat(key: ChatConversationKey) = chatController.select(key)

        fun closeChat(key: ChatConversationKey) = chatController.closeConversation(key)

        fun updateChatDraft(body: String) = chatController.updateDraft(body)

        fun markChatVisibleThrough(sequence: Long) = chatController.markVisibleThrough(sequence)

        fun markChatVisibleThrough(
            key: ChatConversationKey,
            sequence: Long,
        ) = chatController.markVisibleThrough(key, sequence)

        val state: StateFlow<TeamSpeakServiceState>
            get() = this@TeamSpeakService.state

        fun setAppVisible(visible: Boolean) {
            appVisible = visible
            microphoneTrial.setVisible(visible)
            pokeAlerts.setAppVisible(visible)
            privateMessageAlerts.setAppVisible(visible)
            audioFeedback.setAppVisible(visible)
            if (visible) refreshMicrophonePermission()
            microphoneController.setAppVisible(visible)
            if (visible) {
                backgroundRuntime.refresh()
                refreshDiagnostics()
            }
        }

        val microphoneTrialState: StateFlow<MicrophoneTrialState> get() = microphoneTrial.state

        fun startMicrophoneTrial() {
            val preferences = microphonePreferences.state.value
            val phase = state.value.status.phase
            if ((phase.allowsOfflineActions || !sessionGeneration.isDisconnectRequested) &&
                preferences.status != MicrophonePreferenceStatus.LOADING
            ) {
                microphoneTrial.start(preferences.settings)
            }
        }

        fun stopMicrophoneTrial() = microphoneTrial.stop()

        fun consumeChatNotification(token: String) = chatNotificationRegistry.consume(token, chatController.state.value)

        fun refreshMicrophonePermission() {
            microphoneController.refreshPermission()
            sessionControls.refreshPermission()
        }

        fun setKeepCpuAwake(enabled: Boolean) = backgroundRuntime.setKeepCpuAwake(enabled)

        fun refreshBackgroundRuntime() = backgroundRuntime.refresh()

        internal fun previewSoundCue(event: FeedbackEvent) {
            if (!destroyed) audioFeedback.preview(event)
        }

        fun setPlaybackMuted(muted: Boolean) = setPlaybackMuted(muted, state.value)

        internal fun setPlaybackMuted(
            muted: Boolean,
            displayed: TeamSpeakServiceState,
        ) {
            if (muted) return this@TeamSpeakService.setPlaybackMuted(true)
            val current = state.value
            if (destroyed || sessionGeneration.isDisconnectRequested || !current.playbackMuted || !displayed.playbackMuted) return
            if (current.status.phase != ConnectionPhase.CONNECTED || displayed.status.phase != ConnectionPhase.CONNECTED) return
            val token = displayed.bookmarkConnection?.token ?: return
            if (token != current.bookmarkConnection?.token) return
            audioRouter.resumePlayback(displayed.audioRouting) { publishPlaybackMute(false) }
        }

        fun setParticipantMuted(
            key: String,
            muted: Boolean,
        ) {
            this@TeamSpeakService.setParticipantMuted(key, muted)
        }

        fun setParticipantVolume(
            key: String,
            volumePercent: Int,
        ) {
            this@TeamSpeakService.setParticipantVolume(key, volumePercent)
        }

        fun selectAudioRoute(routeId: Int) {
            audioRouter.selectRoute(routeId)
        }

        fun selectAudioInput(routeId: Int) {
            audioRouter.selectInput(routeId)
        }

        fun resolveUserChannel(
            clientId: Int,
            expectedUid: String,
        ): Int? =
            if (mutableState.value.status.phase == io.github.ts3mobile.protocol.ConnectionPhase.CONNECTED) {
                io.github.ts3mobile.app.discovery.resolveParticipantChannel(
                    mutableState.value.snapshot,
                    clientId,
                    expectedUid,
                )
            } else {
                null
            }

        fun setAway(
            away: Boolean,
            message: String,
        ) = sessionControls.setAway(away, message)

        fun retryPresence() = sessionControls.retryPresence()

        suspend fun loadChannelDetails(channelId: Int) = channelActions.loadChannelDetails(channelId)

        suspend fun loadClientDetails(clientId: Int) = channelActions.loadClientDetails(clientId)

        suspend fun setTalkPowerRequest(
            requested: Boolean,
            message: String,
        ) = channelActions.setTalkPowerRequest(requested, message)

        internal fun moderationCallbacks(
            attempt: Long,
            participants: List<io.github.ts3mobile.protocol.Ts3Participant>,
        ): io.github.ts3mobile.app.ui.ModerationCallbacks {
            fun sessionCurrent() = !sessionGeneration.isDisconnectRequested && connectionCoordinator.isChatAttemptCurrent(attempt)

            fun targetCurrent(id: Int): Boolean {
                val expected = participants.firstOrNull { it.id == id } ?: return false
                return sessionCurrent() && state.value.snapshot.participants.any { it.matchesModerationTarget(expected) }
            }
            return io.github.ts3mobile.app.ui.ModerationCallbacks(
                moveClient = { request -> moderationActions.moveClient(request) { targetCurrent(request.clientId) } },
                setClientTalker = { request -> moderationActions.setClientTalker(request) { targetCurrent(request.clientId) } },
                kickClient = { request -> moderationActions.kickClient(request) { targetCurrent(request.clientId) } },
                createTemporaryChannel = { request -> moderationActions.createTemporaryChannel(request, ::sessionCurrent) },
            )
        }

        fun setMicrophoneSettings(settings: MicrophoneSettings) = microphonePreferences.replace(settings)

        fun editMicrophonePreference(
            field: MicrophonePreferenceField,
            settings: MicrophoneSettings,
        ) = microphonePreferences.edit(
            field,
            settings,
        )

        fun commitMicrophonePreferences() = microphonePreferences.commit()

        fun retryMicrophonePreferences() = microphonePreferences.retry()

        fun resetMicrophonePreferences() = microphonePreferences.reset()

        fun setMicrophoneMode(mode: MicrophoneMode) {
            val requestId = ++pendingModeRequestId
            if (mode == MicrophoneMode.OFF || microphoneTrial.isInputReleased) {
                microphoneController.setMode(mode)
                return
            }
            val visit = VoiceVisit(mutableState.value)
            microphoneTrial.stop()
            serviceScope.launch {
                val released = microphoneTrial.stopAndAwait()
                mainHandler.post {
                    if (destroyed || requestId != pendingModeRequestId || !visit.matches(mutableState.value)) return@post
                    if (released) {
                        microphoneController.setMode(mode)
                    } else {
                        mutableState.update { it.copy(microphoneError = UserMessage.MicrophoneTrialReleaseFailed) }
                    }
                }
            }
        }

        fun setPushToTalkPressed(pressed: Boolean) {
            microphoneController.setPushToTalkPressed(pressed)
        }

        fun releasePushToTalk() {
            microphoneController.setPushToTalkPressed(false)
        }

        fun joinChannel(
            channelId: Int,
            password: String = "",
            expectedConnectionToken: String? = null,
        ) {
            connectionCoordinator.joinChannel(channelId, password, expectedConnectionToken)
        }

        fun diagnosticSnapshot(): DiagnosticsSnapshot = diagnosticsRecorder.snapshot()

        internal fun currentChannelFiles() = connectionCoordinator.currentChannelFiles()

        internal fun chatImageFiles(binding: io.github.ts3mobile.app.chat.ChatBinding) = connectionCoordinator.chatImageFiles(binding)

        internal fun currentServerImages(expectedToken: String) = connectionCoordinator.currentServerImages(expectedToken)

        internal fun currentOwnAvatar(expectedToken: String) = connectionCoordinator.currentOwnAvatar(expectedToken)

        internal fun openChatAttachment(
            token: String,
            attempt: Long,
            attachment: io.github.ts3mobile.protocol.ChannelAttachment,
        ) = connectionCoordinator.openChatAttachment(token, attempt, attachment)

        internal suspend fun sendChannelChatMessage(
            expected: io.github.ts3mobile.app.chat.ChatBinding,
            body: String,
            visitIsCurrent: () -> Boolean,
        ) = chatController.sendChannelMessage(expected, body, visitIsCurrent)

        suspend fun redactedDiagnosticsJson(): String {
            sessionDiagnostics.awaitReady()
            audioDiagnosticsAttachment.awaitReady()
            return sessionDiagnostics.export(diagnosticSnapshot(), audioDiagnostics?.export())
        }

        suspend fun markAudioIssue(): Boolean {
            audioDiagnosticsAttachment.awaitReady()
            return audioDiagnostics?.mark() == true
        }

        fun reportMicrophonePermissionDenied() {
            microphoneController.reportPermissionDenied()
        }
    }

    companion object {
        private const val ACTION_CONNECT = "io.github.ts3mobile.action.CONNECT"
        internal const val ACTION_DISCONNECT = "io.github.ts3mobile.action.DISCONNECT"
        internal const val ACTION_MUTE_MICROPHONE = "io.github.ts3mobile.action.MUTE_MICROPHONE"
        internal const val ACTION_SET_PLAYBACK_MUTED = "io.github.ts3mobile.action.SET_PLAYBACK_MUTED"
        private const val RECONNECT_JITTER_RATIO = 0.2
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_NICKNAME = "nickname"
        private const val EXTRA_PASSWORD = "password"
        private const val EXTRA_DEFAULT_CHANNEL = "default_channel"
        private const val EXTRA_CHANNEL_PASSWORD = "channel_password"
        private const val EXTRA_FROM_INVITE = "from_invite"
        private const val EXTRA_REQUIRE_IDLE = "require_idle"
        private const val EXTRA_IDENTITY_PROFILE_ID = "identity_profile_id"

        fun connect(
            context: Context,
            config: ServerConfig,
            fromInvite: Boolean = false,
            requireIdle: Boolean = fromInvite,
            identityProfileId: String? = null,
        ) {
            tryConnect(context, config, fromInvite, requireIdle, identityProfileId)
        }

        internal fun tryConnect(
            context: Context,
            config: ServerConfig,
            fromInvite: Boolean,
            requireIdle: Boolean,
            identityProfileId: String? = null,
        ): Boolean =
            try {
                ContextCompat.startForegroundService(
                    context,
                    connectionIntent(context, config, fromInvite, requireIdle, identityProfileId),
                )
                true
            } catch (failure: IllegalStateException) {
                if (android.os.Build.VERSION.SDK_INT < 31 || failure !is ForegroundServiceStartNotAllowedException) throw failure
                System.err.println("TS3_SERVICE: foreground connection start deferred: ${failure.sanitizedFailureTypes()}")
                false
            }

        internal fun connectionIntent(
            context: Context,
            config: ServerConfig,
            fromInvite: Boolean = false,
            requireIdle: Boolean = fromInvite,
            identityProfileId: String? = null,
        ): Intent =
            Intent(context, TeamSpeakService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_HOST, config.host)
                .putExtra(EXTRA_PORT, config.port)
                .putExtra(EXTRA_NICKNAME, config.nickname)
                .putExtra(EXTRA_PASSWORD, config.password)
                .putExtra(EXTRA_DEFAULT_CHANNEL, config.defaultChannelId ?: 0)
                .putExtra(EXTRA_CHANNEL_PASSWORD, config.channelPassword)
                .putExtra(EXTRA_FROM_INVITE, fromInvite)
                .putExtra(EXTRA_REQUIRE_IDLE, requireIdle)
                .apply {
                    if (!identityProfileId.isNullOrBlank()) putExtra(EXTRA_IDENTITY_PROFILE_ID, identityProfileId)
                }

        fun disconnect(context: Context) {
            context.startService(
                Intent(context, TeamSpeakService::class.java).setAction(ACTION_DISCONNECT),
            )
        }
    }
}
