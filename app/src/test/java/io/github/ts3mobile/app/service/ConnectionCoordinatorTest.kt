package io.github.ts3mobile.app.service

import io.github.ts3mobile.app.chat.SessionChatController
import io.github.ts3mobile.app.identity.IdentityFailure
import io.github.ts3mobile.app.identity.IdentityOperationException
import io.github.ts3mobile.app.identity.IdentityRepository
import io.github.ts3mobile.app.identity.IdentityStoreFixture
import io.github.ts3mobile.app.identity.IdentityUseGate
import io.github.ts3mobile.app.identity.IdentityUseState
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import io.github.ts3mobile.protocol.ChannelMoveNotSubmittedException
import io.github.ts3mobile.protocol.ChannelMoveUnconfirmedException
import io.github.ts3mobile.protocol.ConnectionFailureCategory
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ConnectionStatus
import io.github.ts3mobile.protocol.DisconnectOutcome
import io.github.ts3mobile.protocol.EncodedVoiceSource
import io.github.ts3mobile.protocol.LivenessProbeResult
import io.github.ts3mobile.protocol.ServerConfig
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.TextNotSentReason
import io.github.ts3mobile.protocol.TextSendOutcome
import io.github.ts3mobile.protocol.TextTarget
import io.github.ts3mobile.protocol.TextTargetMode
import io.github.ts3mobile.protocol.Ts3Channel
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import io.github.ts3mobile.protocol.Ts3Participant
import io.github.ts3mobile.protocol.Ts3SessionClient
import io.github.ts3mobile.protocol.Ts3SessionListener
import io.github.ts3mobile.protocol.Ts3TextEvent
import io.github.ts3mobile.protocol.VoiceFrame
import io.github.ts3mobile.protocol.VoicePacketReadFailureReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS

