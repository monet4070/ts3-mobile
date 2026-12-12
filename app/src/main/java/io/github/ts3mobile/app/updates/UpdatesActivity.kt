package io.github.ts3mobile.app.updates

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.openProjectRepository
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.app.ui.ServiceLiveMicrophoneHost
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.app.ui.theme.applyInitialWindowTheme
import kotlinx.coroutines.launch

class UpdatesActivity : ComponentActivity() {
    private val model: UpdatesViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapAppLocaleContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyInitialWindowTheme()
        val installed = installedAppVersion(this)
        (application as Ts3MobileApplication).updateInstaller.cleanCacheInBackground()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.install.onPageResumed()
                model.install.state.collect { state ->
                    when (state) {
                        is UpdateInstallState.PermissionRequired -> {
                            if (model.install.consumePermissionPrompt()) openUnknownSourcesSettings()
                        }
                        is UpdateInstallState.AwaitingConfirmation -> openInstallConfirmation(automatic = true)
                        else -> Unit
                    }
                }
            }
        }
        setContent {
            ApplicationTheme {
                ServiceLiveMicrophoneHost {
                    val state by model.updates.state.collectAsStateWithLifecycle()
                    val installState by model.install.state.collectAsStateWithLifecycle()
                    val currentRelease = (state.check as? UpdateCheck.Complete)?.release
                    LaunchedEffect(currentRelease, installState.isInProgress) {
                        currentRelease?.let(model.install::resetIfReleaseChanged)
                    }
                    UpdatesScreen(
                        state = state,
                        installed = installed,
                        onSelect = { if (!model.install.state.value.isInProgress) model.updates.select(it) },
                        onCheck = { if (!model.install.state.value.isInProgress) model.updates.check() },
                        onRetryPreference = { if (!model.install.state.value.isInProgress) model.updates.retryPreference() },
                        onReleasePage = ::openReleasePage,
                        onDownload = ::startDownloadOrInstall,
                        onClose = ::finish,
                        onOpenRepository = { openProjectRepository(this) },
                        installState = installState,
                        onCancelInstall = model.install::cancel,
                        onOpenInstallPermission = model.install::requestPermissionAgain,
                        onOpenInstallConfirmation = { openInstallConfirmation(automatic = false) },
                        onBrowserDownload = ::openBrowserApk,
                    )
                }
            }
        }
    }

    private fun openInstallConfirmation(automatic: Boolean) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val pending = model.install.takeConfirmation(automatic) ?: return
        try {
            pending.confirmation.open(this)
        } catch (_: RuntimeException) {
            model.install.onConfirmLaunchFailed(pending.sessionId)
        }
    }

    private fun openReleasePage(url: String) {
        if (isOfficialReleasePage(url)) openBrowser(url)
    }

    private fun startDownloadOrInstall(release: UpdateRelease) {
        if (!isOfferedRelease(release)) return
        val installed = installedAppVersion(this)
        if (!release.isNewerThan(installed)) return
        when (release.compatibilityWith(installed)) {
            UpdateCompatibility.MATCHING_INSTALL -> model.install.start(release, installed)
            UpdateCompatibility.DIFFERENT_INSTALL -> openBrowserApk(release)
            UpdateCompatibility.ANDROID_TOO_OLD -> Unit
        }
    }

    private fun openBrowserApk(release: UpdateRelease) {
        if (!isOfferedRelease(release)) return
        val installed = installedAppVersion(this)
        if (!release.isNewerThan(installed) || release.compatibilityWith(installed) == UpdateCompatibility.ANDROID_TOO_OLD) return
        if (!isTrustedUpdateRedirect(release.apkUrl)) return
        val download = model.install.state.value as? UpdateInstallState.Downloading
        if (openBrowser(release.apkUrl) && download?.release?.matchesApk(release) == true) model.install.cancel()
    }

    private fun isOfferedRelease(release: UpdateRelease): Boolean {
        val checked = (model.updates.state.value.check as? UpdateCheck.Complete)?.release
        return release == checked || release == model.install.state.value.release
    }

    private fun openUnknownSourcesSettings() {
        val packageUri = Uri.fromParts("package", packageName, null)
        val unknownSources = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        try {
            startActivity(unknownSources)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(appDetails)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.updates_install_permission_settings_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openBrowser(url: String): Boolean =
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.updates_browser_failed, Toast.LENGTH_LONG).show()
            false
        }
}

internal class UpdatesViewModel(application: Application) : AndroidViewModel(application) {
    val updates = UpdateController(viewModelScope, GitHubUpdateSource(), updateChannelStore(application))
    val install = (application as Ts3MobileApplication).updateInstaller.controller

    override fun onCleared() {
        updates.close()
        super.onCleared()
    }
}
