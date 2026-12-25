package io.github.ts3mobile.app.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.ts3mobile.audio.opus.MicrophoneCapture
import io.github.ts3mobile.audio.opus.MicrophoneCaptureState
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import io.github.ts3mobile.audio.opus.OpusMicrophoneCapture
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.sanitizedFailureTypes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class MicrophoneController(
    context: Context,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<TeamSpeakServiceState>,
    diagnosticsRecorder: DiagnosticsRecorder,
    refreshDiagnostics: () -> Unit,
    private val updateForegroundType: (includeMicrophone: Boolean) -> Unit,
    private val updateNotification: () -> Unit,
    conciseMessage: (Throwable) -> String,
    private val recordEvent: (DiagnosticEventKind) -> Unit = {},
    captureFactory: (Context, (Throwable) -> Unit, (MicrophoneCaptureState) -> Unit) -> MicrophoneCapture = ::OpusMicrophoneCapture,
    private val permissionGranted: () -> Boolean = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    },
    private val captureDispatcher: CoroutineDispatcher = Dispatchers.IO,
    floatingClockMs: () -> Long = SystemClock::elapsedRealtime,
    private val trialInputReleased: () -> Boolean = { true },
) : AutoCloseable {
    private val transmitMutex = Mutex()
    private val transmitPublicationLock = Any()
    private val pushToTalkVisit = AtomicReference<VoiceVisit?>(null)
    private val appVisible = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val feedback = MicrophoneFeedback(state, diagnosticsRecorder, refreshDiagnostics, conciseMessage, recordEvent)
    private val microphone = captureFactory(context.applicationContext, ::onMicrophoneFailure, ::onCaptureState)
    val levels = observeMicrophoneLevels(microphone)
    private val voiceSource = MicrophoneVoiceSource(microphone)
    private val stopPending = AtomicBoolean(false)
    private val captureFence = AtomicReference<CaptureFence?>(null)
    private val floating = FloatingPttPresses(floatingClockMs) { state.value.floatingPttTarget() }
    private val floatingFrames = AtomicLong()
    private val afterRelease = AtomicReference<(() -> Unit)?>(null)
    private val teardown =
        MicrophoneTeardown(
            microphone,
            scope,
            captureDispatcher,
            { recordEvent(DiagnosticEventKind.MICROPHONE_STOP_TIMEOUT) },
            {
                state.update { it.copy(isTransmitting = false, isCapturing = false) }
                updateForegroundType(false)
            },
        )

    private var lastCaptureState = MicrophoneCaptureState()

    fun attachTo(session: Ts3SessionClient) {
        session.setVoiceSource(voiceSource)
    }

    fun setInputRoute(
        device: AudioDeviceInfo?,
        bluetoothCall: Boolean,
        bluetoothMediaOutput: Boolean = false,
    ) {
        if (microphone is OpusMicrophoneCapture) {
            microphone.setInputRoute(device, bluetoothCall, bluetoothMediaOutput)
        } else {
            microphone.setInputRoute(device, bluetoothCall)
        }
    }

    fun invalidateRouting() = microphone.invalidateRouting()

    fun resetForConnection() {
        disarmFloatingPtt()
        pushToTalkVisit.set(null)
        captureFence.set(null)
    }

    suspend fun isInputReleasedForTrial(): Boolean =
        withContext(captureDispatcher) {
            transmitMutex.withLock {
                !closed.get() && state.value.microphoneTrialAccess == MicrophoneTrialAccess.READY && microphone.isReleased
            }
        }

    fun setAppVisible(visible: Boolean) {
        if (visible) {
            disarmFloatingPtt()
            captureFence.set(null)
        }
        appVisible.set(visible)
        if (visible) reconcile()
    }

    fun refreshPermission() {
        val granted = hasPermission()
        if (!granted) disarmFloatingPtt()
        feedback.refreshPermission(granted)
    }

    fun setMode(mode: MicrophoneMode) {
        if (mode.requiresContinuousCapture && !hasPermission()) {
            feedback.continuousPermissionRequired()
            return
        }
        if (mode != MicrophoneMode.PUSH_TO_TALK) pushToTalkVisit.set(null)
        if (mode != MicrophoneMode.PUSH_TO_TALK) disarmFloatingPtt()
        captureFence.set(null)
        state.update {
            val nextPaused = mode.requiresContinuousCapture && it.microphonePausedForChannel && it.waitingForVoiceChannel
            it.copy(
                microphoneMode = mode,
                microphoneError = null,
                microphonePausedForChannel = nextPaused,
                microphonePausedByServerMove = if (nextPaused) it.microphonePausedByServerMove else false,
            )
        }
        if (!shouldCapture()) {
            stopImmediately()
            return
        }
        microphone.configure(state.value.microphoneSettings, mode == MicrophoneMode.VOLUME_GATE)
        reconcile()
    }

    fun setSettings(settings: MicrophoneSettings) {
        state.update { it.copy(microphoneSettings = settings) }
        val captureMode = floating.capture?.mode ?: state.value.microphoneMode
        microphone.configure(settings, captureMode == MicrophoneMode.VOLUME_GATE)
    }

    private fun onCaptureState(capture: MicrophoneCaptureState) {
        publishCaptureState(capture)
        if (!capture.capturing && microphone.isReleased) {
            updateForegroundType(false)
            afterRelease.getAndSet(null)?.invoke()
        }
        scope.launch { updateNotification() }
    }

    private fun publishCaptureState(capture: MicrophoneCaptureState? = null) {
        synchronized(transmitPublicationLock) {
            if (capture != null) lastCaptureState = capture
            feedback.captureChanged(lastCaptureState, voiceSource.enabledMode(state.value.microphoneMode))
        }
    }

    fun setPushToTalkPressed(pressed: Boolean) {
        if (floating.isArmed) return
        val current = state.value
        val mode = current.microphoneMode
        if (mode != MicrophoneMode.PUSH_TO_TALK) {
            pushToTalkVisit.set(null)
            return
        }
        val accepted =
            MicrophoneCapturePolicy.acceptedPushToTalkState(
                mode = mode,
                requestedPressed = pressed && current.canUseChannelMicrophone,
            )
        if (accepted) captureFence.set(null)
        pushToTalkVisit.set(if (accepted) VoiceVisit(current) else null)
        if (!accepted) state.update { it.copy(isTransmitting = false, isCapturing = false) }
        if (!accepted) stopImmediately() else reconcile()
    }

    val floatingPttValid: Boolean get() = floating.isValid && hasPermission() && !closed.get()
    val floatingPttInputReleased: Boolean get() = microphone.isReleased
    val floatingPttFrameCount: Long get() = floatingFrames.get()
    val floatingPttMode: MicrophoneMode? get() = floating.mode
    val floatingPttCaptureRequested: Boolean get() = floating.capture != null

    fun armFloatingPtt(leavingMainActivity: Boolean = false): Boolean =
        whenInputReleased { appVisible.get() == leavingMainActivity && floating.arm(state.value.microphoneMode) } == true

    fun selectFloatingPttMode(mode: MicrophoneMode): Boolean {
        if (appVisible.get() || !floatingPttValid) return false
        if (mode != MicrophoneMode.OFF && !checkTrialInputReleased()) return false
        if (!floating.select(mode, ::requestStop)) return false
        if (mode != MicrophoneMode.OFF) captureFence.set(null)
        if (mode.requiresContinuousCapture) reconcile()
        return true
    }

    fun pressFloatingPtt(): Long? {
        if (appVisible.get() || !floatingPttValid || !checkTrialInputReleased()) return null
        val token = whenInputReleased { floating.begin() } ?: return null
        captureFence.set(null)
        reconcile()
        return token
    }

    fun releaseFloatingPtt(token: Long) = floating.release(token, ::requestStop)

    fun expireFloatingPttCaptureIfNeeded(): Boolean = floating.expireCaptureIfNeeded(::requestStop)

    fun suspendFloatingPttCapture(): Boolean = floating.suspendCapture(::requestStop)

    fun disarmFloatingPtt() {
        if (floating.disarm()) requestStop()
    }

    private fun checkTrialInputReleased(): Boolean {
        if (trialInputReleased()) return true
        voiceSource.disable()
        feedback.trialReleaseFailed()
        return false
    }

    private fun <Result> whenInputReleased(action: () -> Result?): Result? {
        if (!transmitMutex.tryLock()) return null
        return try {
            if (closed.get() || pushToTalkVisit.get() != null || stopPending.get()) return null
            if (!hasPermission() || !microphone.isReleased) return null
            action()
        } finally {
            transmitMutex.unlock()
        }
    }

    fun reconcile() {
        if (closed.get()) return
        scope.launch(captureDispatcher) {
            transmitMutex.withLock {
                if (stopPending.getAndSet(false)) {
                    if (!stopSafely() || captureFence.get()?.matches(state.value) == true) return@withLock
                }
                val floatingPress = floating.capture
                if (!shouldCapture(floatingPress)) {
                    stopSafely()
                    return@withLock
                }

                if (!checkTrialInputReleased()) {
                    if (!microphone.isReleased) stopSafely()
                    return@withLock
                }

                if (!hasPermission()) {
                    floating.disarm()
                    pushToTalkVisit.set(null)
                    if (stopSafely()) feedback.permissionMissing()
                    return@withLock
                }

                if (floatingPress == null && !MicrophoneCapturePolicy.canStartCapture(appVisible.get(), microphone.isCapturing)) {
                    try {
                        updateForegroundType(false)
                    } catch (error: RuntimeException) {
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        feedback.failed(error, !microphone.isReleased, deferred = true)
                        updateNotification()
                        return@withLock
                    }
                    pushToTalkVisit.set(null)
                    state.update {
                        it.copy(
                            isTransmitting = false,
                            isCapturing = false,
                            microphoneError = UserMessage.MicrophoneResumeInApp,
                        )
                    }
                    recordEvent(DiagnosticEventKind.MICROPHONE_DEFERRED)
                    updateNotification()
                    return@withLock
                }

                if (microphone.isCapturing) return@withLock

                val sendRevision = voiceSource.currentRevision()
                try {
                    if (floatingPress == null) updateForegroundType(true)
                    // Visibility may have changed while promoting the service type.
                    if (floatingPress == null && !appVisible.get()) {
                        updateForegroundType(false)
                        state.update { it.copy(microphoneError = UserMessage.MicrophoneResumeInApp) }
                        recordEvent(DiagnosticEventKind.MICROPHONE_DEFERRED)
                        return@withLock
                    }
                    if (!shouldCapture(floatingPress)) {
                        stopSafely()
                        return@withLock
                    }
                    if (!checkTrialInputReleased()) {
                        stopSafely()
                        return@withLock
                    }
                    if (floatingPress != null) check(microphone.isReleased) { "Previous microphone input is not released" }
                    val current = state.value
                    val visit = VoiceVisit(current)
                    val captureMode = floatingPress?.mode ?: current.microphoneMode
                    microphone.configure(current.microphoneSettings, captureMode == MicrophoneMode.VOLUME_GATE)
                    microphone.start()
                    val authorized = {
                        val latest = state.value
                        visit.matches(latest) && latest.canUseChannelMicrophone &&
                            (floatingPress == null || (shouldCapture(floatingPress) && trialInputReleased()))
                    }
                    val countFrame: (() -> Unit)? = if (floatingPress != null) ({ floatingFrames.incrementAndGet() }) else null
                    val stillAuthorized =
                        visit.matches(state.value) && shouldCapture(floatingPress) && !stopPending.get() && checkTrialInputReleased()
                    val sendingEnabled =
                        stillAuthorized && voiceSource.tryEnable(sendRevision, authorized, countFrame, floatingMode = floatingPress?.mode)
                    if (!sendingEnabled) {
                        if (stopSafely() && shouldCapture()) reconcile()
                    } else {
                        publishCaptureState()
                        state.update {
                            it.copy(microphoneError = null)
                        }
                        updateNotification()
                    }
                } catch (error: Throwable) {
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    voiceSource.disable()
                    floating.disarm()
                    pushToTalkVisit.set(null)
                    if (stopSafely()) feedback.failed(error, !microphone.isReleased, deferred = !appVisible.get())
                }
            }
        }
    }

    fun stopImmediately() {
        pushToTalkVisit.set(null)
        floating.disarm()
        requestStop()
    }

    private fun requestStop() {
        // Publish the stop barrier before disabling the send gate so an in-flight
        // reconcile cannot observe the even revision and re-enable capture.
        captureFence.set(CaptureFence.from(state.value))
        stopPending.set(true)
        synchronized(transmitPublicationLock) {
            voiceSource.disable()
            state.update { it.copy(isTransmitting = false) }
        }
        microphone.requestStop()
        scope.launch(captureDispatcher) {
            transmitMutex.withLock {
                if (stopPending.getAndSet(false)) stopSafely()
            }
        }
    }

    suspend fun stopSerialized() {
        captureFence.set(CaptureFence.from(state.value))
        pushToTalkVisit.set(null)
        floating.disarm()
        voiceSource.disable()
        withContext(captureDispatcher) {
            transmitMutex.withLock {
                stopPending.set(false)
                runInterruptible { stopLocked() }
            }
        }
    }

    fun reportPermissionDenied() {
        pushToTalkVisit.set(null)
        disarmFloatingPtt()
        feedback.permissionDenied()
    }

    override fun close() {
        closeAfterRelease {}
    }

    fun closeAfterRelease(onReleased: () -> Unit) {
        if (!closed.compareAndSet(false, true)) return
        afterRelease.set(onReleased)
        appVisible.set(false)
        pushToTalkVisit.set(null)
        floating.disarm()
        voiceSource.disable()
        microphone.requestStop()
        val releaseFinished = CompletableDeferred<Unit>()
        scope.launch(NonCancellable + captureDispatcher) {
            try {
                var attempt = 0
                while (attempt < RELEASE_RETRY_LIMIT && !microphone.isReleased) {
                    if (attempt > 0) delay(RELEASE_RETRY_DELAY_MS)
                    attempt++
                    transmitMutex.withLock {
                        if (!microphone.isReleased) stopSafely()
                    }
                }
                // Complete service cleanup once retries finish, even if capture resources stay owned.
                afterRelease.getAndSet(null)?.invoke()
            } finally {
                releaseFinished.complete(Unit)
            }
        }
        scope.launch(NonCancellable + captureDispatcher) {
            val finished = withTimeoutOrNull(RELEASE_WATCHDOG_MS) { releaseFinished.await() } != null
            if (!finished) afterRelease.getAndSet(null)?.invoke()
        }
    }

    private fun shouldCapture(floatingPress: FloatingPttCapture? = floating.capture): Boolean {
        val current = state.value
        if (closed.get() || stopPending.get() || !current.canUseChannelMicrophone) return false
        if (captureFence.get()?.matches(current) == true) return false
        if (floatingPress != null) return !appVisible.get() && floating.capture == floatingPress && hasPermission()
        if (floating.isArmed) return false
        return MicrophoneCapturePolicy.shouldCapture(
            phase = current.status.phase,
            mode = current.microphoneMode,
            pushToTalkPressed = pushToTalkVisit.get()?.matches(current) == true,
        )
    }

    fun takeCaptureOverflow(): Long = (microphone as? OpusMicrophoneCapture)?.takeCaptureOverflow() ?: 0L

    private fun hasPermission(): Boolean = permissionGranted()

    private fun stopLocked() {
        voiceSource.disable()
        teardown.stop()
    }

    private fun stopSafely(): Boolean =
        try {
            stopLocked()
            true
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            System.err.println("TS3_AUDIO: capture teardown failed: ${error.sanitizedFailureTypes()}")
            val inputHeld = !microphone.isReleased
            if (inputHeld) stopPending.set(true)
            feedback.failed(error, inputHeld)
            false
        }

    private fun onMicrophoneFailure(error: Throwable) {
        voiceSource.disable()
        floating.disarm()
        val failedGeneration = microphone.generation
        pushToTalkVisit.set(null)
        feedback.failed(error, !microphone.isReleased)
        scope.launch(captureDispatcher) {
            transmitMutex.withLock {
                if (microphone.generation == failedGeneration) stopSafely()
            }
        }
    }

    private data class CaptureFence(
        val phase: ConnectionPhase,
        val mode: MicrophoneMode,
        val visit: Long,
        val bookmarkToken: String?,
        val channelId: Int?,
        val switchingChannelId: Int?,
        val pausedForChannel: Boolean,
    ) {
        fun matches(state: TeamSpeakServiceState): Boolean =
            phase == state.status.phase &&
                mode == state.microphoneMode &&
                visit == state.voiceChannelVisit &&
                bookmarkToken == state.bookmarkConnection?.token &&
                channelId == state.snapshot.currentChannelId &&
                switchingChannelId == state.switchingChannelId &&
                pausedForChannel == state.microphonePausedForChannel

        companion object {
            fun from(state: TeamSpeakServiceState): CaptureFence =
                CaptureFence(
                    phase = state.status.phase,
                    mode = state.microphoneMode,
                    visit = state.voiceChannelVisit,
                    bookmarkToken = state.bookmarkConnection?.token,
                    channelId = state.snapshot.currentChannelId,
                    switchingChannelId = state.switchingChannelId,
                    pausedForChannel = state.microphonePausedForChannel,
                )
        }
    }

    private companion object {
        const val RELEASE_RETRY_LIMIT = 3
        const val RELEASE_RETRY_DELAY_MS = 120L
        const val RELEASE_WATCHDOG_MS = 2_000L
    }
}
