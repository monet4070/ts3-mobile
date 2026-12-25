package io.github.ts3mobile.app.identity

import io.github.ts3mobile.protocol.IdentitySecurityProgress
import io.github.ts3mobile.protocol.Ts3IdentitySecurityImprover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal enum class IdentitySecurityStatus {
    READY,
    RUNNING,
    STOPPING,
    SAVING,
    DONE,
    PARTIAL_SAVED,
    CANCELLED,
    FAILED,
}

internal data class IdentitySecurityState(
    val status: IdentitySecurityStatus = IdentitySecurityStatus.READY,
    val startLevel: Int = 0,
    val currentLevel: Int = 0,
    val targetLevel: Int = 0,
    val hashesChecked: Long = 0L,
    val failure: IdentityFailure? = null,
) {
    val active: Boolean
        get() = status in setOf(IdentitySecurityStatus.RUNNING, IdentitySecurityStatus.STOPPING, IdentitySecurityStatus.SAVING)

    val hasPartialGain: Boolean
        get() = currentLevel > startLevel
}

/** Main-thread controller for cancellable offline identity proof-of-work upgrades. */
internal class IdentitySecurityController(
    private val scope: CoroutineScope,
    private val repository: IdentityRepository,
    private val onChanged: () -> Unit,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val improver: suspend (
        material: String,
        targetLevel: Int,
        shouldStop: () -> Boolean,
        onProgress: (IdentitySecurityProgress) -> Unit,
    ) -> io.github.ts3mobile.protocol.ImprovedIdentityResult = Ts3IdentitySecurityImprover::improve,
) : AutoCloseable {
    private val mutableState = MutableStateFlow(IdentitySecurityState())
    val state = mutableState.asStateFlow()
    private val stateLock = Any()
    private var generation = 0L
    private var job: Job? = null
    private var stopRequested = AtomicBoolean(false)
    private var closed = false
    private var commitStarted = false

    fun start(targetLevel: Int) {
        val started =
            synchronized(stateLock) {
                if (closed || mutableState.value.active || job?.isCompleted == false) return
                if (targetLevel !in
                    Ts3IdentitySecurityImprover.MIN_TARGET_LEVEL..Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL
                ) {
                    return
                }
                val token = ++generation
                val stopSignal = AtomicBoolean(false)
                stopRequested = stopSignal
                commitStarted = false
                mutableState.value =
                    IdentitySecurityState(status = IdentitySecurityStatus.RUNNING, targetLevel = targetLevel)
                val created =
                    scope.launch(start = CoroutineStart.LAZY) {
                        runImprovement(token, targetLevel, stopSignal)
                    }
                job = created
                created
            }
        started.start()
    }

    private suspend fun runImprovement(
        token: Long,
        targetLevel: Int,
        stopSignal: AtomicBoolean,
    ) {
        var startLevel = 0
        var finalLevel = 0
        var finalHashes = 0L
        var reachedTarget = false
        try {
            val committed =
                repository.improveSecurityWithMaintenance { material, summary ->
                    startLevel = summary.securityLevel
                    finalLevel = summary.securityLevel
                    publishIfCurrent(
                        token,
                        IdentitySecurityState(
                            status = IdentitySecurityStatus.RUNNING,
                            startLevel = startLevel,
                            currentLevel = startLevel,
                            targetLevel = targetLevel,
                        ),
                    )
                    if (summary.securityLevel >= targetLevel) {
                        reachedTarget = true
                        return@improveSecurityWithMaintenance null
                    }
                    val result =
                        withContext(computeDispatcher) {
                            improver(material, targetLevel, { stopSignal.get() }) { progress ->
                                synchronized(stateLock) {
                                    if (!closed && generation == token) {
                                        val curStatus =
                                            if (stopSignal.get()) {
                                                IdentitySecurityStatus.STOPPING
                                            } else {
                                                IdentitySecurityStatus.RUNNING
                                            }
                                        mutableState.value =
                                            IdentitySecurityState(
                                                status = curStatus,
                                                startLevel = startLevel,
                                                currentLevel = progress.currentLevel,
                                                targetLevel = targetLevel,
                                                hashesChecked = progress.hashesChecked,
                                            )
                                    }
                                }
                            }
                        }
                    finalLevel = result.summary.securityLevel
                    finalHashes = result.hashesChecked
                    reachedTarget = result.reachedTarget
                    if (result.summary.securityLevel <= startLevel) {
                        null
                    } else {
                        synchronized(stateLock) {
                            if (closed || generation != token) {
                                null
                            } else {
                                commitStarted = true
                                mutableState.value =
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.SAVING,
                                        startLevel = startLevel,
                                        currentLevel = finalLevel,
                                        targetLevel = targetLevel,
                                        hashesChecked = finalHashes,
                                    )
                                result.material
                            }
                        }
                    }
                }
            val changed =
                synchronized(stateLock) {
                    if (closed || generation != token) {
                        false
                    } else {
                        commitStarted = false
                        mutableState.value =
                            when {
                                committed != null && reachedTarget ->
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.DONE,
                                        startLevel = startLevel,
                                        currentLevel = committed.active?.securityLevel ?: finalLevel,
                                        targetLevel = targetLevel,
                                        hashesChecked = finalHashes,
                                    )
                                committed != null ->
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.PARTIAL_SAVED,
                                        startLevel = startLevel,
                                        currentLevel = committed.active?.securityLevel ?: finalLevel,
                                        targetLevel = targetLevel,
                                        hashesChecked = finalHashes,
                                    )
                                reachedTarget ->
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.DONE,
                                        startLevel = startLevel,
                                        currentLevel = startLevel,
                                        targetLevel = targetLevel,
                                    )
                                else ->
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.CANCELLED,
                                        startLevel = startLevel,
                                        currentLevel = startLevel,
                                        targetLevel = targetLevel,
                                        hashesChecked = finalHashes,
                                    )
                            }
                        committed != null
                    }
                }
            if (changed && !isClosed()) onChanged()
        } catch (error: CancellationException) {
            synchronized(stateLock) {
                if (!closed && generation == token) {
                    commitStarted = false
                    mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.CANCELLED)
                }
            }
            throw error
        } catch (error: IdentityOperationException) {
            publishFailure(token, startLevel, finalLevel, targetLevel, error.failure)
        } catch (_: Exception) {
            publishFailure(token, startLevel, finalLevel, targetLevel, IdentityFailure.STORAGE_FAILED)
        }
    }

    fun stopAndSave() {
        synchronized(stateLock) {
            if (closed || commitStarted || mutableState.value.status != IdentitySecurityStatus.RUNNING) return
            stopRequested.set(true)
            mutableState.value = mutableState.value.copy(status = IdentitySecurityStatus.STOPPING)
        }
    }

    fun cancel() {
        var target: Job? = null
        synchronized(stateLock) {
            if (closed || commitStarted) return
            val status = mutableState.value.status
            if (status == IdentitySecurityStatus.DONE || status == IdentitySecurityStatus.PARTIAL_SAVED) return
            generation++
            stopRequested.set(true)
            target = job
            mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.CANCELLED)
        }
        target?.cancel()
    }

    override fun close() {
        var target: Job? = null
        synchronized(stateLock) {
            if (closed) return
            if (!commitStarted) {
                generation++
                stopRequested.set(true)
                target = job
                mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.CANCELLED)
            }
            closed = true
        }
        target?.cancel()
    }

    private fun publishIfCurrent(
        token: Long,
        value: IdentitySecurityState,
    ) {
        synchronized(stateLock) {
            if (!closed && generation == token) mutableState.value = value
        }
    }

    private fun publishFailure(
        token: Long,
        startLevel: Int,
        finalLevel: Int,
        targetLevel: Int,
        failure: IdentityFailure,
    ) {
        synchronized(stateLock) {
            if (!closed && generation == token) {
                commitStarted = false
                mutableState.value =
                    IdentitySecurityState(
                        status = IdentitySecurityStatus.FAILED,
                        startLevel = startLevel,
                        currentLevel = finalLevel,
                        targetLevel = targetLevel,
                        failure = failure,
                    )
            }
        }
    }

    private fun isClosed(): Boolean = synchronized(stateLock) { closed }
}
