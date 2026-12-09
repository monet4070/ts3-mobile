package io.github.ts3mobile.app.updates

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Process-wide owner for the installer and its app-private cache. */
internal class UpdateInstallerRuntime(private val application: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val directory = cacheDirectory(application)
    private val downloader =
        UpdateApkDownloader(directory, { file, release, installed -> verifyDownloadedApkArchive(application, file, release, installed) })
    val controller =
        UpdateInstallController(
            scope = scope,
            download = { release, installed, onProgress, onVerifying ->
                downloader.downloadAndVerify(
                    release,
                    installed,
                    { bytes, total -> withContext(Dispatchers.Main.immediate) { onProgress(bytes, total) } },
                    { withContext(Dispatchers.Main.immediate) { onVerifying() } },
                )
            },
            verifyCached = downloader::verifyCached,
            cachedFile = { updateApkFile(directory, it.apkSha256) },
            deleteCached = downloader::deleteCached,
            installedVersion = { withContext(Dispatchers.IO) { installedAppVersion(application) } },
            records = UpdateInstallPersistence(directory),
            installer = AndroidUpdateApkInstaller(application),
            hasCached = { file -> withContext(Dispatchers.IO) { file.isFile } },
        )

    fun cleanCacheInBackground() {
        scope.launch { cleanCache() }
    }

    suspend fun cleanCache() {
        controller.awaitRestoration()
        withContext(Dispatchers.IO) {
            if (!hasPackageArtifacts(directory)) return@withContext
            val installed = installedAppVersion(application)
            downloader.prune(installed.code) { verifiedApkArchiveVersion(application, it, installed) }
        }
    }

    internal companion object {
        fun hasCacheArtifacts(application: Application): Boolean {
            val directory = cacheDirectory(application)
            return directory.isDirectory && directory.listFiles()?.any { it.isFile } == true
        }

        private fun hasPackageArtifacts(directory: File): Boolean =
            directory.isDirectory && directory.listFiles()?.any { it.isFile && it.extension in setOf("apk", "part") } == true

        private fun cacheDirectory(application: Application): File = File(application.cacheDir, "updates")
    }
}
