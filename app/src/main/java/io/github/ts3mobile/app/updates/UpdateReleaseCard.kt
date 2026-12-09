package io.github.ts3mobile.app.updates

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.ui.FeatureNotice
import io.github.ts3mobile.app.ui.UiIcon

@Composable
internal fun UpdateReleaseCard(
    release: UpdateRelease,
    installed: InstalledAppVersion,
    onReleasePage: (String) -> Unit,
    onDownload: (UpdateRelease) -> Unit,
    installState: UpdateInstallState = UpdateInstallState.Idle,
    onCancelInstall: () -> Unit = {},
    onOpenInstallPermission: () -> Unit = {},
    onOpenInstallConfirmation: () -> Unit = {},
    onBrowserDownload: ((UpdateRelease) -> Unit)? = null,
) {
    val newer = release.isNewerThan(installed)
    val compatibility = release.compatibilityWith(installed)
    val matchingInstall = if (installState.release?.matchesApk(release) == false) UpdateInstallState.Idle else installState
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (newer) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (newer) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(if (newer) R.string.updates_available else R.string.updates_current_or_newer),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.updates_release_version, release.versionName, release.versionCode),
                style = MaterialTheme.typography.titleLarge,
            )
            if (release.name.removePrefix("v") != release.versionName.removePrefix("v")) {
                Text(release.name, style = MaterialTheme.typography.titleSmall)
            }
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)) {
                Text(
                    stringResource(if (release.prerelease) R.string.updates_prerelease else R.string.updates_stable),
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            Text(stringResource(R.string.updates_published, release.publishedAt.take(10)))
            if (newer && compatibility != UpdateCompatibility.MATCHING_INSTALL) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
                    Text(
                        stringResource(
                            if (compatibility == UpdateCompatibility.ANDROID_TOO_OLD) {
                                R.string.updates_android_too_old
                            } else {
                                R.string.updates_different_install
                            },
                        ),
                        Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (newer) {
                if (compatibility == UpdateCompatibility.MATCHING_INSTALL) {
                    InAppInstallControls(
                        release = release,
                        installState = matchingInstall,
                        onStartInstall = { onDownload(release) },
                        onCancelInstall = onCancelInstall,
                        onOpenInstallPermission = onOpenInstallPermission,
                        onOpenInstallConfirmation = onOpenInstallConfirmation,
                        onBrowserDownload = onBrowserDownload?.let { open -> { open(release) } },
                    )
                } else {
                    if (compatibility != UpdateCompatibility.ANDROID_TOO_OLD) {
                        Text(stringResource(R.string.updates_disconnect_before_install))
                    }
                    Button(
                        onClick = { onDownload(release) },
                        enabled = compatibility != UpdateCompatibility.ANDROID_TOO_OLD,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.updates_download)) }
                }
            }
            OutlinedButton(onClick = { onReleasePage(release.pageUrl) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.updates_release_page))
            }
        }
    }
}

@Composable
private fun InAppInstallControls(
    release: UpdateRelease,
    installState: UpdateInstallState,
    onStartInstall: () -> Unit,
    onCancelInstall: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onOpenInstallConfirmation: () -> Unit,
    onBrowserDownload: (() -> Unit)?,
) {
    val context = LocalContext.current
    when (installState) {
        UpdateInstallState.Restoring -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        UpdateInstallState.Idle -> {
            Text(stringResource(R.string.updates_disconnect_before_install))
            Button(onClick = onStartInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.updates_download_and_install))
            }
        }
        is UpdateInstallState.Downloading -> {
            val total = installState.totalBytes
            val progressLabel =
                if (total != null && total > 0L) {
                    val percent = ((installState.downloadedBytes * 100L) / total).toInt().coerceIn(0, 100)
                    stringResource(
                        R.string.updates_downloading_percent,
                        percent,
                        Formatter.formatShortFileSize(context, installState.downloadedBytes),
                        Formatter.formatShortFileSize(context, total),
                    )
                } else {
                    stringResource(
                        R.string.updates_downloading_bytes,
                        Formatter.formatShortFileSize(context, installState.downloadedBytes),
                    )
                }
            FeatureNotice(UiIcon.Download, progressLabel)
            if (total != null && total > 0L) {
                LinearProgressIndicator(
                    progress = { (installState.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            OutlinedButton(onClick = onCancelInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        is UpdateInstallState.Verifying -> {
            FeatureNotice(UiIcon.Refresh, stringResource(R.string.updates_verifying))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancelInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        is UpdateInstallState.PermissionRequired -> {
            FeatureNotice(UiIcon.Shield, stringResource(R.string.updates_install_permission_needed))
            Button(onClick = onOpenInstallPermission, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.updates_open_install_permission))
            }
            OutlinedButton(onClick = onCancelInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        is UpdateInstallState.Installing -> {
            FeatureNotice(UiIcon.Refresh, stringResource(R.string.updates_installing))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancelInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        is UpdateInstallState.AwaitingConfirmation -> {
            FeatureNotice(UiIcon.Shield, stringResource(R.string.updates_install_confirmation_needed))
            Button(onClick = onOpenInstallConfirmation, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.updates_open_install_confirmation))
            }
            OutlinedButton(onClick = onCancelInstall, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
        is UpdateInstallState.Failed -> {
            FeatureNotice(
                UiIcon.Info,
                stringResource(installState.failure.message()),
                error = installState.failure != UpdateInstallFailure.CANCELLED,
            )
            Button(onClick = onStartInstall, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(
                        if (installState.failure == UpdateInstallFailure.CANCELLED) {
                            R.string.updates_download_and_install
                        } else {
                            R.string.updates_retry_download
                        },
                    ),
                )
            }
        }
    }
    if (onBrowserDownload != null && release.apkUrl.isNotBlank() &&
        (
            installState is UpdateInstallState.Idle || installState is UpdateInstallState.Downloading ||
                installState is UpdateInstallState.PermissionRequired || installState is UpdateInstallState.Failed
        )
    ) {
        OutlinedButton(onClick = onBrowserDownload, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.updates_download_in_browser))
        }
    }
}

private fun UpdateInstallFailure.message(): Int =
    when (this) {
        UpdateInstallFailure.NETWORK -> R.string.updates_install_network_failed
        UpdateInstallFailure.TIMEOUT -> R.string.updates_install_timeout
        UpdateInstallFailure.RATE_LIMITED -> R.string.updates_rate_limited
        UpdateInstallFailure.SERVER -> R.string.updates_install_server_failed
        UpdateInstallFailure.INTEGRITY_FAILED -> R.string.updates_install_integrity_failed
        UpdateInstallFailure.CANCELLED -> R.string.updates_install_cancelled
        UpdateInstallFailure.STORAGE_FULL -> R.string.updates_install_storage_full
        UpdateInstallFailure.CONFLICT -> R.string.updates_different_install
        UpdateInstallFailure.INSTALL_FAILED -> R.string.updates_install_failed
    }
