package io.github.ts3mobile.app.updates

import android.content.pm.PackageInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException

/** Process-owned coordinator. State changes and the install port's registration callback run on Main. */
internal class UpdateInstallController(
    private val scope: CoroutineScope,
    private val download: suspend (UpdateRelease, InstalledAppVersion, suspend (Long, Long?) -> Unit, suspend () -> Unit) -> File,
    private val verifyCached: suspend (UpdateRelease, InstalledAppVersion) -> File?,
    private val cachedFile: (UpdateRelease) -> File,
    private val deleteCached: suspend (File) -> Unit,
    private val installedVersion: suspend () -> InstalledAppVersion,
    private val records: UpdateInstallRecords,
    private val installer: UpdateApkInstallPort,
    private val hasCached: suspend (File) -> Boolean = { it.isFile },
) {
    private val mutable = MutableStateFlow<UpdateInstallState>(UpdateInstallState.Restoring)
    val state = mutable.asStateFlow()
    private val recordLock = Mutex()
    private var operation: Job? = null
    private var reconciliation: Job? = null
    private var revision = 0L
    private var activeSessionId: Int? = null
    private val restoration = scope.launch { restore() }

    suspend fun awaitRestoration() = restoration.join()

    fun start(
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ) {
        if (mutable.value.isInProgress || mutable.value is UpdateInstallState.PermissionRequired) return
        if (!canUpdate(release, installed)) return
        mutable.value = UpdateInstallState.Downloading(release, 0, null)
        launchOperation(release, UpdateInstallFailure.NETWORK) { token ->
            val apk =
                download(
                    release,
                    installed,
                    { bytes, total -> if (revision == token) mutable.value = UpdateInstallState.Downloading(release, bytes, total) },
                    { if (revision == token) mutable.value = UpdateInstallState.Verifying(release) },
                )
            if (revision == token) stage(release, apk)
        }
    }

    private suspend fun stage(
        release: UpdateRelease,
        apk: File,
    ) {
        if (installer.canRequestInstalls()) {
            commit(release, apk)
        } else {
            recordLock.withLock { records.write(PendingUpdateInstall(release)) }
            mutable.value = UpdateInstallState.PermissionRequired(release, apk)
        }
    }

    fun consumePermissionPrompt(): Boolean {
        val current = mutable.value as? UpdateInstallState.PermissionRequired ?: return false
        if (!current.promptPending) return false
        mutable.value = current.copy(promptPending = false)
        return true
    }

    fun requestPermissionAgain() {
        val current = mutable.value as? UpdateInstallState.PermissionRequired ?: return
        if (installer.canRequestInstalls()) resumePermission(current) else mutable.value = current.copy(promptPending = true)
    }

    fun onPageResumed() {
        reconciliation?.cancel()
        reconciliation =
            scope.launch {
                restoration.join()
                val pending = mutable.value as? UpdateInstallState.PermissionRequired
                if (pending != null && installer.canRequestInstalls()) resumePermission(pending)
                val sessionId = activeSessionId ?: return@launch
                delay(SESSION_RESULT_GRACE_MS)
                if (activeSessionId == sessionId && !installer.isSessionActive(sessionId)) {
                    onInstallResult(sessionId, PackageInstaller.STATUS_FAILURE_ABORTED)
                }
            }
    }

    private fun resumePermission(current: UpdateInstallState.PermissionRequired) {
        val release = current.release
        mutable.value = UpdateInstallState.Verifying(release)
        launchOperation(release, UpdateInstallFailure.INSTALL_FAILED) { token ->
            val installed = installedVersion()
            if (!canUpdate(release, installed)) {
                recordLock.withLock { records.clear() }
                if (revision == token) mutable.value = UpdateInstallState.Idle
                return@launchOperation
            }
            if (!hasCached(current.apkFile)) {
                recordLock.withLock { records.clear() }
                if (revision == token) {
                    mutable.value = UpdateInstallState.Idle
                    start(release, installed)
                }
                return@launchOperation
            }
            val apk = verifyCached(release, installed)
            if (revision != token) return@launchOperation
            if (apk == null) {
                recordLock.withLock { records.clear() }
                if (revision == token) mutable.value = UpdateInstallState.Idle
            } else {
                stage(release, apk)
            }
        }
    }

    suspend fun onUserActionRequired(
        sessionId: Int,
        confirmation: UpdateInstallConfirmation?,
    ) {
        restoration.join()
        if (activeSessionId != sessionId) return
        val current = mutable.value as? UpdateInstallState.Installing ?: return
        if (confirmation == null) {
            onConfirmLaunchFailed(sessionId)
        } else {
            mutable.value = UpdateInstallState.AwaitingConfirmation(current.release, current.apkFile, sessionId, confirmation)
        }
    }

    fun takeConfirmation(automatic: Boolean): UpdateInstallState.AwaitingConfirmation? {
        val current = mutable.value as? UpdateInstallState.AwaitingConfirmation ?: return null
        if (automatic && !current.autoLaunchPending) return null
        mutable.value = current.copy(autoLaunchPending = false)
        return current
    }

    suspend fun onInstallResult(
        sessionId: Int,
        status: Int,
    ) {
        restoration.join()
        if (activeSessionId != sessionId) return
        val (release, apk) =
            when (val current = mutable.value) {
                is UpdateInstallState.Installing -> current.release to current.apkFile
                is UpdateInstallState.AwaitingConfirmation -> current.release to current.apkFile
                else -> return
            }
        activeSessionId = null
        val success = status == PackageInstaller.STATUS_SUCCESS
        val failure = mapPackageInstallerStatus(status)
        val token = revision
        recordLock.withLock {
            records.clear()
            if (success || failure in setOf(UpdateInstallFailure.CONFLICT, UpdateInstallFailure.INTEGRITY_FAILED)) deleteCached(apk)
        }
        if (revision == token) mutable.value = if (success) UpdateInstallState.Idle else UpdateInstallState.Failed(release, failure)
    }

    fun onConfirmLaunchFailed(sessionId: Int) {
        if (activeSessionId != sessionId) return
        val release = mutable.value.release ?: return
        cancel()
        mutable.value = UpdateInstallState.Failed(release, UpdateInstallFailure.INSTALL_FAILED)
    }

    fun resetIfReleaseChanged(release: UpdateRelease) {
        val current = mutable.value
        if (!current.isInProgress && current.release?.matchesApk(release) == false) cancel()
    }

    fun cancel() {
        if (mutable.value is UpdateInstallState.Restoring) return
        revision++
        operation?.cancel()
        operation = null
        val sessionId = activeSessionId
        activeSessionId = null
        scope.launch {
            recordLock.withLock { records.clear() }
            if (sessionId != null) installer.abandon(sessionId)
        }
        mutable.value = UpdateInstallState.Idle
    }

    private fun launchOperation(
        release: UpdateRelease,
        ioFailure: UpdateInstallFailure,
        block: suspend (Long) -> Unit,
    ) {
        val token = ++revision
        operation =
            scope.launch {
                try {
                    block(token)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: UpdateInstallException) {
                    failOperation(token, release, error.failure)
                } catch (_: SocketTimeoutException) {
                    failOperation(token, release, UpdateInstallFailure.TIMEOUT)
                } catch (_: IOException) {
                    failOperation(token, release, ioFailure)
                } catch (error: RuntimeException) {
                    System.err.println("TS3_UPDATE: update operation failed: ${error.javaClass.simpleName}")
                    failOperation(token, release, UpdateInstallFailure.INSTALL_FAILED)
                }
            }
    }

    private fun failOperation(
        token: Long,
        release: UpdateRelease,
        failure: UpdateInstallFailure,
    ) {
        if (revision != token || mutable.value is UpdateInstallState.Failed || mutable.value is UpdateInstallState.Idle) return
        cancel()
        mutable.value = UpdateInstallState.Failed(release, failure)
    }

    private suspend fun commit(
        release: UpdateRelease,
        apk: File,
    ) {
        mutable.value = UpdateInstallState.Installing(release, apk)
        try {
            installer.commit(apk) { sessionId ->
                recordLock.withLock { records.write(PendingUpdateInstall(release, sessionId)) }
                activeSessionId = sessionId
            }
        } catch (error: IOException) {
            val failure = (storageAwareFailure(error) as? UpdateInstallException)?.failure ?: UpdateInstallFailure.INSTALL_FAILED
            throw UpdateInstallException(failure)
        }
    }

    private suspend fun restore() {
        val record = recordLock.withLock { records.read() }
        if (record == null) {
            mutable.value = UpdateInstallState.Idle
            return
        }
        val installed = installedVersion()
        val release = record.release
        val apk = cachedFile(release)
        val sessionId = record.sessionId
        when {
            !canUpdate(release, installed) || (sessionId == null && !installer.canRequestInstalls() && !hasCached(apk)) -> {
                recordLock.withLock { records.clear() }
                mutable.value = UpdateInstallState.Idle
            }
            sessionId == null -> mutable.value = UpdateInstallState.PermissionRequired(release, apk, promptPending = false)
            else -> {
                activeSessionId = sessionId
                mutable.value = UpdateInstallState.Installing(release, apk)
            }
        }
    }

    private fun canUpdate(
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): Boolean =
        release.isNewerThan(installed) && release.compatibilityWith(installed) == UpdateCompatibility.MATCHING_INSTALL &&
            isTrustedUpdateRedirect(release.apkUrl)

    private companion object {
        const val SESSION_RESULT_GRACE_MS = 300L
    }
}
