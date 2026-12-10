package io.github.ts3mobile.app.identity

import io.github.ts3mobile.protocol.IdentitySecurityProgress
import io.github.ts3mobile.protocol.Ts3IdentitySecurityImprover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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
    private var generation = 0L
    private var job: Job? = null
    private var stopRequested = AtomicBoolean(false)
    private var closed = false

    fun start(targetLevel: Int) {
        if (closed || mutableState.value.active || job?.isCompleted == false) return
        if (targetLevel !in Ts3IdentitySecurityImprover.MIN_TARGET_LEVEL..Ts3IdentitySecurityImprover.MAX_TARGET_LEVEL) return
        val token = ++generation
        val stopSignal = AtomicBoolean(false)
        stopRequested = stopSignal
        mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.RUNNING, targetLevel = targetLevel)

        job =
            scope.launch {
                var startLevel = 0
                var finalLevel = 0
                var finalHashes = 0L
                var reachedTarget = false
                try {
                    val committed =
                        repository.improveSecurityWithMaintenance { material, summary ->
                            startLevel = summary.securityLevel
                            finalLevel = summary.securityLevel
                            if (current(token)) {
                                mutableState.value =
                                    IdentitySecurityState(
                                        status = IdentitySecurityStatus.RUNNING,
                                        startLevel = startLevel,
                                        currentLevel = startLevel,
                                        targetLevel = targetLevel,
                                    )
                            }
                            if (summary.securityLevel >= targetLevel) {
                                reachedTarget = true
                                return@improveSecurityWithMaintenance null
                            }
                            val result =
                                withContext(computeDispatcher) {
                                    improver(material, targetLevel, { stopSignal.get() }) { progress ->
                                        if (current(token)) {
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
                            finalLevel = result.summary.securityLevel
                            finalHashes = result.hashesChecked
                            reachedTarget = result.reachedTarget
                            if (result.summary.securityLevel <= startLevel) {
                                null
                            } else {
                                if (current(token)) {
                                    mutableState.value =
                                        IdentitySecurityState(
                                            status = IdentitySecurityStatus.SAVING,
                                            startLevel = startLevel,
                                            currentLevel = finalLevel,
                                            targetLevel = targetLevel,
                                            hashesChecked = finalHashes,
                                        )
                                }
                                result.material
                            }
                        }
                    if (current(token)) {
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
                    }
                    if (committed != null && !closed) onChanged()
                } catch (error: CancellationException) {
                    if (current(token)) {
                        mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.CANCELLED)
                    }
                    throw error
                } catch (error: IdentityOperationException) {
                    if (current(token)) {
                        mutableState.value =
                            IdentitySecurityState(
                                status = IdentitySecurityStatus.FAILED,
                                startLevel = startLevel,
                                currentLevel = finalLevel,
                                targetLevel = targetLevel,
                                failure = error.failure,
                            )
                    }
                } catch (_: Exception) {
                    if (current(token)) {
                        mutableState.value =
                            IdentitySecurityState(
                                status = IdentitySecurityStatus.FAILED,
                                startLevel = startLevel,
                                currentLevel = finalLevel,
                                targetLevel = targetLevel,
                                failure = IdentityFailure.STORAGE_FAILED,
                            )
                    }
                }
            }
    }

    fun stopAndSave() {
        if (closed || mutableState.value.status != IdentitySecurityStatus.RUNNING) return
        stopRequested.set(true)
        mutableState.value = mutableState.value.copy(status = IdentitySecurityStatus.STOPPING)
    }

    fun cancel() {
        if (closed) return
        ++generation
        stopRequested.set(true)
        job?.cancel()
        mutableState.value = IdentitySecurityState(status = IdentitySecurityStatus.CANCELLED)
    }

    override fun close() {
        cancel()
        closed = true
    }

    private fun current(token: Long): Boolean = !closed && generation == token
}
