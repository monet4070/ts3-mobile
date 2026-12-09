package io.github.ts3mobile.app.updates

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

internal enum class UpdateInstallFailure {
    NETWORK,
    TIMEOUT,
    RATE_LIMITED,
    SERVER,
    INTEGRITY_FAILED,
    CANCELLED,
    STORAGE_FULL,
    CONFLICT,
    INSTALL_FAILED,
}

internal class UpdateInstallException(val failure: UpdateInstallFailure) : IOException(failure.name)

internal fun interface UpdateApkArchiveVerifier {
    fun verify(
        apkFile: File,
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): Boolean
}

/**
 * Streams an official GitHub release APK into app-private cache over trusted HTTPS hosts,
 * checks its SHA-256 digest against BUILDINFO.json, and runs archive/signature verification
 * before handing the file to Android's PackageInstaller.
 */
internal class UpdateApkDownloader(
    private val cacheDirectory: File,
    private val archiveVerifier: UpdateApkArchiveVerifier,
    private val open: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    private val clockNanos: () -> Long = System::nanoTime,
    private val maxBytes: Long = MAX_APK_BYTES,
    private val totalBudgetNanos: Long = DOWNLOAD_BUDGET_NANOS,
    private val usableSpace: () -> Long = { cacheDirectory.usableSpace },
) {
    private val cache = UpdateApkCache(cacheDirectory, archiveVerifier, maxBytes)

    suspend fun downloadAndVerify(
        release: UpdateRelease,
        installed: InstalledAppVersion,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onVerifying: suspend () -> Unit,
    ): File =
        withContext(Dispatchers.IO) {
            val digest = release.apkSha256.lowercase()
            if (!isTrustedUpdateRedirect(release.apkUrl) || !digest.matches(sha256Pattern)) {
                throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
            }
            try {
                cache.prepare(digest, release, installed, onVerifying)?.let { return@withContext it }
                val part = cache.createPart(digest)
                try {
                    val computedDigest = streamToPart(release.apkUrl, part, onProgress)
                    currentCoroutineContext().ensureActive()
                    onVerifying()
                    if (computedDigest != digest) throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                    cache.publish(part, digest, release, installed)
                } finally {
                    cache.discardPart(part)
                }
            } catch (error: IOException) {
                currentCoroutineContext().ensureActive()
                throw storageAwareFailure(error)
            }
        }

    suspend fun verifyCached(
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): File? = withContext(Dispatchers.IO) { cache.verify(release.apkSha256, release, installed) }

    suspend fun deleteCached(file: File) = withContext(Dispatchers.IO) { cache.delete(file) }

    suspend fun prune(
        installedVersionCode: Long,
        archiveVersion: (File) -> Long?,
    ) = withContext(Dispatchers.IO) { cache.prune(installedVersionCode, archiveVersion) }

    private suspend fun streamToPart(
        initialUrl: String,
        partFile: File,
        onProgress: suspend (Long, Long?) -> Unit,
    ): String {
        val deadline = clockNanos() + totalBudgetNanos
        var target = initialUrl
        repeat(MAX_REDIRECTS + 1) { redirects ->
            currentCoroutineContext().ensureActive()
            val connection = open(target)
            val digestHex =
                withCancelDisconnect(connection) {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = remainingMillis(deadline, CONNECT_TIMEOUT_MS)
                    connection.readTimeout = remainingMillis(deadline, READ_TIMEOUT_MS)
                    connection.setRequestProperty("Accept", "application/octet-stream")
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    connection.setRequestProperty("User-Agent", "TS3-Mobile-update-download")
                    connection.setRequestProperty("Cache-Control", "no-cache")
                    val status = connection.responseCode
                    when {
                        status in REDIRECT_STATUSES -> {
                            if (redirects == MAX_REDIRECTS) throw UpdateInstallException(UpdateInstallFailure.SERVER)
                            val location =
                                connection.getHeaderField("Location") ?: throw UpdateInstallException(UpdateInstallFailure.SERVER)
                            val next =
                                try {
                                    URI(target).resolve(location).toString()
                                } catch (_: IllegalArgumentException) {
                                    throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                                }
                            if (!isTrustedUpdateRedirect(next)) throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                            target = next
                            null
                        }
                        status == 429 || (
                            status == 403 &&
                                (
                                    connection.getHeaderField("X-RateLimit-Remaining") == "0" ||
                                        connection.getHeaderField("Retry-After") != null
                                )
                        ) ->
                            throw UpdateInstallException(UpdateInstallFailure.RATE_LIMITED)
                        status == 200 -> {
                            val reportedLength = connection.contentLengthLong.takeIf { it > 0L }
                            if (reportedLength != null && reportedLength > maxBytes) {
                                throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                            }
                            if (reportedLength != null && usableSpace() in 1L until (reportedLength + STORAGE_HEADROOM_BYTES)) {
                                throw UpdateInstallException(UpdateInstallFailure.STORAGE_FULL)
                            }
                            val digest = MessageDigest.getInstance("SHA-256")
                            var downloaded = 0L
                            var lastReportedBytes = -1L
                            onProgress(0L, reportedLength)
                            connection.inputStream.use { input ->
                                FileOutputStream(partFile).use { output ->
                                    val buffer = ByteArray(16 * 1024)
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        connection.readTimeout = remainingMillis(deadline, READ_TIMEOUT_MS)
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        downloaded += count
                                        if (downloaded > maxBytes) {
                                            throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                                        }
                                        output.write(buffer, 0, count)
                                        digest.update(buffer, 0, count)
                                        if (downloaded - lastReportedBytes >= PROGRESS_STEP_BYTES ||
                                            (reportedLength != null && downloaded >= reportedLength)
                                        ) {
                                            lastReportedBytes = downloaded
                                            onProgress(downloaded, reportedLength)
                                        }
                                    }
                                    output.fd.sync()
                                }
                            }
                            if (downloaded == 0L || (reportedLength != null && downloaded != reportedLength)) {
                                throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
                            }
                            onProgress(downloaded, reportedLength ?: downloaded)
                            digest.digest().joinToString("") { "%02x".format(it) }
                        }
                        else -> throw UpdateInstallException(UpdateInstallFailure.SERVER)
                    }
                }
            if (digestHex != null) return digestHex
        }
        throw UpdateInstallException(UpdateInstallFailure.SERVER)
    }

    private suspend fun <T> withCancelDisconnect(
        connection: HttpURLConnection,
        block: suspend () -> T,
    ): T =
        coroutineScope {
            val finished = AtomicBoolean(false)
            val cancelWatcher =
                launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished.get()) runCatching { connection.disconnect() }
                    }
                }
            try {
                block()
            } finally {
                finished.set(true)
                cancelWatcher.cancel()
                connection.disconnect()
            }
        }

    private fun remainingMillis(
        deadline: Long,
        capMs: Int,
    ): Int {
        val remaining = (deadline - clockNanos()) / 1_000_000L
        if (remaining <= 0L) throw SocketTimeoutException("Update download timed out")
        return remaining.coerceAtMost(capMs.toLong()).toInt().coerceAtLeast(1)
    }

    internal companion object {
        const val MAX_APK_BYTES = 128L * 1024 * 1024
        const val DOWNLOAD_BUDGET_NANOS = 15L * 60L * 1_000_000_000L
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 5
        private const val PROGRESS_STEP_BYTES = 64L * 1024
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private const val STORAGE_HEADROOM_BYTES = 8L * 1024 * 1024
    }
}
