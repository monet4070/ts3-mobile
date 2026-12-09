package io.github.ts3mobile.app.updates

import android.app.Activity
import java.io.File

internal fun interface UpdateInstallConfirmation {
    fun open(activity: Activity)
}

internal sealed interface UpdateInstallState {
    val release: UpdateRelease? get() = null

    data object Restoring : UpdateInstallState

    data object Idle : UpdateInstallState

    data class Downloading(
        override val release: UpdateRelease,
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : UpdateInstallState

    data class Verifying(override val release: UpdateRelease) : UpdateInstallState

    data class PermissionRequired(
        override val release: UpdateRelease,
        val apkFile: File,
        val promptPending: Boolean = true,
    ) : UpdateInstallState

    data class Installing(override val release: UpdateRelease, val apkFile: File) : UpdateInstallState

    data class AwaitingConfirmation(
        override val release: UpdateRelease,
        val apkFile: File,
        val sessionId: Int,
        val confirmation: UpdateInstallConfirmation,
        val autoLaunchPending: Boolean = true,
    ) : UpdateInstallState

    data class Failed(override val release: UpdateRelease, val failure: UpdateInstallFailure) : UpdateInstallState
}

internal val UpdateInstallState.isInProgress: Boolean
    get() =
        this is UpdateInstallState.Restoring || this is UpdateInstallState.Downloading ||
            this is UpdateInstallState.Verifying || this is UpdateInstallState.Installing || this is UpdateInstallState.AwaitingConfirmation

internal fun UpdateRelease.matchesApk(other: UpdateRelease): Boolean = versionCode == other.versionCode && apkSha256 == other.apkSha256
