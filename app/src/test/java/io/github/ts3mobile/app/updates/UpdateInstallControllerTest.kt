package io.github.ts3mobile.app.updates

import android.content.pm.PackageInstaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateInstallControllerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun permissionGrantAfterProcessRecreationReverifiesAndCommitsWithoutRedownloading() =
        runTest {
            val fixture = Fixture(backgroundScope)
            fixture.installer.canInstall = false
            val original = fixture.controller()
            runCurrent()
            original.start(release(), installed())
            runCurrent()
            assertEquals(UpdateInstallState.PermissionRequired(release(), fixture.apk), original.state.value)
            assertTrue(original.consumePermissionPrompt())
            assertEquals(PendingUpdateInstall(release()), fixture.records.record)

            val restored = fixture.controller()
            runCurrent()
            assertEquals(UpdateInstallState.PermissionRequired(release(), fixture.apk, promptPending = false), restored.state.value)
            restored.onPageResumed()
            runCurrent()
            assertEquals(0, fixture.verifications)

            fixture.installer.canInstall = true
            restored.onPageResumed()
            runCurrent()
            assertEquals(1, fixture.downloads)
            assertEquals(1, fixture.verifications)
            assertEquals(listOf(fixture.apk), fixture.installer.committed)
            assertEquals(UpdateInstallState.Installing(release(), fixture.apk), restored.state.value)
            assertEquals(PendingUpdateInstall(release(), 42), fixture.records.record)
            restored.onInstallResult(42, PackageInstaller.STATUS_SUCCESS)
            assertEquals(UpdateInstallState.Idle, restored.state.value)
            assertEquals(listOf(fixture.apk), fixture.deleted)
            assertNull(fixture.records.record)
        }

    @Test fun pendingActionDeliveredBeforeCommitReturnsIsRetainedUntilForegroundConsumesIt() =
        runTest {
            val fixture = Fixture(backgroundScope)
            val controller = fixture.controller()
            val confirmation = UpdateInstallConfirmation { error("The controller must not open Android UI") }
            fixture.installer.duringCommit = {
                assertEquals(PendingUpdateInstall(release(), 42), fixture.records.record)
                controller.onUserActionRequired(99, confirmation)
                assertTrue(controller.state.value is UpdateInstallState.Installing)
                controller.onUserActionRequired(42, confirmation)
                assertTrue(controller.state.value is UpdateInstallState.AwaitingConfirmation)
            }
            runCurrent()
            controller.start(release(), installed())
            runCurrent()
            controller.onPageResumed()
            assertSame(confirmation, controller.takeConfirmation(automatic = true)?.confirmation)
            assertNull(controller.takeConfirmation(automatic = true))
            assertSame(confirmation, controller.takeConfirmation(automatic = false)?.confirmation)
            controller.onInstallResult(42, PackageInstaller.STATUS_FAILURE_ABORTED)
            assertEquals(UpdateInstallState.Failed(release(), UpdateInstallFailure.CANCELLED), controller.state.value)
            assertTrue(fixture.deleted.isEmpty())
            assertNull(fixture.records.record)
        }

    @Test fun missingTerminalCallbackRecoversAfterResumeAndExplicitCancelAbandonsSession() =
        runTest {
            val fixture = Fixture(backgroundScope)
            val controller = fixture.controller()
            runCurrent()
            controller.start(release(), installed())
            runCurrent()
            fixture.installer.sessionActive = false
            controller.onPageResumed()
            advanceTimeBy(300)
            runCurrent()
            assertEquals(UpdateInstallState.Failed(release(), UpdateInstallFailure.CANCELLED), controller.state.value)
            assertTrue(fixture.deleted.isEmpty())

            fixture.installer.sessionId = 43
            fixture.installer.sessionActive = true
            controller.start(release(), installed())
            runCurrent()
            controller.onUserActionRequired(43, UpdateInstallConfirmation {})
            controller.cancel()
            runCurrent()
            assertEquals(listOf(43), fixture.installer.abandoned)
            assertNull(fixture.records.record)
            assertEquals(UpdateInstallState.Idle, controller.state.value)
        }

    @Test fun rejectsInvalidRecoveredApkAndClearsRecordForAnAlreadyInstalledVersion() =
        runTest {
            val fixture = Fixture(backgroundScope)
            fixture.records.record = PendingUpdateInstall(release())
            fixture.cachedApkValid = false
            val controller = fixture.controller()
            controller.onPageResumed()
            runCurrent()
            assertEquals(1, fixture.verifications)
            assertEquals(UpdateInstallState.Idle, controller.state.value)
            assertTrue(fixture.installer.committed.isEmpty())
            assertNull(fixture.records.record)

            fixture.records.record = PendingUpdateInstall(release(), 42)
            fixture.currentVersion = installed().copy(code = 19)
            val afterUpgrade = fixture.controller()
            runCurrent()
            assertEquals(UpdateInstallState.Idle, afterUpgrade.state.value)
            assertNull(fixture.records.record)
        }

    @Test fun rejectsOldOrDifferentlySignedReleaseAndKeepsActiveDownloadOnNewCheckResult() =
        runTest {
            val fixture = Fixture(backgroundScope)
            val gate = CompletableDeferred<Unit>()
            fixture.downloadGate = gate
            val controller = fixture.controller()
            runCurrent()
            controller.start(release(), installed().copy(certificates = setOf("c".repeat(64))))
            controller.start(release(versionCode = 18), installed())
            runCurrent()
            assertEquals(0, fixture.downloads)
            controller.start(release(), installed())
            runCurrent()
            assertTrue(controller.state.value is UpdateInstallState.Downloading)
            controller.resetIfReleaseChanged(release(versionCode = 20))
            assertTrue(controller.state.value is UpdateInstallState.Downloading)
            controller.cancel()
            gate.complete(Unit)
            runCurrent()
            assertEquals(UpdateInstallState.Idle, controller.state.value)
            assertTrue(fixture.installer.committed.isEmpty())
        }

    @Test fun matchingConflictDiscardsTheCachedApk() =
        runTest {
            val fixture = Fixture(backgroundScope)
            val controller = fixture.controller()
            runCurrent()
            controller.start(release(), installed())
            runCurrent()
            controller.onInstallResult(99, PackageInstaller.STATUS_FAILURE_CONFLICT)
            assertTrue(fixture.deleted.isEmpty())
            controller.onInstallResult(42, PackageInstaller.STATUS_FAILURE_CONFLICT)
            assertEquals(UpdateInstallState.Failed(release(), UpdateInstallFailure.CONFLICT), controller.state.value)
            assertEquals(listOf(fixture.apk), fixture.deleted)
            assertFalse(controller.state.value.isInProgress)
        }

    @Test fun evictedCacheDuringPermissionWaitClearsUnallowedRecordOrRedownloadsAfterGrant() =
        runTest {
            val fixture = Fixture(backgroundScope)
            assertTrue(fixture.apk.delete())
            fixture.records.record = PendingUpdateInstall(release())
            fixture.installer.canInstall = false

            val withoutPermission = fixture.controller()
            runCurrent()
            assertEquals(UpdateInstallState.Idle, withoutPermission.state.value)
            assertNull(fixture.records.record)

            fixture.records.record = PendingUpdateInstall(release())
            fixture.installer.canInstall = true
            val withPermission = fixture.controller()
            withPermission.onPageResumed()
            runCurrent()
            assertEquals(0, fixture.verifications)
            assertEquals(1, fixture.downloads)
            assertEquals(listOf(fixture.apk), fixture.installer.committed)
            assertEquals(UpdateInstallState.Installing(release(), fixture.apk), withPermission.state.value)
        }

    private inner class Fixture(private val scope: CoroutineScope) {
        val apk = temp.newFile("verified.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val records = FakeRecords()
        val installer = FakeInstaller()
        val deleted = mutableListOf<File>()
        var currentVersion = installed()
        var cachedApkValid = true
        var downloads = 0
        var verifications = 0
        var downloadGate: CompletableDeferred<Unit>? = null

        fun controller() =
            UpdateInstallController(
                scope = scope,
                download = { _, _, _, verifying ->
                    downloads++
                    downloadGate?.await()
                    verifying()
                    apk
                },
                verifyCached = { _, _ ->
                    verifications++
                    apk.takeIf { cachedApkValid }
                },
                cachedFile = { apk },
                deleteCached = { deleted += it },
                installedVersion = { currentVersion },
                records = records,
                installer = installer,
            )
    }

    private fun release(versionCode: Long = 19) =
        UpdateRelease(
            name = "v1.4.0",
            versionName = "1.4.0",
            versionCode = versionCode,
            prerelease = false,
            publishedAt = "2026-12-09T00:00:00Z",
            pageUrl = "https://github.com/monet4070/ts3-mobile/releases/tag/v1.4.0",
            apkUrl = "https://github.com/monet4070/ts3-mobile/releases/download/v1.4.0/ts3-mobile-1.4.0-release.apk",
            notes = "",
            minSdk = 26,
            certificates = setOf("b".repeat(64)),
            apkSha256 = "a".repeat(64),
        )

    private fun installed() = InstalledAppVersion("1.3.1", 18, OFFICIAL_APPLICATION_ID, 35, setOf("b".repeat(64)))

    private class FakeRecords : UpdateInstallRecords {
        var record: PendingUpdateInstall? = null

        override suspend fun read() = record

        override suspend fun write(record: PendingUpdateInstall) {
            this.record = record
        }

        override suspend fun clear() {
            record = null
        }
    }

    private class FakeInstaller : UpdateApkInstallPort {
        var canInstall = true
        var sessionId = 42
        var sessionActive = true
        var duringCommit: suspend () -> Unit = {}
        val committed = mutableListOf<File>()
        val abandoned = mutableListOf<Int>()

        override fun canRequestInstalls() = canInstall

        override suspend fun commit(
            apkFile: File,
            onSessionCreated: suspend (Int) -> Unit,
        ) {
            onSessionCreated(sessionId)
            committed += apkFile
            duringCommit()
        }

        override suspend fun isSessionActive(sessionId: Int) = sessionActive

        override suspend fun abandon(sessionId: Int) {
            abandoned += sessionId
        }
    }
}
