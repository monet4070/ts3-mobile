package io.github.ts3mobile.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.drawable.Animatable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.bookmarks.BookmarkBackupDocumentBridge
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.documents.DocumentSavesViewModel
import io.github.ts3mobile.app.invite.ServerInvite
import io.github.ts3mobile.app.probe.FloatingPttAutoShow
import io.github.ts3mobile.app.probe.autoShowFloatingPtt
import io.github.ts3mobile.app.probe.prepareFloatingPttDeparture
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.PrivateMessageNotificationIntent
import io.github.ts3mobile.app.service.PrivateMessageNotifications
import io.github.ts3mobile.app.service.TeamSpeakService
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.VoiceVisit
import io.github.ts3mobile.app.service.allowsOfflineActions
import io.github.ts3mobile.app.settings.CommunityNoticePolicy
import io.github.ts3mobile.app.settings.CommunityNoticePrefs
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.FeedbackPolicy
import io.github.ts3mobile.app.settings.MicrophonePreferenceState
import io.github.ts3mobile.app.settings.StarPromptPolicy
import io.github.ts3mobile.app.settings.StarPromptPrefs
import io.github.ts3mobile.app.settings.StarPromptRecord
import io.github.ts3mobile.app.settings.wrapAppLocaleContext
import io.github.ts3mobile.app.ui.ApplicationDocumentTheme
import io.github.ts3mobile.app.ui.BookmarkBackupDialog
import io.github.ts3mobile.app.ui.ColdLaunchIntroGate
import io.github.ts3mobile.app.ui.CommunityNoticeDialog
import io.github.ts3mobile.app.ui.FirstConnectPermissionDialog
import io.github.ts3mobile.app.ui.FirstConnectPermissionPrefs
import io.github.ts3mobile.app.ui.InviteDialog
import io.github.ts3mobile.app.ui.LaunchIntroOverlay
import io.github.ts3mobile.app.ui.MainScreen
import io.github.ts3mobile.app.ui.PasteInviteAction
import io.github.ts3mobile.app.ui.SplashExitTiming
import io.github.ts3mobile.app.ui.StarPromptDialog
import io.github.ts3mobile.app.ui.UploadPickerViewModel
import io.github.ts3mobile.app.ui.asMicrophoneTrialController
import io.github.ts3mobile.app.ui.openChannelSettings
import io.github.ts3mobile.app.ui.shareInvite
import io.github.ts3mobile.app.ui.theme.applyInitialWindowTheme
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.ServerConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.time.Duration
import java.time.Instant

class MainActivity : ComponentActivity() {
    private val viewModel by viewModels<MainViewModel>()
    private val uploadPicker: UploadPickerViewModel by viewModels()
    private val documentSaves by viewModels<DocumentSavesViewModel>()
    private var serviceBinder by mutableStateOf<TeamSpeakService.SessionBinder?>(null)
    private val diagnosticReports =
        DiagnosticReportActions(this, { documentSaves.diagnostics }) { serviceBinder?.redactedDiagnosticsJson() }
    private val bookmarkBackupDocuments = BookmarkBackupDocumentBridge(this) { viewModel.bookmarkBackup }
    private var isBound = false
    private var awaitingInitialBinding by mutableStateOf(true)
    private var pushToTalkPressed = false
    private var activityVisible = false
    private var permissionRefreshTick by mutableIntStateOf(0)
    private var showFirstConnectPermissions by mutableStateOf(false)
    private var firstConnectPermissionsDismissed by mutableStateOf(false)
    private var isLauncherEntry by mutableStateOf(false)
    private var microphonePromptAttempted by mutableStateOf(false)
    private var cancelPendingSplashExit: (() -> Unit)? = null
    private val floatingPttAutoShow = FloatingPttAutoShow(this) { serviceBinder }

