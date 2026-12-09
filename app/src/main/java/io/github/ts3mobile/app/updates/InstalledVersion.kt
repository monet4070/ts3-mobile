package io.github.ts3mobile.app.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import io.github.ts3mobile.app.BuildConfig
import java.io.File
import java.security.MessageDigest

@Suppress("DEPRECATION")
internal fun installedAppVersion(context: Context): InstalledAppVersion {
    val flags = signingPackageFlags()
    val packageInfo = context.packageManager.getPackageInfo(context.packageName, flags)
    return InstalledAppVersion(
        packageInfo.versionName ?: BuildConfig.VERSION_NAME,
        PackageInfoCompat.getLongVersionCode(packageInfo),
        context.packageName,
        Build.VERSION.SDK_INT,
        packageSigningCertificates(packageInfo),
    )
}

@Suppress("DEPRECATION")
internal fun verifyDownloadedApkArchive(
    context: Context,
    apkFile: File,
    release: UpdateRelease,
    installed: InstalledAppVersion,
): Boolean {
    val archive = readOfficialApkArchive(context, apkFile, installed) ?: return false
    return PackageInfoCompat.getLongVersionCode(archive) == release.versionCode &&
        packageSigningCertificates(archive) == release.certificates.map(String::lowercase).toSet()
}

internal fun verifiedApkArchiveVersion(
    context: Context,
    file: File,
    installed: InstalledAppVersion,
): Long? = readOfficialApkArchive(context, file, installed)?.let(PackageInfoCompat::getLongVersionCode)

@Suppress("DEPRECATION")
private fun readOfficialApkArchive(
    context: Context,
    file: File,
    installed: InstalledAppVersion,
): PackageInfo? {
    if (!file.isFile) return null
    val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, signingPackageFlags()) ?: return null
    if (archive.packageName != OFFICIAL_APPLICATION_ID) return null
    val certificates = packageSigningCertificates(archive)
    return archive.takeIf { certificates.isNotEmpty() && certificates == installed.certificates }
}

@Suppress("DEPRECATION")
private fun signingPackageFlags(): Int =
    if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
private fun packageSigningCertificates(packageInfo: PackageInfo): Set<String> {
    val signatures =
        if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            packageInfo.signatures.orEmpty()
        }
    return signatures.map { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }.toSet()
}
