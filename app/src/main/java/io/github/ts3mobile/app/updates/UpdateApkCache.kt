package io.github.ts3mobile.app.updates

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** All cache access runs on IO. The mutex protects directory edits and finalized APK verification. */
internal class UpdateApkCache(
    private val directory: File,
    private val archiveVerifier: UpdateApkArchiveVerifier,
    private val maxBytes: Long,
) {
    private val lock = Mutex()
    private val activeParts = mutableSetOf<String>()

    suspend fun prepare(
        digest: String,
        release: UpdateRelease,
        installed: InstalledAppVersion,
        onVerifying: suspend () -> Unit,
    ): File? =
        lock.withLock {
            Files.createDirectories(directory.toPath())
            val apk = updateApkFile(directory, digest)
            directory.listFiles()?.forEach { candidate ->
                if (candidate.name != apk.name && !isActive(candidate) && candidate.extension in setOf("apk", "part")) {
                    deleteFile(candidate)
                }
            }
            if (apk.isFile) onVerifying()
            verifyLocked(apk, digest, release, installed)
        }

    suspend fun createPart(digest: String): File =
        lock.withLock {
            File.createTempFile("$digest.", ".part", directory).also { activeParts.add(it.name) }
        }

    suspend fun discardPart(part: File) =
        withContext(NonCancellable) {
            lock.withLock {
                deleteFile(part)
                activeParts.remove(part.name)
            }
        }

    suspend fun publish(
        part: File,
        digest: String,
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): File =
        lock.withLock {
            currentCoroutineContext().ensureActive()
            val apk = updateApkFile(directory, digest)
            Files.move(part.toPath(), apk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (!archiveVerifier.verify(apk, release, installed)) {
                deleteFile(apk)
                throw UpdateInstallException(UpdateInstallFailure.INTEGRITY_FAILED)
            }
            apk
        }

    suspend fun verify(
        digest: String,
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): File? =
        lock.withLock {
            if (!digest.matches(sha256Pattern)) return@withLock null
            verifyLocked(updateApkFile(directory, digest), digest, release, installed)
        }

    suspend fun delete(file: File) {
        lock.withLock {
            if (file.parentFile == directory && file.extension == "apk" && !isActive(file)) deleteFile(file)
        }
    }

    suspend fun prune(
        installedVersionCode: Long,
        archiveVersion: (File) -> Long?,
    ) {
        lock.withLock {
            directory.listFiles()?.forEach { candidate ->
                if (!candidate.isFile || isActive(candidate)) return@forEach
                when (candidate.extension) {
                    "part" -> deleteFile(candidate)
                    "apk" -> if ((archiveVersion(candidate) ?: 0) <= installedVersionCode) deleteFile(candidate)
                }
            }
        }
    }

    private fun isActive(file: File): Boolean =
        file.name in activeParts || (file.extension == "apk" && activeParts.any { it.startsWith("${file.nameWithoutExtension}.") })

    private suspend fun verifyLocked(
        apk: File,
        digest: String,
        release: UpdateRelease,
        installed: InstalledAppVersion,
    ): File? {
        if (!apk.isFile) return null
        if (apk.length() in 1..maxBytes && apk.sha256() == digest && archiveVerifier.verify(apk, release, installed)) return apk
        deleteFile(apk)
        return null
    }

    private suspend fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun deleteFile(file: File) {
        if (file.isFile && !file.delete() && file.exists()) System.err.println("TS3_UPDATE: unable to remove update cache file")
    }
}