    private val notificationPermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) {
            viewModel.notificationPermissionResolved = true
            launchPendingConnectionIfVisible()
        }

    private val microphonePermission =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            permissionRefreshTick++
            serviceBinder?.refreshMicrophonePermission()
            val requestedMode = viewModel.pendingMicrophoneMode
            viewModel.pendingMicrophoneMode = null
            val visit = viewModel.pendingVoiceVisit
            viewModel.pendingVoiceVisit = null
            if (granted && serviceBinder?.state?.value?.let { visit?.matches(it) } != true) {
                pushToTalkPressed = false
                return@registerForActivityResult
            }
            if (granted && requestedMode != null) {
                serviceBinder?.setMicrophoneMode(requestedMode)
            } else if (granted && pushToTalkPressed) {
                serviceBinder?.setPushToTalkPressed(true)
            } else if (!granted) {
                pushToTalkPressed = false
                if (!showFirstConnectPermissions) {
                    serviceBinder?.reportMicrophonePermissionDenied()
                }
            }
        }

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                binder: IBinder?,
            ) {
                serviceBinder = binder as? TeamSpeakService.SessionBinder
                awaitingInitialBinding = false
                serviceBinder?.setAppVisible(activityVisible)
                resolveChatNotification()
                launchPendingConnectionIfVisible()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                serviceBinder = null
                awaitingInitialBinding = false
            }

            override fun onNullBinding(name: ComponentName?) = onServiceDisconnected(name)

            override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapAppLocaleContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diagnosticReports.restorePicker()
        if (savedInstanceState == null) acceptEntryIntent(intent)
        isLauncherEntry = ColdLaunchIntroGate.isLauncherEntry(intent)
        val hasDirectEntryTarget =
            viewModel.inviteEntry.preview.value != null || viewModel.chatNotificationEntry.destination.value != null
        val reduceMotion = (application as? Ts3MobileApplication)?.stageAppearance?.state?.value?.reduceMotion == true
        val initialPlayLaunchIntro =
            ColdLaunchIntroGate.tryAcquire(
                isFreshCreation = savedInstanceState == null,
                isLauncherIntent = isLauncherEntry,
                hasDirectEntryTarget = hasDirectEntryTarget,
                reduceMotion = reduceMotion,
                animatorsEnabled = ValueAnimator.areAnimatorsEnabled(),
            )
        val useNativeSplashAnimation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val initialPlayLegacyIntro = initialPlayLaunchIntro && !useNativeSplashAnimation
        val connectionRevealReadyState = mutableStateOf(!initialPlayLaunchIntro)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splashView ->
                if (!initialPlayLaunchIntro) {
                    connectionRevealReadyState.value = true
                    splashView.remove()
                    return@setOnExitAnimationListener
                }
                val iconStart = splashView.iconAnimationStart
                val elapsedMs = iconStart?.let { Duration.between(it, Instant.now()).toMillis() }
                val durationMs = splashView.iconAnimationDuration?.toMillis()
                if (elapsedMs == null) {
                    val drawable = (splashView.iconView as? ImageView)?.drawable
                    if (drawable is Animatable && !drawable.isRunning) {
                        drawable.start()
                    }
                }
                val holdDelayMs = SplashExitTiming.computeHoldDelayMs(elapsedMs, durationMs)
                val startExit =
                    Runnable {
                        cancelPendingSplashExit = null
                        if (isDestroyed || isFinishing) {
                            splashView.remove()
                            return@Runnable
                        }
                        connectionRevealReadyState.value = true
                        splashView.iconView?.animate()
                            ?.translationY(-20f * resources.displayMetrics.density)
                            ?.alpha(0f)
                            ?.setDuration(SplashExitTiming.EXIT_FADE_MS)
                            ?.setInterpolator(AccelerateDecelerateInterpolator())
                            ?.start()
                        splashView.animate()
                            .alpha(0f)
                            .setDuration(SplashExitTiming.EXIT_FADE_MS)
                            .setInterpolator(AccelerateDecelerateInterpolator())
                            .withEndAction { splashView.remove() }
                            .start()
                    }
                if (holdDelayMs > 0L) {
                    cancelPendingSplashExit = {
                        splashView.removeCallbacks(startExit)
                        splashView.animate().cancel()
                        splashView.iconView?.animate()?.cancel()
                        splashView.remove()
                    }
                    splashView.postDelayed(startExit, holdDelayMs)
                } else {
                    startExit.run()
                }
            }
        }
        enableEdgeToEdge()
        applyInitialWindowTheme()
        setContent {
            ApplicationDocumentTheme(documentSaves, uploadPicker.picker) {
                var showLaunchIntro by remember { mutableStateOf(initialPlayLegacyIntro) }
                val connectionRevealReady by remember { connectionRevealReadyState }
                if (initialPlayLaunchIntro && useNativeSplashAnimation) {
                    LaunchedEffect(Unit) {
                        delay(SplashExitTiming.MAX_WAIT_SAFETY_MS)
                        connectionRevealReadyState.value = true
                    }
                }
                LaunchedEffect(viewModel.pendingConnection) { launchPendingConnectionIfVisible() }
                // Start and restore the same UI tree. An offline placeholder can consume saved car controls.
                if (awaitingInitialBinding) return@ApplicationDocumentTheme
                val boundService = serviceBinder
                val fallbackState = remember { MutableStateFlow(TeamSpeakServiceState()) }
                val serviceState by key(boundService) { (boundService?.state ?: fallbackState).collectAsStateWithLifecycle() }
                val fallbackChat = remember { MutableStateFlow(ChatState()) }
                val chatState by key(boundService) { (boundService?.chatState ?: fallbackChat).collectAsStateWithLifecycle() }
                LaunchedEffect(boundService, serviceState.status.phase, serviceState.snapshot.currentChannelId, chatState.binding) {
                    if (boundService != null) uploadPicker.picker.discardStaleChatImage()
                }
                val fallbackPreferences = remember { MutableStateFlow(MicrophonePreferenceState()) }
                val microphonePreferences by (serviceBinder?.microphonePreferenceState ?: fallbackPreferences).collectAsStateWithLifecycle()
                val form by viewModel.form.collectAsStateWithLifecycle()
                val chatNotification by viewModel.chatNotificationEntry.destination.collectAsStateWithLifecycle()
                val history by viewModel.history.collectAsStateWithLifecycle()
                val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
                val bookmarkBackupState by viewModel.bookmarkBackup.state.collectAsStateWithLifecycle()
                var showBookmarkBackup by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(bookmarkBackupState.createDocumentRequest) {
                    bookmarkBackupState.createDocumentRequest?.let(bookmarkBackupDocuments::launchExport)
                }
                LaunchedEffect(bookmarkBackupState.openDocumentRequest) {
                    bookmarkBackupState.openDocumentRequest?.let(bookmarkBackupDocuments::launchImport)
                }
                val historyError by viewModel.historyError.collectAsStateWithLifecycle()
                val invitePreview by viewModel.inviteEntry.preview.collectAsStateWithLifecycle()
                var activeStarPrompt by remember { mutableStateOf<StarPromptRecord?>(null) }
                var showCommunityNotice by rememberSaveable { mutableStateOf(false) }
                val displayedSession = serviceState
                val connectedEndpoint = serviceState.bookmarkConnection.takeIf { serviceState.status.phase == ConnectionPhase.CONNECTED }
                val serverInvite = connectedEndpoint?.let { ServerInvite.shareText(it.host, it.port) }
                val channelInvite =
                    connectedEndpoint?.let { endpoint ->
                        serviceState.snapshot.currentChannelId?.let { ServerInvite.shareText(endpoint.host, endpoint.port, it) }
                    }

                Box(Modifier.fillMaxSize()) {
                    MainScreen(
                        form = form,
                        history = history,
                        historyError = historyError,
                        serviceState = serviceState,
                        onHostChanged = viewModel::setHost,
                        onClearIdentityProfile = viewModel::clearIdentityProfile,
                        onResetConnectionMemory = viewModel::resetSavedConnectionMemory,
                        onPortChanged = viewModel::setPort,
                        onNicknameChanged = viewModel::setNickname,
                        onPasswordChanged = viewModel::setPassword,
                        onHistorySelected = viewModel::applyHistoryEntry,
                        onHistoryRemoved = viewModel::removeHistoryEntry,
                        onConnect = {
                            viewModel.submitAndRemember()
                        },
                        onDisconnect = {
                            TeamSpeakService.disconnect(this@MainActivity)
                        },
                        onPlaybackMutedChange = { muted ->
                            boundService?.setPlaybackMuted(muted, displayedSession)
                        },
                        onParticipantMutedChange = { key, muted ->
                            serviceBinder?.setParticipantMuted(key, muted)
                        },
                        onParticipantVolumeChange = { key, volumePercent ->
                            serviceBinder?.setParticipantVolume(key, volumePercent)
                        },
                        onAudioRouteSelected = { routeId ->
                            serviceBinder?.selectAudioRoute(routeId)
                        },
                        onAudioInputSelected = { routeId -> serviceBinder?.selectAudioInput(routeId) },
                        onMicrophoneModeChanged = ::setMicrophoneMode,
                        onPushToTalkChanged = ::setPushToTalkPressed,
                        onJoinChannel = { channelId, password ->
                            serviceBinder?.joinChannel(channelId, password, serviceState.bookmarkConnection?.token)
                        },
                        onCopyDiagnostics = diagnosticReports::copy,
                        onSaveDiagnostics = diagnosticReports::save,
                        onMarkAudioIssue = { diagnosticReports.mark { serviceBinder?.markAudioIssue() == true } },
                        onKeepCpuAwakeChanged = { serviceBinder?.setKeepCpuAwake(it) },
                        onRefreshBackgroundRuntime = { serviceBinder?.refreshBackgroundRuntime() },
                        onBatterySettings = ::openBatterySettings,
                        onAppSettings = ::openAppSettings,
                        chatState = chatState,
                        onChatDraft = { serviceBinder?.updateChatDraft(it) },
                        onChatSend = { serviceBinder?.submitText() },
                        onChatVisible = { key, sequence -> serviceBinder?.markChatVisibleThrough(key, sequence) },
                        onOpenPrivateChat = { serviceBinder?.openPrivateChat(it) },
                        onChatConversationSelected = { serviceBinder?.selectChat(it) },
                        onChatConversationClosed = { serviceBinder?.closeChat(it) },
                        onPoke = { recipient, reason -> serviceBinder?.poke(recipient, reason) ?: false },
                        onPokeDismiss = { serviceBinder?.dismissPoke(it) },
                        microphonePreferenceStatus = microphonePreferences.status,
                        onMicrophonePreferenceEdit = { field, settings -> serviceBinder?.editMicrophonePreference(field, settings) },
                        onMicrophonePreferenceCommit = { serviceBinder?.commitMicrophonePreferences() },
                        onMicrophonePreferenceRetry = { serviceBinder?.retryMicrophonePreferences() },
                        onMicrophonePreferenceReset = { serviceBinder?.resetMicrophonePreferences() },
                        bookmarks = bookmarks,
                        canUseBookmarkConnection = serviceBinder != null,
                        onBookmarkSave = viewModel::saveBookmark,
                        onBookmarkSaveFromConnection = { entry, selection ->
                            viewModel.saveBookmarkValidated(entry) { serviceBinder?.validateBookmarkSelection(entry, selection) == true }
                        },
                        onBookmarkRemove = viewModel::removeBookmark,
                        onBookmarkSelect = viewModel::applyBookmark,
                        onBookmarkConnect = { entry ->
                            if (serviceBinder?.state?.value?.status?.phase?.allowsOfflineActions == true) {
                                viewModel.connectBookmark(entry)
                            }
                        },
                        onBookmarkReload = viewModel::reloadBookmarks,
                        onBookmarkReset = viewModel::clearDamagedBookmarks,
                        onOpenBookmarkBackup = { showBookmarkBackup = true },
                        onAwayChanged = { away, message -> serviceBinder?.setAway(away, message) },
                        onPresenceRetry = { serviceBinder?.retryPresence() },
                        onResolveUserChannel = { id, uid -> serviceBinder?.resolveUserChannel(id, uid) },
                        onIdentityManagement = {
                            startActivity(
                                Intent(this@MainActivity, io.github.ts3mobile.app.identity.IdentityManagementActivity::class.java),
                            )
                        },
                        onAppearance = {
                            startActivity(Intent(this@MainActivity, io.github.ts3mobile.app.appearance.AppearanceActivity::class.java))
                        },
                        onOpenRepository = { openProjectRepository(this@MainActivity) },
                        onOpenIssues = { openProjectIssues(this@MainActivity) },
                        onCheckUpdates = {
                            startActivity(Intent(this@MainActivity, io.github.ts3mobile.app.updates.UpdatesActivity::class.java))
                        },
                        featureHelpAvailable =
                            serviceBinder != null && invitePreview == null && chatNotification == null && !showCommunityNotice,
                        chatNotification = chatNotification,
                        onChatNotificationConsumed = viewModel.chatNotificationEntry::consumed,
                        onUserNavigation = viewModel.chatNotificationEntry::cancel,
                        onNotificationSettings = ::openNotificationSettings,
                        onPreviewSoundCue = ::previewSoundCue,
                        microphoneLevels = serviceBinder?.microphoneLevels ?: remember { emptyFlow() },
                        onShareServerInvite = serverInvite?.let { { shareInvite(it) } },
                        onShareChannelInvite = channelInvite?.let { { shareInvite(it) } },
                        microphoneTrial = remember(serviceBinder) { serviceBinder?.asMicrophoneTrialController() },
                        openChannelFiles =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }?.let {
                                    binder ->
                                binder::currentChannelFiles
                            },
                        openServerImages =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }
                                ?.let { binder -> binder::currentServerImages },
                        openOwnAvatar =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }
                                ?.let { binder -> binder::currentOwnAvatar },
                        onLoadChannelDetails = serviceBinder?.let { binder -> binder::loadChannelDetails },
                        onLoadClientDetails = serviceBinder?.let { binder -> binder::loadClientDetails },
                        onSetTalkPowerRequest = serviceBinder?.let { binder -> binder::setTalkPowerRequest },
                        moderationCallbacks =
                            chatState.binding?.attempt?.let { attempt ->
                                serviceBinder?.moderationCallbacks(attempt, serviceState.snapshot.participants)
                            },
                        openChatAttachment =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }
                                ?.let { binder -> binder::openChatAttachment },
                        onSendChannelMessage =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }
                                ?.let { binder -> binder::sendChannelChatMessage },
                        openChatImageFiles =
                            serviceBinder?.takeIf { resources.getBoolean(R.bool.channel_files_probe_enabled) }
                                ?.let { binder -> binder::chatImageFiles },
                        connectionActions = {
                            PasteInviteAction(
                                enabled =
                                    invitePreview == null && serviceState.status.phase.allowsOfflineActions &&
                                        viewModel.pendingConnection == null,
                                onInvite = viewModel.inviteEntry::accept,
                            )
                        },
                        connectionRevealReady = connectionRevealReady,
                    )
                    LaunchIntroOverlay(
                        visible = showLaunchIntro,
                        onRevealStart = { connectionRevealReadyState.value = true },
                        onFinished = {
                            connectionRevealReadyState.value = true
                            showLaunchIntro = false
                        },
                    )
                }
                if (showBookmarkBackup) {
                    BookmarkBackupDialog(
                        bookmarkState = bookmarks,
                        backupState = bookmarkBackupState,
                        onExport = viewModel.bookmarkBackup::startExport,
                        onImport = viewModel.bookmarkBackup::startImport,
                        onConfirmImport = viewModel.bookmarkBackup::confirmImport,
                        onCancel = viewModel.bookmarkBackup::cancel,
                        onReset = viewModel.bookmarkBackup::reset,
                        onDismiss = { showBookmarkBackup = false },
                    )
                }
                val permissionStatus =
                    remember(permissionRefreshTick, serviceState.backgroundRuntime.batteryOptimizationExempt) {
                        FirstConnectPermissionPrefs.readStatus(
                            context = this@MainActivity,
                            backgroundExemptOverride = serviceState.backgroundRuntime.batteryOptimizationExempt,
                        )
                    }
                LaunchedEffect(
                    serviceState.status.phase,
                    serviceBinder != null,
                    invitePreview,
                    chatNotification,
                    permissionStatus,
                ) {
                    if (
                        serviceState.status.phase == ConnectionPhase.CONNECTED &&
                        serviceBinder != null &&
                        invitePreview == null &&
                        chatNotification == null &&
                        !firstConnectPermissionsDismissed
                    ) {
                        val completed = FirstConnectPermissionPrefs.isCompleted(this@MainActivity)
                        if (FirstConnectPermissionPrefs.shouldShow(completed, permissionStatus)) {
                            showFirstConnectPermissions = true
                        } else if (showFirstConnectPermissions && permissionStatus.allGranted) {
                            FirstConnectPermissionPrefs.markCompleted(this@MainActivity)
                        }
                    }
                }
                var connectedSinceMs by remember { mutableStateOf<Long?>(null) }
                LaunchedEffect(serviceState.status.phase) {
                    when (serviceState.status.phase) {
                        ConnectionPhase.CONNECTED -> if (connectedSinceMs == null) connectedSinceMs = SystemClock.elapsedRealtime()
                        ConnectionPhase.ERROR -> connectedSinceMs = null
                        ConnectionPhase.DISCONNECTED -> {
                            val startedAt = connectedSinceMs ?: return@LaunchedEffect
                            connectedSinceMs = null
                            val durationMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                            val clean =
                                serviceState.status.detail == null &&
                                    serviceState.statusMessage == null &&
                                    serviceState.microphoneError == null &&
                                    serviceState.channelError == null
                            val updated =
                                StarPromptPolicy.recordSessionCompleted(
                                    StarPromptPrefs.read(this@MainActivity),
                                    durationMs,
                                    clean,
                                )
                            val nowMs = System.currentTimeMillis()
                            if (
                                StarPromptPolicy.shouldPrompt(updated, nowMs, clean) &&
                                !showFirstConnectPermissions &&
                                !showCommunityNotice &&
                                invitePreview == null &&
                                chatNotification == null
                            ) {
                                val shown = StarPromptPolicy.onPromptShown(updated)
                                StarPromptPrefs.write(this@MainActivity, shown)
                                activeStarPrompt = shown
                            } else {
                                StarPromptPrefs.write(this@MainActivity, updated)
                            }
                        }
                        else -> Unit
                    }
                }
                val canEvaluateCommunityNotice =
                    !showCommunityNotice &&
                        isLauncherEntry &&
                        serviceBinder != null &&
                        connectionRevealReady &&
                        !showLaunchIntro &&
                        serviceState.status.phase == ConnectionPhase.DISCONNECTED &&
                        viewModel.pendingConnection == null &&
                        invitePreview == null &&
                        chatNotification == null &&
                        !showBookmarkBackup &&
                        !showFirstConnectPermissions &&
                        activeStarPrompt == null
                LaunchedEffect(canEvaluateCommunityNotice) {
                    if (!canEvaluateCommunityNotice) return@LaunchedEffect
                    val dismissedNoticeId = CommunityNoticePrefs.readDismissedNoticeId(this@MainActivity)
                    if (
                        CommunityNoticePolicy.shouldShow(
                            dismissedNoticeId = dismissedNoticeId,
                            isLauncherEntry = isLauncherEntry,
                            isServiceBound = serviceBinder != null,
                            isDisconnected = serviceState.status.phase == ConnectionPhase.DISCONNECTED,
                            hasPendingConnection = viewModel.pendingConnection != null,
                            isIntroFinished = connectionRevealReady && !showLaunchIntro,
                            hasBlockingModal =
                                invitePreview != null ||
                                    chatNotification != null ||
                                    showBookmarkBackup ||
                                    showFirstConnectPermissions ||
                                    activeStarPrompt != null,
                        )
                    ) {
                        showCommunityNotice = true
                    }
                }
                if (
                    showCommunityNotice &&
                    serviceState.status.phase == ConnectionPhase.DISCONNECTED &&
                    invitePreview == null &&
                    chatNotification == null
                ) {
                    val dismissCommunityNotice = {
                        CommunityNoticePrefs.markDismissed(this@MainActivity)
                        showCommunityNotice = false
                    }
                    CommunityNoticeDialog(
                        onOpenIssues = {
                            dismissCommunityNotice()
                            openProjectIssues(this@MainActivity)
                        },
                        onOpenRepository = {
                            dismissCommunityNotice()
                            openProjectRepository(this@MainActivity)
                        },
                        onDismiss = dismissCommunityNotice,
                    )
                }
                activeStarPrompt?.let { shownRecord ->
                    StarPromptDialog(
                        canSnooze = StarPromptPolicy.canSnooze(shownRecord),
                        onStar = {
                            StarPromptPrefs.write(this@MainActivity, StarPromptPolicy.onPermanentlySuppressed(shownRecord))
                            activeStarPrompt = null
                            openProjectRepository(this@MainActivity)
                        },
                        onSnooze = {
                            StarPromptPrefs.write(
                                this@MainActivity,
                                StarPromptPolicy.onSnoozed(shownRecord, System.currentTimeMillis()),
                            )
                            activeStarPrompt = null
                        },
                        onDismissForever = {
                            StarPromptPrefs.write(this@MainActivity, StarPromptPolicy.onPermanentlySuppressed(shownRecord))
                            activeStarPrompt = null
                        },
                    )
                }
                if (showFirstConnectPermissions) {
                    FirstConnectPermissionDialog(
                        status = permissionStatus,
                        onRequestMicrophone = ::requestMicrophonePermissionFromGuide,
                        onOpenBackgroundSettings = ::openBatterySettings,
                        onOpenAppSettings = ::openAppSettings,
                        onOpenOverlaySettings = ::openOverlayPermissionSettings,
                        onDismiss = {
                            FirstConnectPermissionPrefs.markCompleted(this@MainActivity)
                            firstConnectPermissionsDismissed = true
                            showFirstConnectPermissions = false
                        },
                    )
                }
                invitePreview?.let { preview ->
                    InviteDialog(
                        preview,
                        form.nickname,
                        serviceState.status.phase.takeIf { serviceBinder != null },
                        ready = viewModel.pendingConnection == null,
                        onDismiss = viewModel.inviteEntry::dismiss,
                        onDisconnect = { TeamSpeakService.disconnect(this) },
                    ) { target, nickname, password, channelPassword ->
                        if (viewModel.pendingConnection == null && activityVisible) {
                            viewModel.inviteEntry.confirm(
                                target,
                                serviceBinder?.state?.value?.status?.phase,
                                nickname,
                                password,
                                channelPassword,
                            ) { requestConnection(it, fromInvite = true) }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (isBound) return
        isBound =
            bindService(
                Intent(this, TeamSpeakService::class.java),
                serviceConnection,
                Context.BIND_AUTO_CREATE,
            )
        if (!isBound) awaitingInitialBinding = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        isLauncherEntry = ColdLaunchIntroGate.isLauncherEntry(intent)
        acceptEntryIntent(intent)
        resolveChatNotification()
    }

    private fun acceptEntryIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW && BuildConfig.INVITE_SCHEME.equals(intent.scheme, ignoreCase = true)) {
            intent.dataString?.let { viewModel.inviteEntry.acceptExternal(it, BuildConfig.INVITE_SCHEME) }
        } else {
            viewModel.chatNotificationEntry.accept(PrivateMessageNotificationIntent.token(intent))
        }
    }

    private fun resolveChatNotification() {
        serviceBinder?.let { viewModel.chatNotificationEntry.resolve(it::consumeChatNotification) }
    }

    private fun previewSoundCue(event: FeedbackEvent) {
        val binder = serviceBinder
        if (binder != null) {
            binder.previewSoundCue(event)
            return
        }
        val app = application as Ts3MobileApplication
        if (FeedbackPolicy.resolvePreview(app.soundCuePreferences.effectiveState(), event).vibrate) app.hapticFeedback.vibrate(event)
    }

    private fun openNotificationSettings() {
        PrivateMessageNotifications.registerChannel(this)
        openChannelSettings(PrivateMessageNotifications.CHANNEL_ID)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        prepareFloatingPttDeparture(serviceBinder, leavingMainActivity = true)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(
        intent: Intent,
        requestCode: Int,
        options: Bundle?,
    ) {
        val launchIntent = if (autoShowFloatingPtt) Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION) else intent
        super.startActivityForResult(launchIntent, requestCode, options)
    }

    override fun onPause() {
        activityVisible = false
        serviceBinder?.setAppVisible(false)
        pushToTalkPressed = false
        serviceBinder?.releasePushToTalk()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        activityVisible = true
        permissionRefreshTick++
        serviceBinder?.setAppVisible(true)
        serviceBinder?.refreshBackgroundRuntime()
        floatingPttAutoShow.refreshRootBack()
        launchPendingConnectionIfVisible()
    }

    override fun onStop() {
        activityVisible = false
        serviceBinder?.setAppVisible(false)
        pushToTalkPressed = false
        serviceBinder?.releasePushToTalk()
        super.onStop()
    }

    override fun onDestroy() {
        cancelPendingSplashExit?.invoke()
        cancelPendingSplashExit = null
        // System pickers and Home stop this Activity while its session UI and pending results are still alive.
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
            serviceBinder = null
        }
        super.onDestroy()
    }

    private fun requestConnection(
        config: ServerConfig,
        fromInvite: Boolean = false,
        requireIdle: Boolean = fromInvite,
    ) {
        viewModel.enqueueConnection(ConnectionRequest(config, fromInvite, requireIdle))
    }

    private fun launchPendingConnectionIfVisible() {
        if (!activityVisible) return
        val request = viewModel.pendingConnection ?: return
        if (request.requireIdle) {
            val phase = serviceBinder?.state?.value?.status?.phase ?: return
            if (!phase.allowsOfflineActions) {
                viewModel.consumeConnection(request)
                return
            }
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !viewModel.notificationPermissionResolved &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            if (!viewModel.notificationPermissionRequested) {
                viewModel.notificationPermissionRequested = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            return
        }
        val started =
            viewModel.startPendingConnection(request) {
                TeamSpeakService.tryConnect(this, it.config, it.fromInvite, it.requireIdle, it.identityProfileId)
            }
        if (started == false) {
            Toast.makeText(this, R.string.status_connection_start_denied, Toast.LENGTH_LONG).show()
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openOverlayPermissionSettings() {
        val intent =
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", packageName, null),
            )
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            openAppSettings()
        }
    }

    private fun requestMicrophonePermissionFromGuide() {
        if (
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionRefreshTick++
            return
        }
        if (microphonePromptAttempted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            openAppSettings()
            return
        }
        microphonePromptAttempted = true
        microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * Opens the system page for this app. Android and vendor builds expose their
     * own background and battery policy there (for example the Xiaomi/HyperOS
     * battery policy); the app cannot read or change that policy.
     */
    private fun openAppSettings() {
        val intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
        try {
            startActivity(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun setPushToTalkPressed(pressed: Boolean) {
        pushToTalkPressed = pressed
        if (!pressed) {
            serviceBinder?.setPushToTalkPressed(false)
            return
        }

        if (
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            serviceBinder?.setPushToTalkPressed(true)
        } else {
            viewModel.pendingVoiceVisit = serviceBinder?.state?.value?.let(::VoiceVisit)
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun setMicrophoneMode(mode: MicrophoneMode) {
        pushToTalkPressed = false
        serviceBinder?.releasePushToTalk()
        if (
            mode.requiresContinuousCapture &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.pendingMicrophoneMode = mode
            viewModel.pendingVoiceVisit = serviceBinder?.state?.value?.let(::VoiceVisit)
            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            viewModel.pendingMicrophoneMode = null
            serviceBinder?.setMicrophoneMode(mode)
        }
    }
}
