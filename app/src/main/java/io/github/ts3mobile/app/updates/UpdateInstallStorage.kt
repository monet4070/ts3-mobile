package io.github.ts3mobile.app.updates

import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.IOException

internal val sha256Pattern = Regex("[0-9a-f]{64}")

internal fun updateApkFile(
    directory: File,
    sha256: String,
): File = File(directory, "$sha256.apk")

internal fun storageAwareFailure(error: IOException): IOException =
    if (generateSequence<Throwable>(error) { cause -> cause.cause }.any { cause ->
            (cause is ErrnoException && cause.errno == OsConstants.ENOSPC) ||
                cause.message?.contains("ENOSPC", ignoreCase = true) == true ||
                cause.message?.contains("No space left on device", ignoreCase = true) == true
        }
    ) {
        UpdateInstallException(UpdateInstallFailure.STORAGE_FULL)
    } else {
        error
    }
