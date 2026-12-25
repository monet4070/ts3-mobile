package io.github.ts3mobile.app.identity

import io.github.ts3mobile.protocol.IdentitySecurityProgress
import io.github.ts3mobile.protocol.ImprovedIdentityResult
import io.github.ts3mobile.protocol.Ts3IdentityCodec
import io.github.ts3mobile.protocol.Ts3IdentitySecurityImprover
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class IdentitySecurityControllerTest {
    @Test fun improvingSecurityRaisesActiveLevelWithoutOverwritingExistingRollback() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val first = Ts3IdentityCodec.generate(3)
            val second = Ts3IdentityCodec.generate(4)
            fixture.storage.replace(first, fixture.storage.snapshot().revision)
            fixture.storage.replace(second, fixture.storage.snapshot().revision)
            val before = fixture.storage.snapshot()
            val beforeActive = checkNotNull(before.active)
            val beforeRollback = checkNotNull(before.rollback)
            val target = maxOf(beforeActive.securityLevel + 4, 10)
            var refreshed = 0
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val controller = IdentitySecurityController(backgroundScope, repo, { refreshed++ }, dispatcher)

            controller.start(target)
            runCurrent()

            val after = fixture.storage.snapshot()
            val afterActive = checkNotNull(after.active)
            assertEquals(IdentitySecurityStatus.DONE, controller.state.value.status)
            assertEquals(beforeActive.uid, afterActive.uid)
            assertTrue(afterActive.securityLevel >= target)
            assertTrue(afterActive.keyOffset > beforeActive.keyOffset)
            assertEquals(beforeRollback, after.rollback)
            assertEquals(IdentityUseState.IDLE, repo.gate.state.value)
            assertEquals(1, refreshed)
        }

    @Test fun stopAndSaveCommitsPartialGainAndReportsPartialSaved() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            val baseSummary = Ts3IdentityCodec.inspect(base)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val partial = Ts3IdentitySecurityImprover.improve(base, baseSummary.securityLevel + 2)
            val gate = CompletableDeferred<Unit>()
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val controller =
                IdentitySecurityController(
                    scope = backgroundScope,
                    repository = repo,
                    onChanged = {},
                    computeDispatcher = dispatcher,
                    improver = { _, targetLevel, shouldStop, onProgress ->
                        onProgress(IdentitySecurityProgress(partial.summary.securityLevel, targetLevel, partial.summary.keyOffset, 128L))
                        gate.await()
                        assertTrue(shouldStop())
                        ImprovedIdentityResult(
                            partial.material,
                            partial.summary,
                            reachedTarget = false,
                            hashesChecked = 128L,
                        )
                    },
                )

            controller.start(28)
            runCurrent()
            assertTrue(controller.state.value.hasPartialGain)
            assertEquals(IdentityUseState.MAINTENANCE, repo.gate.state.value)

            controller.stopAndSave()
            gate.complete(Unit)
            runCurrent()

            assertEquals(IdentitySecurityStatus.PARTIAL_SAVED, controller.state.value.status)
            assertEquals(partial.summary, fixture.storage.snapshot().active)
            assertNull(fixture.storage.snapshot().rollback)
            assertEquals(IdentityUseState.IDLE, repo.gate.state.value)
        }

    @Test fun cancelDiscardsWorkAndReleasesMaintenanceLease() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val before = fixture.storage.snapshot()
            val gate = CompletableDeferred<Unit>()
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val controller =
                IdentitySecurityController(
                    scope = backgroundScope,
                    repository = repo,
                    onChanged = {},
                    computeDispatcher = dispatcher,
                    improver = { _, _, _, _ ->
                        gate.await()
                        error("Should have been cancelled")
                    },
                )

            controller.start(26)
            runCurrent()
            assertEquals(IdentityUseState.MAINTENANCE, repo.gate.state.value)

            controller.cancel()
            runCurrent()

            assertEquals(IdentitySecurityStatus.CANCELLED, controller.state.value.status)
            assertEquals(before, fixture.storage.snapshot())
            assertEquals(IdentityUseState.IDLE, repo.gate.state.value)
        }

    @Test fun busyConnectionBlocksSecurityUpgradeWithoutMutatingIdentity() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val lease = checkNotNull(repo.gate.beginConnection())
            val controller = IdentitySecurityController(backgroundScope, repo, {}, dispatcher)

            controller.start(12)
            runCurrent()

            assertEquals(IdentitySecurityStatus.FAILED, controller.state.value.status)
            assertEquals(IdentityFailure.BUSY, controller.state.value.failure)
            repo.gate.finishConnection(lease)
            assertEquals(IdentityUseState.IDLE, repo.gate.state.value)
        }

    @Test fun staleProgressAfterCancelCannotRestoreRunningState() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            val baseSummary = Ts3IdentityCodec.inspect(base)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val partial = Ts3IdentitySecurityImprover.improve(base, baseSummary.securityLevel + 2)
            val gate = CompletableDeferred<Unit>()
            val lateProgress = AtomicReference<((IdentitySecurityProgress) -> Unit)?>(null)
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val controller =
                IdentitySecurityController(
                    scope = backgroundScope,
                    repository = repo,
                    onChanged = {},
                    computeDispatcher = dispatcher,
                    improver = { _, targetLevel, _, onProgress ->
                        lateProgress.set(onProgress)
                        onProgress(
                            IdentitySecurityProgress(
                                partial.summary.securityLevel,
                                targetLevel,
                                partial.summary.keyOffset,
                                128L,
                            ),
                        )
                        gate.await()
                        ImprovedIdentityResult(
                            partial.material,
                            partial.summary,
                            reachedTarget = false,
                            hashesChecked = 128L,
                        )
                    },
                )
            controller.start(28)
            runCurrent()
            controller.cancel()
            assertEquals(IdentitySecurityStatus.CANCELLED, controller.state.value.status)

            val callback = checkNotNull(lateProgress.get())
            val staleThread =
                Thread {
                    callback(
                        IdentitySecurityProgress(
                            partial.summary.securityLevel + 10,
                            28,
                            partial.summary.keyOffset + 1,
                            999L,
                        ),
                    )
                }
            staleThread.start()
            staleThread.join(2_000)
            assertEquals(IdentitySecurityStatus.CANCELLED, controller.state.value.status)
            assertEquals(0, controller.state.value.currentLevel)
            gate.complete(Unit)
            runCurrent()
            assertEquals(baseSummary, fixture.storage.snapshot().active)
        }

    @Test fun cancelWhileAttemptingSaveBeforeCommitPreventsKeychainUpdate() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            val baseSummary = Ts3IdentityCodec.inspect(base)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val partial = Ts3IdentitySecurityImprover.improve(base, baseSummary.securityLevel + 2)
            val gate = CompletableDeferred<Unit>()
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            val controller =
                IdentitySecurityController(
                    scope = backgroundScope,
                    repository = repo,
                    onChanged = {},
                    computeDispatcher = dispatcher,
                    improver = { _, targetLevel, _, onProgress ->
                        onProgress(
                            IdentitySecurityProgress(
                                partial.summary.securityLevel,
                                targetLevel,
                                partial.summary.keyOffset,
                                128L,
                            ),
                        )
                        gate.await()
                        ImprovedIdentityResult(
                            partial.material,
                            partial.summary,
                            reachedTarget = false,
                            hashesChecked = 128L,
                        )
                    },
                )
            controller.start(28)
            runCurrent()
            controller.cancel()
            gate.complete(Unit)
            runCurrent()

            assertEquals(IdentitySecurityStatus.CANCELLED, controller.state.value.status)
            assertEquals(baseSummary, fixture.storage.snapshot().active)
        }

    @Test fun cancelAfterCommitStartedReportsSavedPartialGainInsteadOfCancelled() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fixture = IdentityStoreFixture()
            val base = Ts3IdentityCodec.generate(3)
            val baseSummary = Ts3IdentityCodec.inspect(base)
            fixture.storage.replace(base, fixture.storage.snapshot().revision)
            val partial = Ts3IdentitySecurityImprover.improve(base, baseSummary.securityLevel + 2)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            lateinit var controller: IdentitySecurityController
            fixture.before = {
                if (controller.state.value.status == IdentitySecurityStatus.SAVING) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            val repo = IdentityRepository(fixture.storage, dispatcher = dispatcher)
            controller =
                IdentitySecurityController(
                    scope = backgroundScope,
                    repository = repo,
                    onChanged = {},
                    computeDispatcher = dispatcher,
                    improver = { _, targetLevel, _, onProgress ->
                        onProgress(
                            IdentitySecurityProgress(
                                partial.summary.securityLevel,
                                targetLevel,
                                partial.summary.keyOffset,
                                128L,
                            ),
                        )
                        ImprovedIdentityResult(
                            partial.material,
                            partial.summary,
                            reachedTarget = false,
                            hashesChecked = 128L,
                        )
                    },
                )
            controller.start(28)
            runCurrent()
            assertTrue(entered.isCompleted)
            assertEquals(IdentitySecurityStatus.SAVING, controller.state.value.status)

            controller.cancel()
            assertEquals(IdentitySecurityStatus.SAVING, controller.state.value.status)
            release.complete(Unit)
            runCurrent()

            assertEquals(IdentitySecurityStatus.PARTIAL_SAVED, controller.state.value.status)
            assertEquals(partial.summary, fixture.storage.snapshot().active)
        }
}