/**
 * Drives the connection state machine through a fake host with no Android
 * framework classes, mirroring how MicrophoneController is unit-tested.
 * The FakeSession captures the listener the coordinator attaches so tests
 * can deliver protocol callbacks on the coordinator's own terms.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionCoordinatorTest {
    private lateinit var host: FakeHost
    private lateinit var coordinator: ConnectionCoordinator
    private lateinit var chat: SessionChatController
    private lateinit var identityGate: IdentityUseGate

    @Before
    fun setUp() {
        host = FakeHost()
        chat = SessionChatController(host.scope)
        identityGate = IdentityUseGate()
        coordinator =
            ConnectionCoordinator(
                host,
                clockMs = host::readClockMs,
                sessionFactory = { host.session },
                chat = chat,
                identityGate = identityGate,
            )
        host.latestExitCheck = { coordinator.isLatestExit(it) }
    }

    @After
    fun tearDown() {
        coordinator.close()
        host.scope.cancel()
    }

    @Test fun eachManualConnectionStartsWithSavedParticipantAudio() {
        val saved = mapOf("uid-member" to ParticipantAudioSettings(135, true))
        host.initialParticipantAudio = saved
        connectEstablished()
        assertEquals(saved, host.state.value.participantAudioSettings)
        host.mutableState.value =
            host.state.value.copy(
                participantAudioSettings = saved + ("session:12" to ParticipantAudioSettings(40)),
            )
        coordinator.requestDisconnect()
        host.advance()
        connectEstablished()
        assertEquals(saved, host.state.value.participantAudioSettings)
    }

    @Test fun terminalCleanupKeepsTheLocalizedBoundIdentityFailure() {
        val errors =
            listOf(
                IdentityFailure.EMPTY to UserMessage.BoundIdentityMissing,
                IdentityFailure.UNREADABLE to UserMessage.BoundIdentityUnreadable,
                IdentityFailure.STORAGE_FAILED to UserMessage.BoundIdentityUnreadable,
            )
        for ((failure, message) in errors) {
            host.identityAction = { throw IdentityOperationException(failure) }
            assertTrue(coordinator.beginConnection(CONFIG, identityProfileId = "fixture-profile"))
            host.advance()

            assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
            assertFalse(host.state.value.status.retryable)
            assertNull(host.state.value.status.detail)
            assertEquals(message, host.state.value.statusMessage)
            assertEquals(IdentityUseState.IDLE, identityGate.state.value)
            assertEquals(0, host.session.connectCalls)
        }
    }

    @Test fun nextManualConnectionUsesTheConfirmedReplacementAndThenTheConfirmedRollback() =
        runBlocking {
            val fixture = IdentityStoreFixture()
            val repository = IdentityRepository(fixture.storage, identityGate, Dispatchers.Unconfined)
            val original = Ts3IdentityCodec.generate(0)
            val replacement = Ts3IdentityCodec.generate(0)
            repository.replace(original, repository.snapshot().revision)
            host.identityAction = repository::getOrCreateForConnection
            connectEstablished()
            assertEquals(original, host.session.connectedIdentity)
            coordinator.requestDisconnect()
            host.advance()
            repository.replace(replacement, repository.snapshot().revision)
            assertEquals(1, host.session.connectCalls)
            coordinator.beginConnection(CONFIG)
            host.advance()
            assertEquals(replacement, host.session.connectedIdentity)
            coordinator.requestDisconnect()
            host.advance()
            repository.rollback(repository.snapshot().revision)
            assertEquals(2, host.session.connectCalls)
            coordinator.beginConnection(CONFIG)
            host.advance()
            assertEquals(original, host.session.connectedIdentity)
        }

    @Test fun maintenanceRejectsConnectionSynchronouslyWithoutChangingStateOrStartingWork() {
        val token = checkNotNull(identityGate.beginMaintenance())
        val original = host.state.value
        assertFalse(coordinator.beginConnection(CONFIG))
        host.advance()
        assertEquals(original, host.state.value)
        assertEquals(0, host.manualSessionStarts)
        assertEquals(0, host.identityCalls)
        identityGate.finishMaintenance(token)
        assertTrue(coordinator.beginConnection(CONFIG))
    }

    @Test fun disconnectAndDestructionRetainOwnershipUntilCancelledIdentityActuallyReturns() {
        val finish = CompletableDeferred<Unit>()
        host.identityAction = {
            withContext(NonCancellable) {
                finish.await()
                "identity"
            }
        }
        coordinator.beginConnection(CONFIG)
        host.advance()
        coordinator.requestDisconnect()
        coordinator.close()
        host.advance()
        assertNull(identityGate.beginMaintenance())
        finish.complete(Unit)
        host.advance()
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
    }

    @Test fun newCoordinatorSharingProcessGateCannotMaintainBeforeOldServiceWorkSettles() {
        val finish = CompletableDeferred<Unit>()
        host.identityAction = {
            withContext(NonCancellable) {
                finish.await()
                "identity"
            }
        }
        coordinator.beginConnection(CONFIG)
        host.advance()
        coordinator.close()
        val replacement = ConnectionCoordinator(host, identityGate = identityGate) { host.session }
        replacement.beginConnection(CONFIG)
        replacement.close()
        host.advance()
        assertNull(identityGate.beginMaintenance())
        finish.complete(Unit)
        host.advance()
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
    }

    @Test fun completedTerminalFailureAllowsMaintenanceAndLateNetworkEventsCannotReconnect() {
        host.identityAction = { throw IOException("fixture") }
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
        val token = checkNotNull(identityGate.beginMaintenance())
        coordinator.onNetworkChanged(true)
        host.advance()
        assertEquals(1, host.identityCalls)
        assertFalse(coordinator.beginConnection(CONFIG))
        identityGate.finishMaintenance(token)
    }

    @Test fun automaticRecoveryRetainsOwnershipWhileWaitingForNetworkAndThroughExit() {
        connectEstablished()
        host.network.value = false
        host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.ERROR, retryable = true))
        host.advance()
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertNull(identityGate.beginMaintenance())
        coordinator.requestDisconnect()
        host.advance()
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
    }

    @Test fun repeatedExitCannotLeakAnExtraConnectionOwner() {
        coordinator.beginConnection(CONFIG)
        host.advance()
        coordinator.requestDisconnect()
        coordinator.requestDisconnect()
        host.advance()
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
    }

    @Test fun manualConnectionPreservesMicrophoneParametersWithoutCopyingActiveCaptureFlags() {
        val settings = MicrophoneSettings(150, false, false, -35)
        host.mutableState.value =
            host.state.value.copy(
                microphoneMode = MicrophoneMode.VOLUME_GATE,
                microphoneSettings = settings,
                isCapturing = true,
                isTransmitting = true,
            )
        coordinator.beginConnection(CONFIG)
        assertEquals(settings, host.state.value.microphoneSettings)
        assertEquals(MicrophoneMode.VOLUME_GATE, host.state.value.microphoneMode)
        assertFalse(host.state.value.isCapturing)
        assertFalse(host.state.value.isTransmitting)
        host.advance()
        coordinator.beginConnection(CONFIG)
        assertEquals(settings, host.state.value.microphoneSettings)
    }

    @Test fun liveBookmarkContextUsesTheActualConfigAndGetsANewTokenPerManualConnection() {
        coordinator.beginConnection(CONFIG.copy(password = "fixture-secret"))
        val first = host.state.value.bookmarkConnection!!
        assertEquals(CONFIG.host, first.host)
        assertEquals(CONFIG.port, first.port)
        assertEquals(CONFIG.nickname, first.nickname)
        assertFalse(first.toString().contains("fixture-secret"))
        coordinator.beginConnection(CONFIG)
        assertTrue(first.token != host.state.value.bookmarkConnection!!.token)
    }

    @Test fun staleConnectionTokenOrMissingChannelCannotJoinTheReplacement() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        val token = host.state.value.bookmarkConnection!!.token
        host.mutableState.value =
            host.state.value.copy(
                snapshot = ownChannel(1).copy(channels = listOf(Ts3Channel(42, 0, 0, "Target", 0, false, false))),
            )
        coordinator.joinChannel(42, "", "previous-session")
        host.advance()
        assertEquals(UserMessage.ChannelTargetChanged, host.state.value.channelError)
        assertTrue(host.session.joinedChannels.isEmpty())
        coordinator.joinChannel(99, "", token)
        assertTrue(host.session.joinedChannels.isEmpty())
        coordinator.joinChannel(42, "", token)
        host.advance()
        assertEquals(listOf(42 to ""), host.session.joinedChannels)
    }

    @Test fun bookmarkDefaultChannelIsJoinedOnInitialConnectionAndPlainConnectionDoesNotInheritIt() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7, channelPassword = "fixture-channel"))
        host.advance()
        assertEquals(listOf(7 to "fixture-channel"), host.session.joinedChannels)
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(1, host.session.joinedChannels.size)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test fun continuousCaptureWaitsForTheObservedDefaultChannelAfterACommandReply() {
        host.mutableState.value = host.state.value.copy(microphoneMode = MicrophoneMode.CONTINUOUS)
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { host.session.listener!!.onSnapshotChanged(ownChannel(1)) }
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7))
        host.advance()
        assertTrue(host.microphoneReconciliations.isEmpty())
        assertFalse(host.state.value.canUseChannelMicrophone)
        assertTrue(host.sessionMutex.tryLock())
        host.sessionMutex.unlock()

        host.session.listener!!.onSnapshotChanged(ownChannel(7))
        host.advance()
        assertEquals(listOf(7), host.microphoneReconciliations)
        assertTrue(host.state.value.canUseChannelMicrophone)
        assertFalse(chat.state.value.switching)
    }

    @Test fun aMissingSelfMoveTimesOutAndLateArrivalDoesNotResumeTheGate() {
        host.mutableState.value = host.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE)
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        assertFalse(host.state.value.canUseChannelMicrophone)
        listener.onSnapshotChanged(ownChannel(1))
        assertEquals(listOf(1), host.microphoneReconciliations)
        coordinator.joinChannel(7, "")
        assertEquals(1, host.microphoneStops)
        advance(1_100)
        assertEquals(UserMessage.ChannelMoveUnconfirmed(7), host.state.value.channelError)
        assertFalse(chat.state.value.switching)
        listener.onSnapshotChanged(ownChannel(7))
        assertNull(host.state.value.channelError)
        assertTrue(host.state.value.microphonePausedForChannel)
        assertFalse(host.state.value.canUseChannelMicrophone)
        assertEquals(listOf(1), host.microphoneReconciliations)
    }

    @Test fun reconnectKeepsTheLobbyMutedAndAnUnexpectedMoveRequiresUserAction() {
        host.mutableState.value = host.state.value.copy(microphoneMode = MicrophoneMode.CONTINUOUS)
        beginFloatingPttReconnect(returningChannelId = 1)
        host.microphoneReconciliations.clear()
        host.session.joinAction = { target ->
            assertFalse(host.state.value.canUseChannelMicrophone)
            host.session.listener!!.onSnapshotChanged(ownChannel(target))
            assertFalse(host.state.value.canUseChannelMicrophone)
        }
        host.advance()
        assertEquals(listOf(42), host.microphoneReconciliations)
        val stops = host.microphoneStops
        host.session.listener!!.onOwnChannelMoved(9)
        assertEquals(stops + 1, host.microphoneStops)
        host.session.listener!!.onSnapshotChanged(ownChannel(9))
        assertTrue(host.state.value.microphonePausedForChannel)
        assertTrue(host.state.value.microphonePausedByServerMove)
        assertFalse(host.state.value.canUseChannelMicrophone)
    }

    @Test fun defaultChannelCompletionReleasesChatAfterSnapshotArrivesBeforeCommandResult() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { host.session.listener!!.onSnapshotChanged(ownChannel(1)) }
        host.session.joinAction = { id -> host.session.listener!!.onSnapshotChanged(ownChannel(id)) }
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7))
        host.advance()
        chat.updateDraft("after default join")
        assertEquals(7, chat.state.value.binding?.channelId)
        assertFalse(chat.state.value.switching)
        assertTrue(chat.state.value.canSend)
    }

    @Test fun failedDefaultChannelJoinReleasesChatInOriginalChannel() {
        host.mutableState.value = host.state.value.copy(microphoneMode = MicrophoneMode.VOLUME_GATE)
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { host.session.listener!!.onSnapshotChanged(ownChannel(1)) }
        host.session.joinAction = { throw IOException("fixture refusal") }
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7))
        host.advance()
        assertTrue(host.microphoneReconciliations.isEmpty())
        assertFalse(host.state.value.canUseChannelMicrophone)
        assertEquals(MicrophoneMode.VOLUME_GATE, host.state.value.microphoneMode)
        chat.updateDraft("still in lobby")
        assertTrue(host.state.value.channelError is UserMessage.ChannelRestoreFailed)
        assertFalse(chat.state.value.switching)
        assertTrue(chat.state.value.canSend)
    }

    @Test fun unconfirmedManualMoveClearsPendingAndOnlyTheMatchingSnapshotClearsItsWarning() {
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        listener.onSnapshotChanged(ownChannel(1))
        host.session.joinAction = { throw ChannelMoveUnconfirmedException() }

        coordinator.joinChannel(7, "")
        host.advance()

        assertEquals(UserMessage.ChannelMoveUnconfirmed(7), host.state.value.channelError)
        assertNull(host.state.value.switchingChannelId)
        assertEquals(1, host.state.value.snapshot.currentChannelId)
        listener.onSnapshotChanged(ownChannel(2))
        assertEquals(UserMessage.ChannelMoveUnconfirmed(7), host.state.value.channelError)
        listener.onSnapshotChanged(ownChannel(7))
        assertNull(host.state.value.channelError)
        assertEquals(7, chat.state.value.binding?.channelId)
        assertEquals(listOf(7 to ""), host.session.joinedChannels)

        host.session.joinAction = { throw ChannelMoveNotSubmittedException() }
        coordinator.joinChannel(9, "")
        host.advance()
        assertEquals(UserMessage.ChannelMoveNotSubmitted, host.state.value.channelError)
        assertEquals(7, host.state.value.snapshot.currentChannelId)
        coordinator.requestDisconnect()
        host.advance()
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test fun unconfirmedRestoreDoesNotAutomaticallyRepeatOnTheNextConnectedAttempt() {
        host.network.value = true
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { host.session.listener!!.onSnapshotChanged(ownChannel(1)) }
        host.session.joinAction = { throw ChannelMoveUnconfirmedException() }
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7))
        host.advance()

        assertEquals(UserMessage.ChannelMoveUnconfirmed(7), host.state.value.channelError)
        assertNull(host.state.value.switchingChannelId)
        assertEquals(1, chat.state.value.binding?.channelId)
        val failed = ConnectionStatus(ConnectionPhase.ERROR, retryable = true)
        host.session.listener?.onStatusChanged(failed)
        host.advance()

        assertEquals(2, host.session.connectCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(listOf(7 to ""), host.session.joinedChannels)
    }

    @Test fun snapshotBeforeUnconfirmedReplyStillConfirmsTheActualMove() {
        connectEstablished()
        host.session.listener?.onSnapshotChanged(ownChannel(1))
        host.session.joinAction = { channelId ->
            host.session.listener?.onSnapshotChanged(ownChannel(channelId))
            throw ChannelMoveUnconfirmedException()
        }

        coordinator.joinChannel(7, "")
        host.advance()

        assertNull(host.state.value.channelError)
        assertNull(host.state.value.switchingChannelId)
        assertEquals(7, host.state.value.snapshot.currentChannelId)
        assertEquals(listOf(7 to ""), host.session.joinedChannels)
    }

    @Test fun inviteChannelRefusalKeepsOneConnectionWithoutRecordingEndpoint() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { host.session.listener!!.onSnapshotChanged(ownChannel(1)) }
        host.session.joinAction = { throw IOException("fixture channel not found") }
        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7), rememberEndpoint = false)
        host.advance()
        assertEquals(1, host.session.connectCalls)
        assertEquals(listOf(7 to ""), host.session.joinedChannels)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(1, host.state.value.snapshot.currentChannelId)
        assertTrue(host.state.value.channelError is UserMessage.ChannelRestoreFailed)
        assertTrue(host.connectionSucceeded.isEmpty())
    }

    @Test fun oldManualJoinCompletionCannotReplaceNewBookmarkTargetAndPassword() {
        connectEstablished()
        host.session.joinAction = {
            host.session.joinAction = {}
            coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7, channelPassword = "new-fixture-password"))
        }
        coordinator.joinChannel(42, "old-fixture-password")
        host.advance()
        assertEquals(listOf(42 to "old-fixture-password", 7 to "new-fixture-password"), host.session.joinedChannels)
        assertNull(host.state.value.channelError)
    }

    @Test fun queuedManualJoinCannotReportFailureInReplacementConnection() {
        connectEstablished()
        var replacementError: UserMessage? = null
        host.session.connectAction = { replacementError = host.state.value.channelError }
        coordinator.joinChannel(42, "old-fixture-password")
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertTrue(host.session.joinedChannels.isEmpty())
        assertNull(replacementError)
        assertNull(host.state.value.channelError)
    }

    private fun ownChannel(id: Int) =
        SessionSnapshot(ownClientId = 7, participants = listOf(Ts3Participant(7, id, "Fixture", false, false, false)))

    @Test
    fun staleListenerCallbacksDoNotMutateStateOrReconnect() {
        coordinator.beginConnection(CONFIG)
        host.advance()
        val captured = host.session.listener ?: error("listener was not attached")
        host.session.emittedStatusOnConnect = null

        // Replace the session epoch, making the captured listener stale.
        coordinator.beginConnection(CONFIG)
        host.advance()

        val statusBefore = host.state.value.status
        captured.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))
        captured.onSnapshotChanged(SessionSnapshot.Empty)

        assertEquals(statusBefore, host.state.value.status)
        assertEquals(null, host.state.value.switchingChannelId)
    }

    @Test
    fun requestDisconnectInvalidatesGenerationAndSkipsReconnect() {
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        val connected = host.session.listener ?: error("listener was not attached")
        connected.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))
        host.advance()

        coordinator.requestDisconnect()
        host.advance()
        host.runPendingTeardowns()

        assertFalse(host.sessionGeneration.isActive(1L))
        assertTrue(host.stopSelfRequested)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun networkLossWhileConnectedDrivesRetryableReconnect() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        val connected = host.session.listener ?: error("listener was not attached")
        assertTrue(host.state.value.status.phase == ConnectionPhase.CONNECTED)

        host.network.value = false
        coordinator.onNetworkChanged(false)

        advance(ConnectionLivenessPolicy.DEFAULT_NETWORK_LOSS_GRACE_MS - 1L)
        coordinator.onNetworkChanged(false)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(RecoveryStep.CHECKING, host.state.value.recoveryStep)
        advance(2L)
        assertEquals(RecoveryStep.WAITING_FOR_NETWORK, host.state.value.recoveryStep)

        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertTrue(host.state.value.status.retryable)

        host.network.value = true
        coordinator.onNetworkChanged(true)
        host.advance()

        assertTrue(host.session.connectCalls >= 2)
    }

    @Test fun floatingPttKeepsTheOverlayInListenOnlyWhenReconnectPublishesTheSameChannelBeforeConnected() {
        val lifecycle = beginFloatingPttReconnect(returningChannelId = 42)
        host.advance()
        assertEquals(RecoveryStep.RETURNED, host.state.value.recoveryStep)

        assertEquals(42, host.state.value.snapshot.currentChannelId)
        assertEquals(FloatingPttDecision.Keep, evaluateFloatingPtt(lifecycle))
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)
        assertFalse(lifecycle.canAcceptInput)
    }

    @Test fun floatingPttStaysInListenOnlyThroughAnAutomaticMoveBackToTheOriginalChannel() {
        val lifecycle = beginFloatingPttReconnect(returningChannelId = 1)
        var duringRestore: FloatingPttDecision? = null
        var targetDuringRestore: FloatingPttTarget? = null
        host.session.joinAction = { id ->
            assertEquals(RecoveryStep.RESTORING, host.state.value.recoveryStep)
            duringRestore = evaluateFloatingPtt(lifecycle)
            targetDuringRestore = host.state.value.floatingPttTarget()
            checkNotNull(host.session.listener).onSnapshotChanged(ownChannel(id))
        }
        host.advance()

        assertEquals(RecoveryStep.RETURNED, host.state.value.recoveryStep)
        assertEquals(FloatingPttDecision.Keep, duringRestore)
        assertNull(targetDuringRestore)
        assertEquals(listOf(42 to ""), host.session.joinedChannels)
        assertEquals(42, host.state.value.snapshot.currentChannelId)
        assertEquals(FloatingPttDecision.Keep, evaluateFloatingPtt(lifecycle))
        assertEquals(FloatingPttTalkEligibility.LISTEN_ONLY, lifecycle.talkEligibility)
    }

    @Test fun floatingPttClosesWhenAutomaticMoveBackFailsAndTheChannelReallyChanges() {
        val lifecycle = beginFloatingPttReconnect(returningChannelId = 1)
        host.session.joinAction = { throw IOException("fixture refusal") }
        host.advance()

        assertEquals(RecoveryStep.DIFFERENT, host.state.value.recoveryStep)
        assertEquals(1, host.state.value.snapshot.currentChannelId)
        assertEquals(
            FloatingPttDecision.Close(FloatingPttEventReason.SESSION_OR_CHANNEL_CHANGED),
            evaluateFloatingPtt(lifecycle),
        )
        assertFalse(lifecycle.isActive)
    }

    private fun beginFloatingPttReconnect(returningChannelId: Int): FloatingPttLifecycle {
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        listener.onSnapshotChanged(ownChannel(42))
        val lifecycle = FloatingPttLifecycle()
        assertTrue(lifecycle.arm(checkNotNull(host.state.value.floatingPttTarget())))
        assertTrue(lifecycle.onShown())
        host.onFloatingPttInvalidated = lifecycle::close
        host.network.value = false
        listener.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))
        assertEquals(
            FloatingPttDecision.DowngradeListenOnly(FloatingPttEventReason.ELIGIBILITY_REVOKED),
            evaluateFloatingPtt(lifecycle),
        )
        host.session.connectAction = { checkNotNull(host.session.listener).onSnapshotChanged(ownChannel(returningChannelId)) }
        host.network.value = true
        return lifecycle
    }

    private fun evaluateFloatingPtt(lifecycle: FloatingPttLifecycle): FloatingPttDecision =
        lifecycle.evaluate(
            FloatingPttEnvironment(
                interactive = true,
                keyguardLocked = false,
                overlayAllowed = true,
                notificationsEnabled = true,
                inCallOrRinging = false,
                recordAudioGranted = true,
                foregroundMicActive = true,
            ),
            host.state.value.floatingPttSessionStatus(),
            pressesValid = false,
        )

    @Test
    fun networkLossSurfacesTheWaitingForNetworkMessageWithoutFormattingIt() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.network.value = false
        coordinator.onNetworkChanged(false)
        advancePastDefaultNetworkLossGrace()

        assertEquals(UserMessage.WaitingForNetwork, host.state.value.statusMessage)
    }

    @Test
    fun aReconnectMessageDoesNotOutliveTheStatusThatProducedIt() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.network.value = false
        coordinator.onNetworkChanged(false)
        advancePastDefaultNetworkLossGrace()
        assertEquals(UserMessage.WaitingForNetwork, host.state.value.statusMessage)

        host.network.value = true
        coordinator.onNetworkChanged(true)
        host.advance()

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertNull(host.state.value.statusMessage)
    }

    @Test
    fun losingTheSessionDuringAChannelSwitchReportsNotConnectedRatherThanAnInternalMessage() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)

        // The launched switch has not run yet on the test dispatcher, so
        // dropping the connection first exercises the in-flight race path.
        coordinator.joinChannel(channelId = 42, password = "")
        host.mutableState.value =
            host.mutableState.value.withStatus(ConnectionStatus(ConnectionPhase.DISCONNECTED))
        host.advance()

        assertEquals(UserMessage.NotConnected, host.state.value.channelError)
        assertNull(host.state.value.switchingChannelId)
    }

    @Test(timeout = 5_000)
    fun establishedTransportLossInterruptsAnInFlightChannelMove() {
        connectEstablished()
        var interrupted = false
        host.session.joinAction = {
            checkNotNull(host.session.listener).onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))
            try {
                CountDownLatch(1).await()
            } catch (error: InterruptedException) {
                interrupted = true
                throw error
            }
        }

        coordinator.joinChannel(42, "")
        host.advance()

        assertTrue(interrupted)
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertNull(host.state.value.switchingChannelId)
        assertEquals(1, host.session.closeCalls)
        assertEquals(1, host.session.connectCalls)
        host.network.value = true
        advance(11L)
        assertEquals(2, host.session.connectCalls)
    }

    @Test(timeout = 5_000)
    fun lossDuringAutomaticChannelRestoreCancelsItAndClosesTheSocketBeforeNetworkReturns() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.connectAction = { checkNotNull(host.session.listener).onSnapshotChanged(ownChannel(1)) }
        var interrupted = false
        host.session.joinAction = {
            checkNotNull(host.session.listener).onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))
            try {
                CountDownLatch(1).await()
            } catch (error: InterruptedException) {
                interrupted = true
                throw error
            }
        }

        coordinator.beginConnection(CONFIG.copy(defaultChannelId = 7))
        host.advance()

        assertTrue(interrupted)
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertNull(host.state.value.switchingChannelId)
        assertEquals(1, host.session.closeCalls)
        assertEquals(1, host.session.connectCalls)
        host.session.joinAction = { id -> checkNotNull(host.session.listener).onSnapshotChanged(ownChannel(id)) }
        host.network.value = true
        host.advance()
        assertEquals(2, host.session.connectCalls)
        assertEquals(7, host.state.value.snapshot.currentChannelId)
    }

    @Test
    fun reconnectMutexTimeoutReclaimsAudioWhenTheOldOwnerFinallyUnlocks() {
        connectEstablished()
        assertTrue(host.sessionMutex.tryLock())
        checkNotNull(host.session.listener).onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))

        advance(2_100L)

        assertEquals(UserMessage.PreviousSessionBusy, host.state.value.statusMessage)
        assertEquals(0, host.playbackStops)
        assertEquals(0, host.routingStops)
        host.sessionMutex.unlock()
        host.advance()
        assertEquals(1, host.playbackStops)
        assertEquals(1, host.routingStops)
    }

    @Test(timeout = 5_000)
    fun manualDisconnectInterruptsTheChannelMoveBeforeSubmittingExit() {
        connectEstablished()
        var interrupted = false
        host.session.joinAction = {
            coordinator.requestDisconnect()
            try {
                CountDownLatch(1).await()
            } catch (error: InterruptedException) {
                interrupted = true
                throw error
            }
        }

        coordinator.joinChannel(42, "")
        host.advance()

        assertTrue(interrupted)
        assertEquals(1, host.session.boundedDisconnectCalls)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun terminalFailureStopsForegroundAndRequestsStopSelf() {
        host.session.connectAction = { error("boom") }
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.runPendingTeardowns()

        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertTrue(host.stopSelfRequested)
        assertTrue(host.removeForegroundNotificationCalls >= 1)
    }

    @Test
    fun captureReleaseFailureAbortsManualAttemptUntilInputCanBeReleased() {
        host.microphoneStopAction = { error("fixture capture still held") }
        assertTrue(coordinator.beginConnection(CONFIG))
        host.advance()
        host.runPendingTeardowns()

        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.MicrophoneFailed("IllegalStateException"), host.state.value.statusMessage)
        assertFalse(host.state.value.status.retryable)
        assertEquals(0, host.identityCalls)
        assertEquals(0, host.session.connectCalls)
        assertEquals(1, host.timeline.count { it == "stopMicrophone" })
        assertEquals(1, host.playbackStops)
        assertEquals(1, host.routingStops)
        assertTrue(host.stopSelfRequested)

        host.microphoneStopAction = {}
        connectEstablished()
    }

    @Test
    fun captureReleaseFailureEndsRecoveryWithoutOpeningAnotherSession() {
        connectEstablished()
        host.microphoneStopAction = { error("fixture capture still held") }
        host.network.value = false
        coordinator.onNetworkChanged(false)
        advancePastDefaultNetworkLossGrace()
        host.advance()
        host.runPendingTeardowns()
        host.network.value = true
        coordinator.onNetworkChanged(true)
        advance(100L)

        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.MicrophoneFailed("IllegalStateException"), host.state.value.statusMessage)
        assertEquals(1, host.session.connectCalls)
        assertEquals(1, host.routingStops)
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun playbackReleaseFailureEndsRecoveryAndRetainsTheRouteUntilRetry() {
        connectEstablished()
        host.playbackStopAction = { error("fixture playback still held") }
        host.network.value = false
        coordinator.onNetworkChanged(false)
        advancePastDefaultNetworkLossGrace()
        host.advance()

        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals("IllegalStateException", host.state.value.status.detail)
        assertEquals(1, host.session.connectCalls)
        assertEquals(0, host.routingStops)
        assertFalse(host.sessionMutex.isLocked)

        host.playbackStopAction = {}
        host.network.value = true
        coordinator.onNetworkChanged(true)
        connectEstablished()
        assertEquals(2, host.session.connectCalls)
        assertEquals(1, host.routingStops)
    }

    @Test
    fun terminalAudioCleanupCannotOverwriteAConnectRegisteredWhileItWasStopping() {
        host.session.connectAction = { error("first attempt failed") }
        host.playbackStopAction = {
            host.playbackStopAction = {}
            host.session.connectAction = {}
            coordinator.beginConnection(CONFIG.copy(port = 9988))
        }
        coordinator.beginConnection(CONFIG)
        host.advance()

        assertFalse("old terminal cleanup stopped a newer request", host.stopSelfRequested)
        assertEquals(ConnectionPhase.CONNECTING, host.state.value.status.phase)
        assertEquals("example.invalid:9988", host.state.value.serverLabel)
    }

    @Test
    fun queuedTerminalTeardownCannotStopANewerConnect() {
        host.session.connectAction = { error("first attempt failed") }
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertFalse(host.stopSelfRequested)

        host.session.connectAction = {}
        coordinator.beginConnection(CONFIG.copy(port = 9988))
        host.runPendingTeardowns()
        host.advance()

        assertFalse(host.stopSelfRequested)
        assertEquals(0, host.removeForegroundNotificationCalls)
        assertEquals(ConnectionPhase.CONNECTING, host.state.value.status.phase)
    }

    @Test
    fun duplicateDefaultNetworkCallbacksDoNotForceReconnect() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        val connectsAfterSuccess = host.session.connectCalls

        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        host.advance()

        assertEquals(connectsAfterSuccess, host.session.connectCalls)
        assertEquals(0, host.session.livenessCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aPendingNetworkIdentityIsNeverTreatedAsLoss() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()
        val connectsAfterSuccess = host.session.connectCalls

        coordinator.onNetworkChanged(
            DefaultNetworkState(isPending = true, networkKey = "network-2", generation = 2L),
        )
        host.advance()

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(connectsAfterSuccess, host.session.connectCalls)
        assertEquals(0, host.session.livenessCalls)
    }

    @Test
    fun aConfirmedNetworkSwitchKeepsASilentButAliveSession() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()

        // No voice frames at all: the control round trip, not audio, decides liveness.
        host.session.livenessResult = true
        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()

        assertEquals(1, host.session.livenessCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.connectCalls)
    }

    @Test
    fun localCommandContentionOnSwitchDoesNotRetireALiveTransport() {
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        connectEstablished()
        host.session.detailedLiveness = LivenessProbeResult.NOT_SUBMITTED

        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()
        advance(101L)
        host.advance()

        assertEquals(RecoveryStep.UNVERIFIED, host.state.value.recoveryStep)
        assertEquals(2, host.session.livenessCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.connectCalls)
        assertEquals(0, host.session.closeCalls)
    }

    @Test
    fun aBriefDefaultNetworkGapInEitherDirectionKeepsTheSameLiveSession() {
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        listener.onSnapshotChanged(SessionSnapshot.Empty.copy(ownClientId = 57))
        val closeCalls = host.session.closeCalls
        val playbackStops = host.playbackStops

        for (generation in 2L..3L) {
            host.network.value = false
            coordinator.onNetworkChanged(DefaultNetworkState(generation = generation - 1L))
            advance(116L)
            assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
            assertEquals(57, host.state.value.snapshot.ownClientId)

            coordinator.onNetworkChanged(DefaultNetworkState(isPending = true, generation = generation))
            host.network.value = true
            coordinator.onNetworkChanged(availableNetwork(generation))
            advancePastDefaultNetworkLossGrace()

            assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
            assertEquals(57, host.state.value.snapshot.ownClientId)
            assertSame(listener, host.session.listener)
            assertEquals(1, host.session.connectCalls)
            assertEquals(closeCalls, host.session.closeCalls)
            assertEquals(playbackStops, host.playbackStops)
        }
        assertEquals(2, host.session.livenessCalls)
        assertTrue(host.connectionFailures.isEmpty())
    }

    @Test
    fun aMultiSecondWifiToCellularHandoffGapKeepsTheSameLiveSession() {
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        listener.onSnapshotChanged(SessionSnapshot.Empty.copy(ownClientId = 84))

        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(generation = 1))
        advance(4_000L)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(84, host.state.value.snapshot.ownClientId)

        coordinator.onNetworkChanged(DefaultNetworkState(isPending = true, generation = 2))
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(2))
        advancePastDefaultNetworkLossGrace()

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(84, host.state.value.snapshot.ownClientId)
        assertSame(listener, host.session.listener)
        assertEquals(1, host.session.connectCalls)
        assertEquals(1, host.session.livenessCalls)
        assertTrue(host.connectionFailures.isEmpty())
    }

    @Test
    fun anExitDuringTheDefaultNetworkGapCancelsThePendingLoss() {
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(generation = 1))
        advance(116L)

        coordinator.requestExit(ExitTrigger.USER_DISCONNECT)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(2))
        advancePastDefaultNetworkLossGrace()

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(0, host.session.livenessCalls)
        assertEquals(1, host.session.connectCalls)
        assertTrue(host.connectionFailures.isEmpty())
    }

    @Test
    fun aRealTransportFailureIsNotHiddenByTheDefaultNetworkGrace() {
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(generation = 1))
        advance(116L)

        val transportFailure = ConnectionStatus(ConnectionPhase.ERROR, "fixture transport failure", retryable = true)
        listener.onStatusChanged(transportFailure)
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        advancePastDefaultNetworkLossGrace()

        assertEquals(listOf(transportFailure), host.connectionFailures)
        assertEquals(1, host.session.connectCalls)
    }

    @Test
    fun aConfirmedNetworkSwitchWithoutAHealthyProbeDrivesReconnect() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.session.livenessResult = false
        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()

        assertEquals(1, host.session.livenessCalls)
        assertEquals(
            ConnectionLivenessPolicy.NETWORK_SWITCH_UNVERIFIED_DETAIL,
            host.connectionFailures.last().detail,
        )
        assertTrue(host.session.connectCalls >= 2)
    }

    @Test
    fun aLivenessProbeCannotResurrectASessionAfterTheUserDisconnects() {
        val gate = CompletableDeferred<Unit>()
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.session.livenessResult = false
        host.session.livenessGate = { gate.await() }
        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()
        assertEquals(1, host.session.livenessCalls)

        coordinator.requestDisconnect()
        host.advance()
        val connectsBeforeRelease = host.session.connectCalls

        gate.complete(Unit)
        host.advance()

        assertNull(host.state.value.recoveryStep)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertTrue(host.sessionGeneration.isDisconnectRequested)
        assertEquals(connectsBeforeRelease, host.session.connectCalls)
        assertTrue(
            host.connectionFailures.none {
                it.detail == ConnectionLivenessPolicy.NETWORK_SWITCH_UNVERIFIED_DETAIL
            },
        )
    }

    @Test
    fun aStaleProbeFromAnEarlierSwitchCannotEndAHealthyNewerSwitch() {
        val gate = CompletableDeferred<Unit>()
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()

        // Switch to B: its probe hangs and is set to fail once released.
        host.session.livenessResult = false
        host.session.livenessGate = { gate.await() }
        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()
        assertEquals(RecoveryStep.CHECKING, host.state.value.recoveryStep)
        assertEquals(1, host.session.livenessCalls)

        // Switch again to C: its probe answers immediately and must survive.
        host.session.livenessGate = null
        host.session.livenessResult = true
        coordinator.onNetworkChanged(availableNetwork(generation = 3L))
        host.advance()

        gate.complete(Unit)
        host.advance()

        assertEquals(RecoveryStep.STILL_CONNECTED, host.state.value.recoveryStep)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.connectCalls)
        assertTrue(host.connectionFailures.isEmpty())
    }

    @Test
    fun staleConnectedCallbacksDoNotFireTheSuccessHook() {
        host.session.emittedStatusOnConnect = null
        coordinator.beginConnection(CONFIG)
        host.advance()
        val firstListener = host.session.listener ?: error("listener was not attached")

        coordinator.beginConnection(CONFIG)
        host.advance()

        firstListener.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))

        assertTrue(host.connectionSucceeded.isEmpty())
    }

    @Test
    fun aBlockedPendingNetworkWaitsWithoutKeepingAnEstablishedSession() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(isPending = true, isBlocked = true, networkKey = "blocked", generation = 2L))
        host.advance()
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertEquals(UserMessage.WaitingForNetwork, host.state.value.statusMessage)
    }

    @Test
    fun aNonRespondingProbeExpiresWithinItsBudget() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(generation = 1L))
        coordinator.beginConnection(CONFIG)
        host.advance()
        val neverAnswered = CompletableDeferred<Unit>()
        host.session.livenessGate = { neverAnswered.await() }
        coordinator.onNetworkChanged(availableNetwork(generation = 2L))
        host.advance()
        host.testScope.advanceTimeBy(ConnectionLivenessPolicy.PROBE_TIMEOUT_MS + 100L)
        assertTrue(host.connectionFailures.any { it.detail == ConnectionLivenessPolicy.NETWORK_SWITCH_UNVERIFIED_DETAIL })
        assertTrue(host.session.connectCalls >= 2)
    }

    @Test
    fun connectionSucceededHookReceivesTheConnectedConfig() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()

        assertEquals(listOf(CONFIG), host.connectionSucceeded)
    }

    @Test
    fun connectionFailureHookReportsTheActingFailure() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.network.value = false
        coordinator.onNetworkChanged(false)
        advancePastDefaultNetworkLossGrace()

        val failure = host.connectionFailures.last()
        assertEquals(ConnectionPhase.DISCONNECTED, failure.phase)
        assertEquals(ConnectionLivenessPolicy.NETWORK_LOST_DETAIL, failure.detail)
        assertTrue(failure.retryable)
    }

    @Test
    fun connectionAttemptHookReportsEveryAttempt() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()

        assertEquals(listOf(false), host.connectionAttempts)
    }

    @Test
    fun nextConnectAfterDegradedExitFailsBoundedlyWhenMutexStaysHeldWithoutPreemptingAudioAndAllowsRetry() {
        connectEstablished()
        assertTrue(host.sessionMutex.tryLock())

        coordinator.requestDisconnect()
        // Exceed both the 2s exit budget and the 500ms exit cleanup mutex wait.
        advance(2_600L)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(0, host.playbackStops)
        assertEquals(0, host.routingStops)

        val captureStopsBeforeConnect = host.timeline.count { it == "stopMicrophone" }
        val routingStartsBeforeConnect = host.routingStarts
        val playbackStartsBeforeConnect = host.playbackStarts
        val identityCallsBeforeConnect = host.identityCalls
        val sessionConnectsBeforeConnect = host.session.connectCalls

        assertTrue(coordinator.beginConnection(CONFIG))
        assertEquals(ConnectionPhase.CONNECTING, host.state.value.status.phase)
        advance(1_000L)
        assertEquals(ConnectionPhase.CONNECTING, host.state.value.status.phase)

        // Past the 2s sessionMutex acquire budget: must fail clearly without preempting the lock or audio.
        advance(1_100L)
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.PreviousSessionBusy, host.state.value.statusMessage)
        assertFalse(host.state.value.status.retryable)
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
        assertEquals(captureStopsBeforeConnect, host.timeline.count { it == "stopMicrophone" })
        assertEquals(routingStartsBeforeConnect, host.routingStarts)
        assertEquals(playbackStartsBeforeConnect, host.playbackStarts)
        assertEquals(identityCallsBeforeConnect, host.identityCalls)
        assertEquals(sessionConnectsBeforeConnect, host.session.connectCalls)
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)

        // Once the stuck operation unlocks sessionMutex, lingering audio is reclaimed and manual retry succeeds.
        host.sessionMutex.unlock()
        host.advance()
        assertEquals(1, host.playbackStops)
        assertEquals(1, host.routingStops)

        connectEstablished()
        assertEquals(sessionConnectsBeforeConnect + 1, host.session.connectCalls)
    }

    @Test
    fun degradedAudioReclaimKeepsTheRouteUntilPlaybackRetires() {
        connectEstablished()
        assertTrue(host.sessionMutex.tryLock())

        coordinator.requestDisconnect()
        advance(2_600L)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)

        host.sessionMutex.unlock()
        host.playbackStopAction = { error("fixture playback stop failure") }
        val connectsBeforeRetry = host.session.connectCalls

        assertTrue(coordinator.beginConnection(CONFIG))
        host.advance()

        assertFalse(host.sessionMutex.isLocked)
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals("IllegalStateException", host.state.value.status.detail)
        assertFalse(host.state.value.status.retryable)
        assertEquals(IdentityUseState.IDLE, identityGate.state.value)
        assertEquals(connectsBeforeRetry, host.session.connectCalls)
        assertEquals(0, host.routingStops)
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)

        // Deferred cleanup stays pending across failure, so clearing the playback fault lets the retry finish cleanup and connect.
        host.playbackStopAction = {}
        val stopsBeforeSecondRetry = host.playbackStops
        connectEstablished()
        assertEquals(stopsBeforeSecondRetry + 1, host.playbackStops)
        assertEquals(1, host.routingStops)
        assertEquals(connectsBeforeRetry + 1, host.session.connectCalls)
    }

    private fun availableNetwork(generation: Long) =
        DefaultNetworkState(
            isAvailable = true,
            networkKey = "network-$generation",
            generation = generation,
        )

    @Test fun aNonCooperativeOldNetworkProbeCannotEndTheHealthyReplacementNetwork() {
        val gate = CompletableDeferred<Unit>()
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(1))
        coordinator.beginConnection(CONFIG)
        host.advance()
        try {
            host.session.livenessResult = false
            host.session.livenessGate = { withContext(NonCancellable) { gate.await() } }
            coordinator.onNetworkChanged(availableNetwork(2))
            host.advance()
            assertEquals(1, host.session.livenessCalls)
            host.session.livenessGate = null
            host.session.livenessResult = true
            coordinator.onNetworkChanged(availableNetwork(3))
            host.advance()
            assertEquals(2, host.session.livenessCalls)
            gate.complete(Unit)
            host.advance()
            assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
            assertEquals(1, host.session.connectCalls)
            assertTrue(host.connectionFailures.isEmpty())
        } finally {
            gate.complete(Unit)
        }
    }

    @Test fun aCancelledSwitchProbeRetainsIdentityOwnershipUntilItsRealCompletion() {
        val gate = CompletableDeferred<Unit>()
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        try {
            host.session.livenessGate = { withContext(NonCancellable) { gate.await() } }
            coordinator.onNetworkChanged(availableNetwork(2))
            host.advance()
            assertEquals(1, host.session.livenessCalls)
            coordinator.requestDisconnect()
            host.advance()
            assertEquals(IdentityUseState.CONNECTION, identityGate.state.value)
            assertNull(identityGate.beginMaintenance())
            gate.complete(Unit)
            host.advance()
            assertEquals(IdentityUseState.IDLE, identityGate.state.value)
        } finally {
            gate.complete(Unit)
            host.advance()
        }
    }

    @Test fun terminalCallbackDuringTransportObservationWinsWithoutRetryOrDuplicateLoss() {
        connectEstablished()
        host.session.transportConnected = false
        host.session.transportReadAction = {
            host.session.transportReadAction = {}
            host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = false))
        }
        host.testScope.advanceTimeBy(1001)
        host.runPendingTeardowns()
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.connectCalls)
        assertEquals(0, host.transportDisconnects)
        assertEquals(1, host.connectionFailures.size)
        assertFalse(host.connectionFailures.single().retryable)
    }

    @Test fun taskRemovalDuringClockObservationCannotRecordAStaleGapOrRestart() {
        connectEstablished()
        host.clockAction = {
            host.clockAction = {}
            coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        }
        host.nowMs = 30000
        host.testScope.advanceTimeBy(1001)
        host.advance()
        host.runPendingTeardowns()
        assertTrue(host.watchGaps.isEmpty())
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.connectCalls)
        assertEquals(0, host.transportDisconnects)
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun silentTransportCloseStartsRecoveryWithoutNetworkChange() {
        host.network.value = false // Keep recovery waiting so it cannot obscure the failure.
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)

        host.session.transportConnected = false
        host.testScope.advanceTimeBy(1_001L)

        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertTrue(host.state.value.status.retryable)
        assertEquals(1, host.transportDisconnects)
        assertEquals(0, host.session.livenessCalls)
        assertEquals(1, host.session.connectCalls)
        assertEquals(1, host.microphoneStops)
        assertTrue(host.playbackStops >= 1)
        host.testScope.advanceTimeBy(31_000L)
        assertEquals(1, host.transportDisconnects)
    }

    @Test
    fun healthyOrUnknownTransportDoesNotProbeOrReconnectAnIdleChannel() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.testScope.advanceTimeBy(31_000L)
        host.session.transportConnected = true
        host.testScope.advanceTimeBy(31_000L)

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(0, host.transportDisconnects)
        assertEquals(0, host.session.livenessCalls)
        assertEquals(1, host.session.connectCalls)
    }

    @Test
    fun disconnectBeforeTransportPollDoesNotRestartOrRecordAStaleFailure() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.session.transportConnected = false
        coordinator.requestDisconnect()
        host.testScope.advanceTimeBy(1_001L)

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(0, host.transportDisconnects)
        assertEquals(1, host.session.connectCalls)
    }

    @Test
    fun disconnectDuringTransportReadDiscardsTheObservedFailure() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.session.transportReadAction = {
            host.session.transportReadAction = {}
            coordinator.requestDisconnect()
        }
        host.session.transportConnected = false
        host.testScope.advanceTimeBy(1_001L)

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(0, host.transportDisconnects)
        assertTrue(host.connectionFailures.isEmpty())
    }

    @Test
    fun pendingServerDisconnectRetainsTerminalCallbackSemantics() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        // The protocol masks its closed socket until the kick/ban callback arrives.
        host.session.transportConnected = null
        host.testScope.advanceTimeBy(1_001L)
        host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = false))
        host.advance()
        host.runPendingTeardowns()

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(0, host.transportDisconnects)
        assertEquals(1, host.session.connectCalls)
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun silentLossIsReportedOnceAndAHealthyReplacementSurvives() {
        val lost =
            FakeSession().apply {
                transportConnected = true
                emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
            }
        val healthy =
            FakeSession().apply {
                transportConnected = true
                emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
            }
        var factories = 0
        coordinator = ConnectionCoordinator(host) { if (factories++ == 0) lost else healthy }
        host.network.value = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        lost.transportConnected = false
        host.testScope.advanceTimeBy(32_000L)

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(1, host.transportDisconnects)
        assertEquals(1, lost.connectCalls)
        assertEquals(1, healthy.connectCalls)
        assertEquals(1, host.manualSessionStarts)
        assertEquals(ConnectionLivenessPolicy.TRANSPORT_LOST_DETAIL, host.connectionFailures.single().detail)
    }

    @Test
    fun watchExecutionGapIsReportedOnceWithIntegerSeconds() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)

        host.nowMs = 5_000L
        host.testScope.advanceTimeBy(1_001L)
        assertTrue(host.watchGaps.isEmpty())

        host.nowMs = 16_000L
        host.testScope.advanceTimeBy(1_001L)
        assertEquals(listOf(11L), host.watchGaps)

        repeat(5) {
            host.nowMs += 1_000L
            host.testScope.advanceTimeBy(1_001L)
        }

        assertEquals(listOf(11L), host.watchGaps)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(0, host.transportDisconnects)
    }

    @Test
    fun aBackwardsClockReadingIsNotReportedAsAGap() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.nowMs = 1_000L
        host.testScope.advanceTimeBy(1_001L)
        host.nowMs = 400L
        host.testScope.advanceTimeBy(1_001L)
        host.nowMs = 1_400L
        host.testScope.advanceTimeBy(1_001L)

        assertTrue(host.watchGaps.isEmpty())
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aGapFromAReplacedListenerIsNotRecorded() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()

        host.clockAction = {
            host.clockAction = {}
            coordinator.requestDisconnect()
        }
        host.nowMs = 30_000L
        host.testScope.advanceTimeBy(1_001L)

        assertTrue(host.watchGaps.isEmpty())
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aNewSessionWatchStartsWithAFreshGapBaseline() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        host.session.transportConnected = true
        coordinator.beginConnection(CONFIG)
        host.advance()
        coordinator.requestDisconnect()
        host.advance()

        host.nowMs = 600_000L
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)

        host.nowMs += 1_000L
        host.testScope.advanceTimeBy(1_001L)
        assertTrue(host.watchGaps.isEmpty())
    }

    @Test
    fun aTaskRemovalExitNotifiesAndReleasesTheSessionBeforeAudioCleanup() {
        connectEstablished()

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        // Voice was detached synchronously; server notification must not wait
        // for potentially slow native audio cleanup.
        assertEquals(listOf("disconnectBounded", "close", "stopMicrophone"), host.timeline)
        assertEquals(1, host.session.boundedDisconnectCalls)
        assertEquals("Task removed", host.session.boundedDisconnectReason)
        assertTrue(host.session.voiceSourceDetached)
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun captureCleanupDoesNotReduceTheProtocolExitBudget() {
        connectEstablished()
        host.microphoneStopAction = { host.nowMs += 500L }

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        assertEquals(EXIT_BUDGET_MS, host.session.boundedDisconnectBudgetMs)
    }

    @Test
    fun captureReleaseFailureDoesNotSkipRemainingExitCleanup() {
        connectEstablished()
        host.microphoneStopAction = { error("fixture capture still held") }

        coordinator.requestDisconnect()
        host.advance()
        host.runPendingTeardowns()

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(1, host.session.closeCalls)
        assertTrue(host.timeline.count { it == "stopMicrophone" } >= 2)
        assertEquals(1, host.playbackStops)
        assertEquals(1, host.routingStops)
        assertTrue(host.diagnostics.contains(DiagnosticEventKind.EXIT_CLEANUP_FAILED))
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun audioCleanupThatConsumesTheBudgetDoesNotSkipTheProtocolExit() {
        connectEstablished()
        host.microphoneStopAction = { host.nowMs += EXIT_BUDGET_MS }

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        assertEquals(1, host.session.boundedDisconnectCalls)
        assertTrue(host.diagnostics.contains(DiagnosticEventKind.EXIT_SERVER_CONFIRMED))
        assertEquals(1, host.session.closeCalls)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertTrue("timeout left the playback resources running", host.playbackStops > 0)
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun aConfirmedExitReportsSendingAndConfirmationSeparately() {
        connectEstablished()
        host.session.boundedDisconnectOutcome = DisconnectOutcome.SERVER_CONFIRMED

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        assertEquals(
            listOf(
                DiagnosticEventKind.EXIT_STARTED,
                DiagnosticEventKind.EXIT_REQUEST_SENT,
                DiagnosticEventKind.EXIT_SERVER_CONFIRMED,
            ),
            host.diagnostics,
        )
    }

    @Test
    fun aLostConfirmationIsReportedAsTimedOutAndNeverAsConfirmed() {
        connectEstablished()
        host.session.boundedDisconnectOutcome = DisconnectOutcome.TIMED_OUT

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        assertTrue(host.diagnostics.contains(DiagnosticEventKind.EXIT_TIMED_OUT))
        assertFalse(host.diagnostics.contains(DiagnosticEventKind.EXIT_SERVER_CONFIRMED))
        assertEquals(1, host.session.closeCalls)
    }

    @Test
    fun repeatedExitRequestsSendOneLeaveCommandAndStayIdempotent() {
        connectEstablished()

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        coordinator.requestExit(ExitTrigger.USER_DISCONNECT)
        host.advance()

        assertEquals(1, host.session.boundedDisconnectCalls)
        assertEquals(1, host.session.closeCalls)
        assertEquals(1, host.pendingTeardowns.size)
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)
        assertEquals(1, host.removeForegroundNotificationCalls)
    }

    @Test
    fun anExitedSessionCannotBeRevivedByItsOldListener() {
        connectEstablished()
        val stale = host.session.listener ?: error("listener was not attached")
        val attemptsBefore = host.connectionAttempts.size

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        stale.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))
        stale.onSnapshotChanged(SessionSnapshot.Empty)
        stale.onVoiceFrame(VOICE_FRAME)

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(attemptsBefore, host.connectionAttempts.size)
        assertEquals(0, host.submittedVoiceFrames)
    }

    @Test
    fun emptyTransportMarkersAreExcludedFromBothAudioAndSessionCounters() {
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        listener.onVoiceFrame(VOICE_FRAME.copy(encodedData = byteArrayOf()))
        assertEquals(0, host.submittedVoiceFrames)
        assertEquals(0L, host.diagnosticsRecorder.snapshot().voiceFramesReceived)
        assertEquals(0L, host.diagnosticsRecorder.snapshot().voiceFramesDropped)
        listener.onVoiceFrame(VOICE_FRAME.copy(encodedData = byteArrayOf(1)))
        assertEquals(1, host.submittedVoiceFrames)
    }

    @Test
    fun nonFatalVoicePacketReadFailureRecordsDiagnosticAndKeepsSessionConnected() {
        connectEstablished()
        val listener = host.session.listener ?: error("listener was not attached")

        repeat(20) { index ->
            listener.onVoicePacketReadFailure(VoicePacketReadFailureReason.INVALID_LENGTH, reportDiagnostic = index < 3)
        }
        host.advance()

        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertTrue(
            host.diagnosticCodes.contains(
                DiagnosticEventKind.VOICE_PACKET_READ_FAILED to VoicePacketReadFailureReason.INVALID_LENGTH.diagnosticCode,
            ),
        )
        assertEquals(20L, host.diagnosticsRecorder.snapshot().voiceFramesDropped)
        assertEquals(3, host.diagnosticCodes.count { it.first == DiagnosticEventKind.VOICE_PACKET_READ_FAILED })
        assertEquals(1, host.diagnosticCodes.count { it.first == DiagnosticEventKind.VOICE_RECEIVE_STALLED })
        assertEquals(VoicePacketReadFailureReason.INVALID_LENGTH, host.diagnosticsRecorder.snapshot().voiceReceiveWarning)
        listener.onVoiceFrame(VOICE_FRAME.copy(encodedData = byteArrayOf()))
        assertEquals(VoicePacketReadFailureReason.INVALID_LENGTH, host.diagnosticsRecorder.snapshot().voiceReceiveWarning)
        listener.onVoiceFrame(VOICE_FRAME)
        assertNull(host.diagnosticsRecorder.snapshot().voiceReceiveWarning)
        listener.onVoicePacketReadFailure(VoicePacketReadFailureReason.UNSUPPORTED_CODEC)
        assertEquals(VoicePacketReadFailureReason.UNSUPPORTED_CODEC, host.diagnosticsRecorder.snapshot().voiceReceiveWarning)
        listener.onSnapshotChanged(ownChannel(72))
        assertNull(host.diagnosticsRecorder.snapshot().voiceReceiveWarning)
        assertEquals(20L, host.diagnosticsRecorder.snapshot().voicePacketReadFailures)
        assertEquals(1L, host.diagnosticsRecorder.snapshot().unsupportedVoiceFrames)

        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()
        val countAfterExit = host.diagnosticCodes.count { it.first == DiagnosticEventKind.VOICE_PACKET_READ_FAILED }

        listener.onVoicePacketReadFailure(VoicePacketReadFailureReason.INVALID_FLAGS)
        host.advance()
        assertEquals(countAfterExit, host.diagnosticCodes.count { it.first == DiagnosticEventKind.VOICE_PACKET_READ_FAILED })
    }

    @Test
    fun networkRecoveryAfterAnExitDoesNotRestartTheSession() {
        connectEstablished()
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()
        val attemptsBefore = host.connectionAttempts.size

        host.network.value = false
        coordinator.onNetworkChanged(false)
        host.network.value = true
        coordinator.onNetworkChanged(true)
        host.advance()

        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
        assertEquals(attemptsBefore, host.connectionAttempts.size)
    }

    @Test
    fun aQueuedExitTeardownCannotStopASessionThatANewerRequestOwns() {
        connectEstablished()
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()
        assertEquals(1, host.pendingTeardowns.size)

        // The user reopens and connects before the queued main-thread teardown runs.
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.runPendingTeardowns()

        assertFalse(host.stopSelfRequested)
        assertEquals(0, host.removeForegroundNotificationCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test
    fun watchTicksDelegateToTickScopedDiagnosticsRefresh() {
        connectEstablished()
        val unconditionalBefore = host.diagnosticsRefreshes
        val ticksBefore = host.diagnosticsTickRefreshes

        advance(3_500L)

        assertEquals(unconditionalBefore, host.diagnosticsRefreshes)
        assertTrue("Expected watch ticks during 3.5s connected window", host.diagnosticsTickRefreshes - ticksBefore >= 3)
    }

    @Test
    fun anOldExitTeardownCannotStopANewerExitThatIsStillRunning() {
        connectEstablished()
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()
        val oldTeardown = host.pendingTeardowns.single()

        // Reconnect, then disconnect again while the second exit is still waiting
        // for its confirmation.
        coordinator.beginConnection(CONFIG)
        host.advance()
        val gate = CompletableDeferred<Unit>()
        host.session.boundedDisconnectGate = { gate.await() }
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        oldTeardown.invoke()

        assertFalse("an old exit stopped the service under a newer exit", host.stopSelfRequested)

        gate.complete(Unit)
        host.advance()
        host.runPendingTeardowns()
        assertTrue(host.stopSelfRequested)
    }

    @Test
    fun destructionReleasesLocallyWithoutSendingAnExitCommand() {
        connectEstablished()

        coordinator.close()

        assertEquals(0, host.session.boundedDisconnectCalls)
        assertEquals(1, host.session.closeCalls)
        assertFalse(host.sessionGeneration.isActive(1L))
    }

    @Test
    fun cancelingANewRequestWhileThePreviousExitRunsStillFinishesTheLatestExit() {
        connectEstablished()
        val gate = CompletableDeferred<Unit>()
        host.session.boundedDisconnectGate = { gate.await() }
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()

        coordinator.beginConnection(CONFIG)
        host.advance()
        coordinator.requestDisconnect()
        gate.complete(Unit)
        host.advance()
        host.runPendingTeardowns()

        assertEquals(1, host.session.boundedDisconnectCalls)
        assertTrue("the latest exit lost its teardown owner", host.stopSelfRequested)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aQueuedTeardownIsInvalidAfterCoordinatorDestruction() {
        connectEstablished()
        coordinator.requestExit(ExitTrigger.TASK_REMOVED)
        host.advance()
        coordinator.close()
        host.runPendingTeardowns()

        assertFalse(host.stopSelfRequested)
        assertEquals(0, host.removeForegroundNotificationCalls)
    }

    @Test
    fun chatReceiveSendReconnectAndManualExitStayInOneOwnedScope() {
        connectEstablished()
        host.network.value = true
        val oldListener = checkNotNull(host.session.listener)
        val snapshot =
            SessionSnapshot(
                ownClientId = 7,
                participants =
                    listOf(
                        Ts3Participant(7, 10, "Fixture", false, false, false),
                    ),
            )
        oldListener.onSnapshotChanged(snapshot)
        oldListener.onTextMessage(Ts3TextEvent(TextTargetMode.CHANNEL, null, 8, null, "Fixture", "incoming"))
        chat.updateDraft("outgoing")
        chat.submit()
        host.advance()
        assertEquals(listOf("outgoing"), host.session.textBodies)
        assertEquals(TextSendOutcome.Accepted, chat.state.value.messages.last().outcome)
        chat.updateDraft("keep draft")

        oldListener.onStatusChanged(ConnectionStatus(ConnectionPhase.ERROR, retryable = true))
        assertFalse(chat.state.value.canSend)
        assertEquals("keep draft", chat.state.value.draft)
        host.advance()
        advance(1_001L)
        host.advance()
        val replacement = checkNotNull(host.session.listener)
        assertTrue(replacement !== oldListener)
        replacement.onSnapshotChanged(snapshot)
        oldListener.onTextMessage(Ts3TextEvent(TextTargetMode.CHANNEL, null, 8, null, "Fixture", "stale"))
        assertFalse(chat.state.value.messages.any { it.body == "stale" })
        assertTrue(chat.state.value.canSend)
        coordinator.requestDisconnect()
        assertTrue(chat.state.value.messages.isEmpty())
        assertEquals("", chat.state.value.draft)
        assertEquals(null, chat.state.value.scope)
    }

    @Test
    fun waitingChatDoesNotOwnSessionMutexOrDelayDisconnectAndTerminalClear() {
        connectEstablished()
        checkNotNull(host.session.listener).onSnapshotChanged(
            SessionSnapshot(
                ownClientId = 7,
                participants =
                    listOf(
                        Ts3Participant(7, 10, "Fixture", false, false, false),
                    ),
            ),
        )
        val response = CompletableDeferred<TextSendOutcome>()
        host.session.textGate = { response.await() }
        chat.updateDraft("pending")
        chat.submit()
        host.advance()
        assertFalse(host.sessionMutex.isLocked)
        coordinator.requestDisconnect()
        assertTrue(chat.state.value.messages.isEmpty())
        host.advance()
        assertEquals(1, host.session.boundedDisconnectCalls)
        response.complete(TextSendOutcome.Accepted)
        host.advance()
        assertTrue(chat.state.value.messages.isEmpty())
    }

    @Test
    fun privateChatUsesSnapshotIdentityAndManualExitClearsAllConversations() {
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        val peer = Ts3Participant(8, 10, "Fixture peer", false, false, false, "fixture-peer")
        val snapshot = SessionSnapshot(ownClientId = 7, participants = listOf(peer))
        listener.onSnapshotChanged(snapshot)
        assertTrue(chat.openPrivate(8))
        chat.updateDraft("private outgoing")
        chat.submit()
        host.advance()
        assertEquals(listOf(TextTarget.Private(8, "fixture-peer")), host.session.textTargets)
        listener.onTextMessage(Ts3TextEvent(TextTargetMode.PRIVATE, 7, 8, "fixture-peer", "Fixture peer", "private inbound"))
        assertEquals("private inbound", chat.state.value.messages.last().body)
        listener.onPoke(io.github.ts3mobile.protocol.Ts3PokeEvent(8, "fixture-peer", "Fixture peer", "poke inbound"))
        assertEquals("poke inbound", chat.state.value.pokeNotice?.body)
        listener.onSnapshotChanged(snapshot.copy(participants = listOf(peer.copy(uniqueIdentifier = "replacement"))))
        chat.updateDraft("do not misdeliver")
        assertFalse(chat.state.value.canSend)
        chat.submit()
        host.advance()
        assertEquals(1, host.session.textBodies.size)
        coordinator.requestDisconnect()
        assertEquals(1, chat.state.value.conversations.size)
        assertTrue(chat.state.value.messages.isEmpty())
        assertEquals(null, chat.state.value.scope)
        listener.onPoke(io.github.ts3mobile.protocol.Ts3PokeEvent(8, "fixture-peer", "Fixture peer", "stale poke"))
        assertEquals(null, chat.state.value.pokeNotice)
    }

    @Test(timeout = 5_000)
    fun slowSnapshotNotificationDoesNotBlockVoiceAdmission() {
        connectEstablished()
        val listener = checkNotNull(host.session.listener)
        val notificationStarted = CountDownLatch(1)
        val releaseNotification = CountDownLatch(1)
        host.notificationAction = {
            notificationStarted.countDown()
            check(releaseNotification.await(3, SECONDS))
        }
        val publish = FutureTask { listener.onSnapshotChanged(SessionSnapshot.Empty) }
        Thread(publish, "Snapshot Test").apply { isDaemon = true }.start()
        try {
            assertTrue(notificationStarted.await(2, SECONDS))
            val voice = FutureTask { listener.onVoiceFrame(VOICE_FRAME) }
            Thread(voice, "Voice Test").apply { isDaemon = true }.start()
            voice.get(1, SECONDS)
            assertEquals(1, host.submittedVoiceFrames)
        } finally {
            releaseNotification.countDown()
            publish.get(2, SECONDS)
        }
    }

    @Test
    fun incomingVoiceChatAndPokeAreAcceptedAsSoonAsTheSessionIsReady() {
        host.session.emittedStatusOnConnect = null
        host.session.connectAction = {
            val listener = checkNotNull(host.session.listener)
            listener.onSnapshotChanged(
                SessionSnapshot(
                    ownClientId = 7,
                    participants = listOf(Ts3Participant(7, 10, "Fixture", false, false, false)),
                ),
            )
            listener.onStatusChanged(ConnectionStatus(ConnectionPhase.CONNECTED))
            listener.onVoiceFrame(VOICE_FRAME)
            listener.onTextMessage(Ts3TextEvent(TextTargetMode.CHANNEL, null, 8, null, "Fixture peer", "first message"))
            listener.onPoke(io.github.ts3mobile.protocol.Ts3PokeEvent(8, "fixture-peer", "Fixture peer", "first poke"))
        }

        coordinator.beginConnection(CONFIG)
        host.advance()

        assertEquals(1, host.submittedVoiceFrames)
        assertEquals(1, chat.state.value.messages.count { it.body == "first message" })
        assertEquals("first poke", chat.state.value.pokeNotice?.body)
    }

    private fun connectEstablished() {
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        host.timeline.clear()
    }

    @Test
    fun aRefusedConnectionNeverRetriesAutomaticallyEvenAfterFiveMinutes() {
        refuseFirstConnectWithClones()
        coordinator.beginConnection(CONFIG)
        host.advance()
        advance(300_000L)
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.ConnectionLimitWait, host.state.value.statusMessage)
        assertEquals(1, host.session.connectCalls)
        assertFalse(host.state.value.status.retryable)
        assertFalse(host.diagnostics.contains(DiagnosticEventKind.CLONES_RECOVERY_STARTED))
    }

    @Test
    fun aUserCanStartOneNewAttemptAfterARefusal() {
        refuseFirstConnectWithClones()
        host.session.emittedStatusOnConnect = ConnectionStatus(ConnectionPhase.CONNECTED)
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.runPendingTeardowns()
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
        assertEquals(2, host.session.connectCalls)
        assertFalse(host.stopSelfRequested)
    }

    @Test
    fun aRefusedCallbackCannotWriteIntoAReplacementRequest() {
        var observedClient: Int? = null
        host.session.connectAction = {
            host.session.connectAction = {}
            val old = host.session.listener!!
            old.onStatusChanged(ConnectionStatus(ConnectionPhase.ERROR, category = ConnectionFailureCategory.CLONES_LIMIT))
            coordinator.beginConnection(CONFIG.copy(port = 9988))
            old.onSnapshotChanged(SessionSnapshot.Empty.copy(ownClientId = 777))
            observedClient = host.state.value.snapshot.ownClientId
        }
        coordinator.beginConnection(CONFIG)
        host.advance()
        assertEquals(SessionSnapshot.Empty.ownClientId, observedClient)
        assertEquals("example.invalid:9988", host.state.value.serverLabel)
    }

    @Test
    fun aLimitRefusalAlsoStopsEstablishedSessionRecovery() {
        connectEstablished()
        host.session.listener!!.onStatusChanged(
            ConnectionStatus(ConnectionPhase.ERROR, retryable = true, category = ConnectionFailureCategory.CLONES_LIMIT),
        )
        host.advance()
        advance(300_000L)
        assertEquals(1, host.session.connectCalls)
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.ConnectionLimitWait, host.state.value.statusMessage)
    }

    @Test
    fun afterAConfirmedHandoffOneDelayedAttemptCanRecoverTheSession() {
        prepareIdentityRefusalOnRecovery()
        host.session.livenessResult = false
        coordinator.onNetworkChanged(availableNetwork(2))
        host.advance()

        assertEquals(2, host.session.connectCalls)
        assertEquals(ConnectionPhase.RECONNECTING, host.state.value.status.phase)
        assertEquals(UserMessage.HandoffIdentityWait(RECOMMENDED_RETRY_WAIT_SECONDS), host.state.value.statusMessage)
        assertTrue(DiagnosticEventKind.NETWORK_HANDOFF_RETRY_DEFERRED in host.diagnostics)
        advance(RECOMMENDED_RETRY_WAIT_SECONDS * 1_000L - 100L)
        assertEquals(2, host.session.connectCalls)

        host.session.connectAction = {}
        host.advance()
        assertEquals(3, host.session.connectCalls)
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aHandoffViaOfflineWaitsForNetworkAndStopsAfterASecondRefusal() {
        prepareIdentityRefusalOnRecovery()
        host.session.livenessResult = false
        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(generation = 1))
        host.advance()
        assertEquals(1, host.session.connectCalls)

        coordinator.onNetworkChanged(availableNetwork(2))
        host.network.value = true
        host.advance()
        assertEquals(2, host.session.connectCalls)
        host.network.value = false
        coordinator.onNetworkChanged(DefaultNetworkState(generation = 2))
        advance(120_000L)
        assertEquals(2, host.session.connectCalls)

        coordinator.onNetworkChanged(availableNetwork(3))
        host.network.value = true
        host.advance()
        advance(300_000L)
        assertEquals(3, host.session.connectCalls)
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertEquals(UserMessage.ConnectionLimitWait, host.state.value.statusMessage)
    }

    @Test
    fun aRefusalFollowingAnOrdinarySameNetworkDropDoesNotRetry() {
        prepareIdentityRefusalOnRecovery()
        host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))
        host.advance()
        advance(300_000L)

        assertEquals(2, host.session.connectCalls)
        assertEquals(UserMessage.ConnectionLimitWait, host.state.value.statusMessage)
        assertFalse(DiagnosticEventKind.NETWORK_HANDOFF_RETRY_DEFERRED in host.diagnostics)
    }

    @Test
    fun aSuccessfulSwitchProbeUpdatesTheBaselineForTheNextTransportLoss() {
        prepareIdentityRefusalOnRecovery()
        host.session.livenessResult = true
        coordinator.onNetworkChanged(availableNetwork(2))
        host.advance()
        assertEquals(1, host.session.connectCalls)

        host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = true))
        host.advance()
        advance(120_000L)
        assertEquals(2, host.session.connectCalls)
        assertEquals(UserMessage.ConnectionLimitWait, host.state.value.statusMessage)
    }

    @Test
    fun cancellingDuringTheHandoffWaitPreventsTheScheduledAttempt() {
        prepareIdentityRefusalOnRecovery()
        host.session.livenessResult = false
        coordinator.onNetworkChanged(availableNetwork(2))
        host.advance()
        assertEquals(UserMessage.HandoffIdentityWait(RECOMMENDED_RETRY_WAIT_SECONDS), host.state.value.statusMessage)

        coordinator.requestDisconnect()
        host.advance()
        advance(300_000L)
        assertEquals(2, host.session.connectCalls)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    @Test
    fun aNormalRetryableFailureAfterTheDelayedTwentyOneWaitStillRetries() {
        prepareIdentityRefusalOnRecovery()
        host.session.livenessResult = false
        coordinator.onNetworkChanged(availableNetwork(2))
        host.advance()
        assertEquals(UserMessage.HandoffIdentityWait(RECOMMENDED_RETRY_WAIT_SECONDS), host.state.value.statusMessage)
        assertEquals(2, host.session.connectCalls)

        val retryTimes = mutableListOf<Long>()
        host.session.connectAction = {
            retryTimes += host.testScope.testScheduler.currentTime
            if (retryTimes.size == 1) {
                throw IOException("temporary network reset")
            }
        }
        advance(RECOMMENDED_RETRY_WAIT_SECONDS * 1_000L)
        host.advance()
        assertEquals(4, host.session.connectCalls)
        assertEquals(2, retryTimes.size)
        assertEquals(10L, retryTimes[1] - retryTimes[0])
        assertEquals(ConnectionPhase.CONNECTED, host.state.value.status.phase)
    }

    @Test
    fun cancellationDuringConnectClosesTheCreatedSession() {
        host.session.connectAction = { throw kotlinx.coroutines.CancellationException("fixture cancellation") }
        coordinator.beginConnection(CONFIG)
        host.advance()

        assertEquals(1, host.session.connectCalls)
        assertEquals(1, host.session.closeCalls)
    }

    @Test
    fun terminalStatusIsPublishedBeforeBlockingCaptureRelease() {
        connectEstablished()
        var phaseDuringCaptureStop: ConnectionPhase? = null
        host.microphoneStopAction = { phaseDuringCaptureStop = host.state.value.status.phase }

        host.session.listener!!.onStatusChanged(ConnectionStatus(ConnectionPhase.DISCONNECTED, retryable = false))
        host.advance()

        assertEquals(ConnectionPhase.DISCONNECTED, phaseDuringCaptureStop)
        assertEquals(ConnectionPhase.DISCONNECTED, host.state.value.status.phase)
    }

    private fun prepareIdentityRefusalOnRecovery() {
        host.network.value = true
        coordinator.onNetworkChanged(availableNetwork(1))
        connectEstablished()
        host.session.connectAction = {
            host.session.listener!!.onStatusChanged(
                ConnectionStatus(ConnectionPhase.ERROR, category = ConnectionFailureCategory.CLONES_LIMIT),
            )
            throw IOException("handshake interrupted")
        }
    }

    @Test
    fun aFirstConnectThatFailsWithANetworkErrorStaysTerminal() {
        host.session.connectAction = { throw IOException("offline") }
        coordinator.beginConnection(CONFIG)
        host.advance()
        host.runPendingTeardowns()
        assertEquals(ConnectionPhase.ERROR, host.state.value.status.phase)
        assertTrue(host.stopSelfRequested)
    }

    /**
     * The refusal is observed through the protocol listener while the blocking
     * connect is still running, which is the order a real handshake produces, and
     * the call that follows it fails with an unrelated transport error.
     */
    private fun refuseFirstConnectWithClones() {
        host.session.connectAction = {
            // Only the first attempt is refused; a later request must be able to
            // succeed on the same scripted session.
            host.session.connectAction = {}
            host.session.listener?.onStatusChanged(
                ConnectionStatus(
                    phase = ConnectionPhase.ERROR,
                    detail = "too many clones already connected",
                    retryable = true,
                    category = ConnectionFailureCategory.CLONES_LIMIT,
                ),
            )
            throw IOException("handshake cut")
        }
        host.network.value = true
    }

    /** Advances the virtual dispatcher and the injected monotonic clock together. */
    private fun advance(millis: Long) {
        host.nowMs += millis
        host.testScope.advanceTimeBy(millis)
    }

    private fun advancePastDefaultNetworkLossGrace() = advance(ConnectionLivenessPolicy.DEFAULT_NETWORK_LOSS_GRACE_MS + 1L)

    private class FakeSession(
        private val timeline: MutableList<String> = mutableListOf(),
    ) : Ts3SessionClient {
        private var transportSignal: Boolean? = null
        var transportReadAction: () -> Unit = {}
        override var transportConnected: Boolean?
            get() {
                transportReadAction()
                return transportSignal
            }
            set(value) {
                transportSignal = value
            }
        var connectAction: () -> Unit = {}
        var emittedStatusOnConnect: ConnectionStatus? =
            ConnectionStatus(ConnectionPhase.CONNECTING)
        var connectCalls = 0
        var listener: Ts3SessionListener? = null
        var connectedConfig: ServerConfig? = null
        var connectedIdentity: String? = null
        var closeCalls = 0
        var boundedDisconnectCalls = 0
        var boundedDisconnectBudgetMs = 0L
        var boundedDisconnectReason: String? = null
        var boundedDisconnectOutcome = DisconnectOutcome.SERVER_CONFIRMED
        var boundedDisconnectGate: (suspend () -> Unit)? = null
        var voiceSourceDetached = false
        val textBodies = mutableListOf<String>()
        val textTargets = mutableListOf<TextTarget>()
        var textGate: (suspend () -> TextSendOutcome)? = null

        override suspend fun sendTextMessage(
            target: TextTarget,
            body: String,
            timeoutMs: Long,
            canSubmit: () -> Boolean,
        ): TextSendOutcome {
            if (!canSubmit()) return TextSendOutcome.NotSent(TextNotSentReason.CONTEXT_CHANGED)
            textBodies += body
            textTargets += target
            return textGate?.invoke() ?: TextSendOutcome.Accepted
        }

        override fun connect(
            config: ServerConfig,
            identityMaterial: String,
            listener: Ts3SessionListener,
        ) {
            connectCalls++
            connectedConfig = config
            connectedIdentity = identityMaterial
            this.listener = listener
            connectAction()
            emittedStatusOnConnect?.let { listener.onStatusChanged(it) }
        }

        override fun setVoiceSource(source: EncodedVoiceSource?) {
            if (source == null) voiceSourceDetached = true
        }

        val joinedChannels = mutableListOf<Pair<Int, String>>()
        var joinAction: (Int) -> Unit = {}

        override fun joinChannel(
            channelId: Int,
            password: String,
        ) {
            joinedChannels += channelId to password
            joinAction(channelId)
        }

        override fun disconnect(reason: String) = Unit

        override suspend fun disconnectBounded(
            timeoutMs: Long,
            reason: String,
            onRequestSent: () -> Unit,
        ): DisconnectOutcome {
            boundedDisconnectCalls++
            boundedDisconnectBudgetMs = timeoutMs
            boundedDisconnectReason = reason
            timeline += "disconnectBounded"
            onRequestSent()
            boundedDisconnectGate?.invoke()
            return boundedDisconnectOutcome
        }

        var livenessResult = true
        var livenessCalls = 0
        var livenessGate: (suspend () -> Unit)? = null

        var detailedLiveness: LivenessProbeResult? = null

        override suspend fun verifyLivenessResult(timeoutMs: Long): LivenessProbeResult {
            val result = detailedLiveness ?: return super.verifyLivenessResult(timeoutMs)
            livenessCalls++
            return result
        }

        override suspend fun verifyLiveness(timeoutMs: Long): Boolean {
            livenessCalls++
            val result = livenessResult
            livenessGate?.invoke()
            return result
        }

        override fun close() {
            closeCalls++
            timeline += "close"
        }
    }

    private class FakeHost(
        val timeline: MutableList<String> = mutableListOf(),
    ) : ConnectionCoordinatorHost {
        val dispatcher = StandardTestDispatcher()
        val testScope = TestScope(dispatcher)
        override val serviceScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)
        override val sessionMutex = kotlinx.coroutines.sync.Mutex()
        override val sessionGeneration = SessionGeneration()
        override val networkAvailable = MutableStateFlow(false)
        val network: MutableStateFlow<Boolean> get() = networkAvailable
        override val mutableState = MutableStateFlow(TeamSpeakServiceState())
        val state: kotlinx.coroutines.flow.StateFlow<TeamSpeakServiceState> = mutableState
        override val reconnectPolicy = ReconnectPolicy(delaysMs = listOf(10L))
        override val diagnosticsRecorder = DiagnosticsRecorder()
        val session = FakeSession(timeline)
        val scope = serviceScope
        var stopSelfRequested = false
        var removeForegroundNotificationCalls = 0
        var playbackStops = 0
        var playbackStarts = 0
        var routingStarts = 0
        var routingStops = 0
        var microphoneStops = 0
        var manualSessionStarts = 0
        var nowMs = 0L
        var clockAction: () -> Unit = {}
        val watchGaps = mutableListOf<Long>()

        fun readClockMs(): Long {
            clockAction()
            return nowMs
        }

        override fun onManualConnectionStarted() {
            manualSessionStarts++
        }

        override fun conciseMessage(error: Throwable): String = error::class.java.simpleName

        var notificationAction: () -> Unit = {}

        override fun updateNotification() = notificationAction()

        var diagnosticsRefreshes = 0
        var diagnosticsTickRefreshes = 0

        override fun refreshDiagnostics() {
            diagnosticsRefreshes++
        }

        override fun refreshDiagnosticsOnTick() {
            diagnosticsTickRefreshes++
        }

        var initialParticipantAudio = emptyMap<String, ParticipantAudioSettings>()

        override fun beginParticipantAudioSession(replaceState: (Map<String, ParticipantAudioSettings>) -> Unit) =
            replaceState(initialParticipantAudio)

        override fun resetParticipantGains() = Unit

        override fun resetMicrophoneForConnection() = Unit

        var microphoneStopAction: () -> Unit = {}

        override suspend fun stopMicrophoneCapture() {
            timeline += "stopMicrophone"
            microphoneStopAction()
        }

        var identityCalls = 0
        var identityAction: suspend () -> String = { "identity" }

        override suspend fun createIdentity(): String {
            identityCalls++
            return identityAction()
        }

        override fun startAudioRouting() {
            routingStarts++
        }

        override fun stopAudioRouting() {
            routingStops++
        }

        override fun applySelectedPlaybackMuted() = Unit

        override suspend fun startPlayback() {
            playbackStarts++
        }

        override fun stopPlayback() {
            playbackStops++
            playbackStopAction()
        }

        var playbackStopAction: () -> Unit = {}

        override fun clearPlaybackMuted() = Unit

        override fun attachMicrophoneTo(session: Ts3SessionClient) = Unit

        override fun stopMicrophoneImmediately() {
            microphoneStops++
        }

        var onFloatingPttInvalidated: () -> Unit = {}

        override fun invalidateFloatingPtt() = onFloatingPttInvalidated()

        val microphoneReconciliations = mutableListOf<Int?>()

        override fun reconcileMicrophone() {
            microphoneReconciliations += state.value.snapshot.currentChannelId
        }

        override fun applyParticipantAudioSettings(snapshot: SessionSnapshot) = Unit

        var submittedVoiceFrames = 0

        override fun submitVoiceFrame(frame: VoiceFrame) {
            submittedVoiceFrames++
        }

        override fun removeForegroundNotification() {
            removeForegroundNotificationCalls++
        }

        override fun requestStopSelf() {
            stopSelfRequested = true
        }

        val diagnostics = mutableListOf<DiagnosticEventKind>()
        val diagnosticCodes = mutableListOf<Pair<DiagnosticEventKind, Long>>()

        override fun recordDiagnostic(
            kind: DiagnosticEventKind,
            code: Long,
        ) {
            diagnostics += kind
            diagnosticCodes += kind to code
        }

        /** Deferred exactly like the service's main-thread handler hop. */
        val pendingTeardowns = mutableListOf<() -> Unit>()
        var latestExitCheck: (Long) -> Boolean = { true }

        override fun finishExitOnMainThread(exitToken: Long) {
            pendingTeardowns += {
                if (latestExitCheck(exitToken)) {
                    removeForegroundNotificationCalls++
                    stopSelfRequested = true
                }
            }
        }

        override fun finishTerminalOnMainThread(epoch: Long) {
            pendingTeardowns += {
                if (sessionGeneration.isActive(epoch)) {
                    removeForegroundNotificationCalls++
                    stopSelfRequested = true
                }
            }
        }

        fun runPendingTeardowns() {
            val pending = pendingTeardowns.toList()
            pendingTeardowns.clear()
            pending.forEach { it() }
        }

        val connectionAttempts = mutableListOf<Boolean>()
        val connectionSucceeded = mutableListOf<ServerConfig>()
        val connectionFailures = mutableListOf<ConnectionStatus>()
        var transportDisconnects = 0

        override fun onTransportDisconnected() {
            transportDisconnects++
        }

        override fun onWatchExecutionGap(gapSeconds: Long) {
            watchGaps += gapSeconds
        }

        override fun onConnectionAttempt(reconnecting: Boolean) {
            connectionAttempts += reconnecting
        }

        override fun onConnectionSucceeded(
            config: ServerConfig,
            rememberEndpoint: Boolean,
        ) {
            if (rememberEndpoint) connectionSucceeded += config
        }

        override fun onConnectionFailure(status: ConnectionStatus) {
            connectionFailures += status
        }

        fun advance() {
            // Bounded virtual-time advance: the diagnostics refresh loop runs
            // forever while connected, so advanceUntilIdle would never settle.
            testScope.advanceTimeBy(100L)
        }
    }

    private companion object {
        val CONFIG =
            ServerConfig(
                host = "example.invalid",
                port = 9987,
                nickname = "tester",
            )

        val VOICE_FRAME =
            VoiceFrame(
                clientId = 7,
                packetId = 1,
                codec = io.github.ts3mobile.protocol.VoiceCodec.OPUS_VOICE,
                encodedData = ByteArray(2),
                isWhisper = false,
            )

        /** Product budget for one exit; asserted against the coordinator's own value. */
        const val EXIT_BUDGET_MS = 2_000L
    }
}
