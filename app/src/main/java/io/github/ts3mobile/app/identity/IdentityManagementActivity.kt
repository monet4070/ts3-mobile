package io.github.ts3mobile.app.identity

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.identity.documents.AndroidBackupDocument
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.app.ui.GuideDestinationTip
import io.github.ts3mobile.app.ui.GuideRoute
import io.github.ts3mobile.app.ui.ServiceLiveMicrophoneHost
import io.github.ts3mobile.app.ui.guideRoute
import io.github.ts3mobile.app.ui.theme.ApplicationTheme
import io.github.ts3mobile.app.ui.theme.applyInitialWindowTheme
import kotlinx.coroutines.launch

/** Private in-memory operation survives rotation, never process death or SavedStateHandle. */
internal class IdentityManagementViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = (application as Ts3MobileApplication).identities
    private val profileRepository = (application as Ts3MobileApplication).identityProfiles
    val useState = repository.gate.state
    val profiles = profileRepository.state
    val exports = IdentityExportController(viewModelScope, repository::readForBackup, repository::snapshot)

    val restores = IdentityRestoreController(viewModelScope, repository, exports::refresh)

    val security = IdentitySecurityController(viewModelScope, repository, exports::refresh)

    fun export(
        password: CharArray,
        confirmation: CharArray,
    ) {
        if (restores.state.value.active || security.state.value.active) {
            password.fill('\u0000')
            confirmation.fill('\u0000')
        } else {
            exports.export(password, confirmation)
        }
    }

    fun import(password: CharArray) {
        if (exports.state.value.working || exports.state.value.pickerOutstanding || security.state.value.active) {
            password.fill('\u0000')
        } else {
            restores.beginImport(password)
        }
    }

    fun importDesktop() {
        if (!exports.state.value.working && !exports.state.value.pickerOutstanding && !security.state.value.active) {
            restores.beginDesktopImport()
        }
    }

    fun improveSecurity(targetLevel: Int) {
        if (!exports.state.value.working && !exports.state.value.pickerOutstanding && !restores.state.value.active) {
            security.start(targetLevel)
        }
    }

    fun createProfile(name: String) {
        updateProfiles { profileRepository.createProfile(name) }
    }

    fun renameProfile(
        id: String,
        name: String,
    ) {
        updateProfiles { profileRepository.renameProfile(id, name) }
    }

    fun deleteProfile(id: String) {
        updateProfiles { profileRepository.deleteProfile(id) }
    }

    private fun updateProfiles(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (_: IdentityOperationException) {
                // The repository publishes the operation failure to the profiles section.
            }
        }
    }

    init {
        exports.refresh()
        viewModelScope.launch { profileRepository.refresh() }
    }

    override fun onCleared() {
        security.close()
        restores.close()
        exports.close()
    }
}

class IdentityManagementActivity : ComponentActivity() {
    private val model by viewModels<IdentityManagementViewModel>()
    private val createDocument =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            model.exports.picked(uri?.let { AndroidBackupDocument(contentResolver, it) })
        }

    private val openDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            model.restores.picked(uri?.let { AndroidBackupDocument(contentResolver, it) })
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapAppLocaleContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val desktopImportEnabled = resources.getBoolean(R.bool.desktop_identity_import_enabled)
        enableEdgeToEdge()
        applyInitialWindowTheme()
        setContent {
            ApplicationTheme {
                val state by model.exports.state.collectAsStateWithLifecycle()
                val useState by model.useState.collectAsStateWithLifecycle()
                val restore by model.restores.state.collectAsStateWithLifecycle()
                val security by model.security.state.collectAsStateWithLifecycle()
                val profiles by model.profiles.collectAsStateWithLifecycle()
                DisposableEffect(security.active) {
                    if (security.active) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                }
                val closeIdentity =
                    identitySecurityCloseAction(security, model.security::stopAndSave, model.security::cancel, ::finish)
                LaunchedEffect(restore.pickerRequest) {
                    restore.pickerRequest?.let { token ->
                        if (model.restores.claimPickerRequest(token)) {
                            try {
                                openDocument.launch(arrayOf("*/*"))
                            } catch (_: Exception) {
                                model.restores.pickerUnavailable()
                            }
                        }
                    }
                }
                LaunchedEffect(state.pickerRequest) {
                    state.pickerRequest?.let { token ->
                        if (model.exports.claimPickerRequest(token)) {
                            try {
                                createDocument.launch("ts3-mobile-identity.ts3mbak")
                            } catch (_: Exception) {
                                model.exports.pickerUnavailable()
                            }
                        }
                    }
                }
                ServiceLiveMicrophoneHost {
                    GuideDestinationTip(intent.guideRoute(GuideRoute.IDENTITY)) {
                        IdentityManagementScreen(
                            state,
                            useState,
                            model::export,
                            model.exports::refresh,
                            model.exports::cancel,
                            closeIdentity,
                            restoreActive = restore.active || security.active,
                            securityContent = {
                                IdentitySecuritySection(
                                    summary = state.snapshot?.active,
                                    state = security,
                                    useState = useState,
                                    otherBusy = state.working || state.pickerOutstanding || restore.active,
                                    onStart = model::improveSecurity,
                                    onStopAndSave = model.security::stopAndSave,
                                    onCancel = model.security::cancel,
                                )
                            },
                            restoreContent = {
                                IdentityRestoreSection(
                                    restore, useState, state.snapshot?.rollback != null,
                                    state.working || state.pickerOutstanding || security.active,
                                    model::import, model.restores::beginRollback, model.restores::confirm,
                                    model.restores::refreshConfirmation, model.restores::cancel,
                                    { io.github.ts3mobile.app.service.TeamSpeakService.disconnect(this) },
                                    onImportDesktop = if (desktopImportEnabled) model::importDesktop else null,
                                )
                            },
                            profilesContent = { onCopyUid ->
                                IdentityProfilesSection(
                                    state = profiles,
                                    useState = useState,
                                    otherBusy = state.working || state.pickerOutstanding || restore.active || security.active,
                                    onCreate = model::createProfile,
                                    onRename = model::renameProfile,
                                    onDelete = model::deleteProfile,
                                    onCopyUid = onCopyUid,
                                )
                            },
                            onDisconnect = { io.github.ts3mobile.app.service.TeamSpeakService.disconnect(this) },
                        )
                    }
                }
            }
        }
    }
}
