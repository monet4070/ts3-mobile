package io.github.ts3mobile.app.updates

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException

internal interface UpdateApkInstallPort {
    fun canRequestInstalls(): Boolean

    /** Registers the session on the controller dispatcher before Android can deliver any result. */
    suspend fun commit(
        apkFile: File,
        onSessionCreated: suspend (Int) -> Unit,
    )

    suspend fun isSessionActive(sessionId: Int): Boolean

    suspend fun abandon(sessionId: Int)
}

internal class AndroidUpdateApkInstaller(
    context: Context,
) : UpdateApkInstallPort {
    private val appContext = context.applicationContext

    override fun canRequestInstalls(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    override suspend fun commit(
        apkFile: File,
        onSessionCreated: suspend (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (!apkFile.isFile || apkFile.length() <= 0L) throw IOException("Staged APK is unavailable")
        val installer = appContext.packageManager.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(OFFICIAL_APPLICATION_ID)
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0L, apkFile.length()).use { output ->
                    FileInputStream(apkFile).use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                    session.fsync(output)
                }
                val callbackIntent =
                    Intent(appContext, UpdateInstallResultReceiver::class.java)
                        .setAction(ACTION_INSTALL_RESULT)
                val pendingIntent =
                    PendingIntent.getBroadcast(
                        appContext,
                        sessionId,
                        callbackIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                withContext(Dispatchers.Main.immediate) { onSessionCreated(sessionId) }
                currentCoroutineContext().ensureActive()
                session.commit(pendingIntent.intentSender)
                committed = true
            }
        } finally {
            if (!committed) abandonSession(installer, sessionId)
        }
    }

    override suspend fun isSessionActive(sessionId: Int): Boolean =
        withContext(Dispatchers.IO) { appContext.packageManager.packageInstaller.getSessionInfo(sessionId) != null }

    override suspend fun abandon(sessionId: Int) =
        withContext(Dispatchers.IO) { abandonSession(appContext.packageManager.packageInstaller, sessionId) }

    private fun abandonSession(
        installer: PackageInstaller,
        sessionId: Int,
    ) {
        try {
            if (installer.getSessionInfo(sessionId) != null) installer.abandonSession(sessionId)
        } catch (error: RuntimeException) {
            System.err.println("TS3_UPDATE: session could not be abandoned: ${error.javaClass.simpleName}")
        }
    }

    internal companion object {
        const val ACTION_INSTALL_RESULT = "io.github.ts3mobile.app.updates.ACTION_INSTALL_RESULT"
    }
}

internal fun mapPackageInstallerStatus(status: Int): UpdateInstallFailure =
    when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateInstallFailure.CANCELLED
        PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateInstallFailure.STORAGE_FULL
        PackageInstaller.STATUS_FAILURE_INVALID -> UpdateInstallFailure.INTEGRITY_FAILED
        PackageInstaller.STATUS_FAILURE_CONFLICT,
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
        -> UpdateInstallFailure.CONFLICT
        else -> UpdateInstallFailure.INSTALL_FAILED
    }
