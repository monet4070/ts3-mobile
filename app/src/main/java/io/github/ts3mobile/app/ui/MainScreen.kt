package io.github.ts3mobile.app.ui

import android.app.Activity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.bookmarks.BookmarkChannelSelection
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.bookmarks.bookmarkContext
import io.github.ts3mobile.app.chat.ChatConversationKey
import io.github.ts3mobile.app.chat.ChatNotificationDestination
import io.github.ts3mobile.app.chat.ChatState
import io.github.ts3mobile.app.chat.PokeRecipient
import io.github.ts3mobile.app.history.ServerHistoryEntry
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.UserMessage
import io.github.ts3mobile.app.service.allowsOfflineActions
import io.github.ts3mobile.app.service.hasPlaybackFailure
import io.github.ts3mobile.app.service.needsTalkPowerToSpeak
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.MicrophonePreferenceField
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import io.github.ts3mobile.protocol.ConnectionPhase
import io.github.ts3mobile.protocol.Ts3Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    form: ConnectionFormState,
    history: List<ServerHistoryEntry>,
    historyError: Boolean,
    serviceState: TeamSpeakServiceState,
    onHostChanged: (String) -> Unit,
    onPortChanged: (String) -> Unit,
    onNicknameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onHistorySelected: (ServerHistoryEntry) -> Unit,
    onHistoryRemoved: (ServerHistoryEntry) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onPlaybackMutedChange: (Boolean) -> Unit,
    onParticipantMutedChange: (String, Boolean) -> Unit,
    onParticipantVolumeChange: (String, Int) -> Unit,
    onAudioRouteSelected: (Int) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    onPushToTalkChanged: (Boolean) -> Unit,
    onJoinChannel: (Int, String) -> Unit,
    onCopyDiagnostics: () -> Unit,
    onKeepCpuAwakeChanged: (Boolean) -> Unit,
    onRefreshBackgroundRuntime: () -> Unit,
    onBatterySettings: () -> Unit,
    onAppSettings: () -> Unit,
    chatState: ChatState = ChatState(),
    onChatDraft: (String) -> Unit = {},
    onChatSend: () -> Unit = {},
    onChatVisible: (ChatConversationKey, Long) -> Unit = { _, _ -> },
    onOpenPrivateChat: (Int) -> Unit = {},
    onChatConversationSelected: (ChatConversationKey) -> Unit = {},
    onChatConversationClosed: (ChatConversationKey) -> Unit = {},
    onPoke: (PokeRecipient, String) -> Boolean = { _, _ -> false },
    onPokeDismiss: (Long) -> Unit = {},
    onMicrophoneSettingsChanged: (MicrophoneSettings) -> Unit = {},
    bookmarks: BookmarkState = BookmarkState(),
    canUseBookmarkConnection: Boolean = true,
    onBookmarkSave: (ServerBookmark) -> Unit = {},
    onBookmarkRemove: (ServerBookmark) -> Unit = {},
    onBookmarkSelect: (ServerBookmark) -> Unit = {},
    onBookmarkConnect: (ServerBookmark) -> Unit = {},
    onBookmarkReload: () -> Unit = {},
    onBookmarkReset: (() -> Unit)? = null,
    onOpenBookmarkBackup: (() -> Unit)? = null,
    onAwayChanged: (Boolean, String) -> Unit = { _, _ -> },
    onPresenceRetry: () -> Unit = {},
    onResolveUserChannel: (Int, String) -> Int? = { _, _ -> null },
    onOpenRepository: () -> Unit = {},
    onOpenIssues: () -> Unit = {},
    onSaveDiagnostics: () -> Unit = {},
    onMarkAudioIssue: () -> Unit = {},
    microphonePreferenceStatus: MicrophonePreferenceStatus = MicrophonePreferenceStatus.SAVED,
    onMicrophonePreferenceEdit: (
        MicrophonePreferenceField,
        MicrophoneSettings,
    ) -> Unit = { _, value -> onMicrophoneSettingsChanged(value) },
    onMicrophonePreferenceCommit: () -> Unit = {},
    onMicrophonePreferenceRetry: () -> Unit = {},
    onMicrophonePreferenceReset: () -> Unit = {},
    onBookmarkSaveFromConnection: (ServerBookmark, BookmarkChannelSelection) -> Unit = { entry, _ -> onBookmarkSave(entry) },
    chatNotification: ChatNotificationDestination? = null,
    onChatNotificationConsumed: (String) -> Unit = {},
    onUserNavigation: () -> Unit = {},
    onNotificationSettings: () -> Unit = {},
    microphoneLevels: Flow<MicrophoneLevel?> = emptyFlow(),
    onIdentityManagement: () -> Unit = {},
    onAppearance: () -> Unit = {},
    onCheckUpdates: () -> Unit = {},
    connectionActions: @Composable () -> Unit = {},
    connectionRevealReady: Boolean = true,
    onShareServerInvite: (() -> Unit)? = null,
    onShareChannelInvite: (() -> Unit)? = null,
    microphoneTrial: MicrophoneTrialController? = null,
    openChannelFiles: (() -> io.github.ts3mobile.protocol.ChannelFiles?)? = null,
    openServerImages: ((String) -> io.github.ts3mobile.protocol.ServerImages?)? = null,
    openChatAttachment: OpenChatAttachment? = null,
    onSendChannelMessage: SendChannelImageMessage? = null,
    openChatImageFiles: ((io.github.ts3mobile.app.chat.ChatBinding) -> io.github.ts3mobile.protocol.ChannelFiles?)? = null,
    onClearIdentityProfile: () -> Unit = {},
    onResetConnectionMemory: () -> Unit = {},
    featureHelpAvailable: Boolean = true,
    onAudioInputSelected: (Int) -> Unit = {},
    onPreviewSoundCue: (FeedbackEvent) -> Unit = {},
    openOwnAvatar: ((String) -> io.github.ts3mobile.protocol.OwnAvatarControl?)? = null,
    onLoadChannelDetails: (suspend (Int) -> io.github.ts3mobile.protocol.ChannelInfoResult)? = null,
    onLoadClientDetails: (suspend (Int) -> io.github.ts3mobile.protocol.ClientInfoResult)? = null,
    onSetTalkPowerRequest: (suspend (Boolean, String) -> io.github.ts3mobile.protocol.ControlOutcome)? = null,
    moderationCallbacks: ModerationCallbacks? = null,
) {
    val dispatchPtt = rememberPushToTalkDispatcher(onPushToTalkChanged)
    val snackbar = remember { SnackbarHostState() }
    var guideVisit by rememberSaveable { mutableStateOf<GuideRoute?>(null) }
    var pendingHelpTitle by rememberSaveable { mutableStateOf<Int?>(null) }
    val fileChannelId =
        serviceState.snapshot.currentChannelId.takeIf {
            serviceState.status.phase == ConnectionPhase.CONNECTED && serviceState.switchingChannelId == null
        }
    val filesEntry =
        rememberChannelFilesEntry(serviceState, fileChannelId, chatState.binding?.attempt, openChannelFiles, guideVisit) {
            guideVisit = null
        }
    PokeFeedbackEffect(chatState, snackbar)
    chatState.pokeNotice?.let { PokeNoticeDialog(it, onPokeDismiss) { dispatchPtt(false) } }
    var showPresence by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var directSettingsDestination by rememberSaveable { mutableStateOf<SettingsDestination?>(null) }
    var viewChannel by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showCarMode by rememberSaveable { mutableStateOf(false) }
    var detailsChannelId by rememberSaveable { mutableStateOf<Int?>(null) }
    var showTalkPower by rememberSaveable { mutableStateOf(false) }
    var welcomeDismissed by rememberSaveable(serviceState.bookmarkConnection?.token) { mutableStateOf(false) }
    val pages = rememberSaveableStateHolder()
    LaunchedEffect(chatNotification) {
        if (chatNotification != null) {
            showSettings = false
            showCarMode = false
            guideVisit = null
        }
    }
    val connected = serviceState.status.phase == ConnectionPhase.CONNECTED
    LaunchedEffect(connected) {
        if (!connected) {
            detailsChannelId = null
            showTalkPower = false
        }
    }
    LaunchedEffect(serviceState.status.phase) {
        if (serviceState.status.phase.allowsOfflineActions) {
            showCarMode = false
        }
    }
    val currentChannel = serviceState.snapshot.channels.firstOrNull { it.id == serviceState.snapshot.currentChannelId }
    val ownParticipant = serviceState.snapshot.participants.firstOrNull { it.id == serviceState.snapshot.ownClientId }
    val canRequestTalkPower = serviceState.needsTalkPowerToSpeak || ownParticipant?.talkRequest == true
    if (connected && onLoadChannelDetails != null) {
        val targetDetailsChannel = detailsChannelId?.let { id -> serviceState.snapshot.channels.firstOrNull { it.id == id } }
        targetDetailsChannel?.let { channel ->
            ChannelDetailsDialog(channel, onLoadChannelDetails) { detailsChannelId = null }
        }
    }
    if (connected && showTalkPower && currentChannel != null && onSetTalkPowerRequest != null) {
        TalkPowerRequestDialog(
            channelName = currentChannel.name,
            neededTalkPower = currentChannel.neededTalkPower,
            currentlyRequested = ownParticipant?.talkRequest == true,
            currentMessage = ownParticipant?.talkRequestMessage.orEmpty(),
            onSubmit = onSetTalkPowerRequest,
            onDismiss = { showTalkPower = false },
        )
    }
    val imageConnectionToken = serviceState.bookmarkConnection?.token
    val currentOpenServerImages by rememberUpdatedState(openServerImages)
    val serverImages =
        if (connected && imageConnectionToken != null && openServerImages != null) {
            remember(imageConnectionToken, chatState.binding?.attempt) {
                ServerImagePreviewScope { currentOpenServerImages?.invoke(imageConnectionToken) }
            }
        } else {
            null
        }
    val ownAvatarEntry =
        rememberOwnAvatarEntry(serviceState, chatState.binding?.attempt, serverImages, openOwnAvatar) {
            dispatchPtt(false)
        }
    val onOpenOwnAvatar = ownAvatarEntry?.open
    val ownAvatarCache = (LocalContext.current.applicationContext as? Ts3MobileApplication)?.ownAvatars
    val activeConnection = serviceState.bookmarkConnection
    val ownAvatar = ownParticipant?.avatar
    LaunchedEffect(connected, activeConnection, ownParticipant?.id, ownAvatar, serverImages, ownAvatarCache) {
        if (!connected || activeConnection == null || ownParticipant == null || ownAvatarCache == null || serverImages == null) {
            return@LaunchedEffect
        }
        if (ownAvatar == null) {
            ownAvatarCache.clear(activeConnection.host, activeConnection.port, activeConnection.identityProfileId)
        } else {
            val bitmap = serverImages.uploadedThumbnail(ownAvatar) ?: serverImages.loadAvatar(ownAvatar)
            if (bitmap != null) {
                ownAvatarCache.save(activeConnection.host, activeConnection.port, activeConnection.identityProfileId, bitmap)
            }
        }
    }
    var showInviteShare by remember(serviceState.bookmarkConnection?.token, connected) { mutableStateOf(false) }
    if (showInviteShare && onShareServerInvite != null) {
        ShareInviteDialog(onShareServerInvite, onShareChannelInvite) { showInviteShare = false }
    }
    var joinTarget by remember(serviceState.bookmarkConnection?.token) { mutableStateOf<Ts3Channel?>(null) }
    LaunchedEffect(serviceState.status.phase) {
        if (serviceState.status.phase != ConnectionPhase.CONNECTED) {
            showPresence = false
            showSearch = false
            joinTarget = null
        }
    }
    val joinFound: (Ts3Channel) -> Unit = { channel ->
        if (channel.hasPassword) joinTarget = channel else onJoinChannel(channel.id, "")
    }
    joinTarget?.let {
            channel ->
        ChannelPasswordDialog(channel.name, { joinTarget = null }) { password ->
            onJoinChannel(channel.id, password)
            joinTarget = null
        }
    }
    if (showPresence) PresenceDialog(serviceState, onAwayChanged, onPresenceRetry) { showPresence = false }
    if (showSearch) {
        SessionSearchDialog(serviceState, joinFound, { participant ->
            val channelId = onResolveUserChannel(participant.id, participant.uniqueIdentifier)
            serviceState.snapshot.channels.firstOrNull { it.id == channelId }?.let(joinFound)
        }) { showSearch = false }
    }
    var showBookmarks by rememberSaveable { mutableStateOf(false) }

    if (showBookmarks) {
        val closeBookmarks = {
            showBookmarks = false
            guideVisit = null
        }
        GuideDestinationTip(guideVisit.takeIf { it == GuideRoute.BOOKMARKS }) {
            BookmarkDialogs(
                bookmarks,
                form,
                canUseBookmarkConnection && serviceState.status.phase in setOf(ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR),
                onBookmarkSave,
                onBookmarkRemove,
                onBookmarkSelect,
                onBookmarkConnect,
                onBookmarkReload,
                serviceState.bookmarkContext(),
                onBookmarkSaveFromConnection,
                onReset = onBookmarkReset,
                onOpenBackup =
                    onOpenBookmarkBackup?.let { openBackup ->
                        {
                            closeBookmarks()
                            openBackup()
                        }
                    },
                onDismiss = closeBookmarks,
            )
        }
    }
    if (showSettings) {
        val closeSettings = {
            showSettings = false
            guideVisit = null
        }
        AppSettings(
            initialDestination = directSettingsDestination,
            previews = serverImages,
            onViewChannel = {
                viewChannel = true
                closeSettings()
            },
            state = serviceState,
            snackbar = snackbar,
            onBack = closeSettings,
            onMicrophonePreferenceEdit = onMicrophonePreferenceEdit,
            microphonePreferenceStatus = microphonePreferenceStatus,
            onMicrophonePreferenceCommit = onMicrophonePreferenceCommit,
            onMicrophonePreferenceRetry = onMicrophonePreferenceRetry,
            onMicrophonePreferenceReset = onMicrophonePreferenceReset,
            microphoneLevels = microphoneLevels,
            onPushToTalkChanged = dispatchPtt,
            onMicrophoneModeChanged = onMicrophoneModeChanged,
            microphoneTrial = microphoneTrial,
            onNotificationSettings = onNotificationSettings,
            onIdentityManagement = onIdentityManagement,
            onRefreshBackgroundRuntime = onRefreshBackgroundRuntime,
            onKeepCpuAwakeChanged = onKeepCpuAwakeChanged,
            onBatterySettings = onBatterySettings,
            onAppSettings = onAppSettings,
            onCopyDiagnostics = onCopyDiagnostics,
            onSaveDiagnostics = onSaveDiagnostics,
            onMarkAudioIssue = onMarkAudioIssue,
            onCheckUpdates = onCheckUpdates,
            onOpenRepository = onOpenRepository,
            onOpenIssues = onOpenIssues,
            onAudioInputSelected = onAudioInputSelected,
            onAudioOutputSelected = onAudioRouteSelected,
            onOpenBookmarkBackup = onOpenBookmarkBackup,
            guideRoute = guideVisit,
            onPreviewSoundCue = onPreviewSoundCue,
            onHelpTopicRequested = { title ->
                pendingHelpTitle = title
                closeSettings()
            },
        )
        return
    }
    pages.SaveableStateProvider("main") {
        val anchors = remember { GuideAnchors() }
        val canShowHelp =
            featureHelpAvailable && !showBookmarks && !showPresence && !showSearch && !showInviteShare && !showCarMode &&
                joinTarget == null &&
                filesEntry?.showing != true && ownAvatarEntry?.showing != true && chatState.pokeNotice == null &&
                serviceState.status.phase in setOf(ConnectionPhase.CONNECTED, ConnectionPhase.DISCONNECTED, ConnectionPhase.ERROR)
        CompositionLocalProvider(
            LocalGuideAnchors provides anchors,
            LocalLiveMicrophone provides serviceState.liveMicrophone(onMicrophoneModeChanged),
        ) {
            MainFeatureHelp(
                canShowHelp,
                connected,
                anchors,
                filesAvailable = filesEntry != null,
                requestedTitle = pendingHelpTitle,
                onTopicOpened = { pendingHelpTitle = null },
            ) { navigation ->
                val expectedRoute = navigation?.route
                val recordGuideVisit: (GuideRoute?) -> Unit = { route ->
                    guideVisit = route
                    if (route != null) navigation?.onDestinationOpened?.invoke()
                }
                val openBookmarks = {
                    recordGuideVisit(expectedRoute.takeIf { it == GuideRoute.BOOKMARKS })
                    showBookmarks = true
                }
                val showRecoveringChat = chatState.established && chatState.scope != null && !chatState.connected
                val inCarMode = showCarMode && !serviceState.status.phase.allowsOfflineActions
                val inSession = serviceState.status.phase == ConnectionPhase.CONNECTED || showRecoveringChat || inCarMode
                val arrival = Modifier.sessionArrival(inSession)
                val view = LocalView.current
                val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val restoreStatusBarColor = MaterialTheme.colorScheme.background.toArgb()
                val stageStatusBarColor = if (inSession) sessionStageBackground().toArgb() else Color.Transparent.toArgb()
                if (!view.isInEditMode) {
                    SideEffect {
                        val window = (view.context as? Activity)?.window
                        if (window != null) {
                            @Suppress("DEPRECATION")
                            window.statusBarColor = stageStatusBarColor
                            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
                        }
                    }
                    DisposableEffect(view, darkTheme, restoreStatusBarColor) {
                        onDispose {
                            val restoreWindow = (view.context as? Activity)?.window
                            if (restoreWindow != null) {
                                @Suppress("DEPRECATION")
                                restoreWindow.statusBarColor = restoreStatusBarColor
                                WindowCompat.getInsetsController(restoreWindow, view).isAppearanceLightStatusBars = !darkTheme
                            }
                        }
                    }
                }
                val moderationHost =
                    rememberSessionModerationHost(
                        serviceState = serviceState,
                        callbacks = moderationCallbacks,
                        snackbar = snackbar,
                        refreshKey = showSettings,
                        connectionAttempt = chatState.binding?.attempt,
                        onBeforeAction = { dispatchPtt(false) },
                    )
                val menuActions =
                    listOfNotNull(
                        if (connected && onShareServerInvite != null) {
                            MainMenuAction(R.string.invite_share_title, UiIcon.Connect) { showInviteShare = true }
                        } else {
                            null
                        },
                        if (connected) MainMenuAction(R.string.presence_title, UiIcon.Away) { showPresence = true } else null,
                        if (connected) MainMenuAction(R.string.discovery_title, UiIcon.Search) { showSearch = true } else null,
                        if (connected) MainMenuAction(R.string.car_mode_title, UiIcon.Car) { showCarMode = true } else null,
                        if (connected && currentChannel != null && onLoadChannelDetails != null) {
                            MainMenuAction(R.string.channel_details_title, UiIcon.Info) { detailsChannelId = currentChannel.id }
                        } else {
                            null
                        },
                        if (connected && currentChannel != null && onSetTalkPowerRequest != null && canRequestTalkPower) {
                            MainMenuAction(R.string.talk_power_dialog_title, UiIcon.Mic) { showTalkPower = true }
                        } else {
                            null
                        },
                        moderationHost.openCreateChannel?.let {
                            MainMenuAction(R.string.moderation_create_channel_action, UiIcon.Channel, action = it)
                        },
                        onOpenOwnAvatar?.let { MainMenuAction(R.string.own_avatar_title, UiIcon.User, action = it) },
                        filesEntry?.let { entry ->
                            MainMenuAction(R.string.channel_files_probe_title, UiIcon.Folder) {
                                if (entry.open()) recordGuideVisit(expectedRoute.takeIf { it == GuideRoute.FILES })
                            }
                        },
                        MainMenuAction(R.string.bookmarks_title, UiIcon.Bookmark, action = openBookmarks),
                        MainMenuAction(R.string.appearance_title, UiIcon.Image, startsGroup = true) {
                            directSettingsDestination = SettingsDestination.APPEARANCE
                            showSettings = true
                        },
                        MainMenuAction(R.string.settings_title, UiIcon.Settings) {
                            directSettingsDestination = null
                            recordGuideVisit(expectedRoute.takeIf { it?.settingsEntry != null })
                            showSettings = true
                        },
                    )
                val openMenuCallback = {
                    onUserNavigation()
                    dispatchPtt(false)
                }
                Scaffold(
                    containerColor = sessionStageBackground(),
                    contentWindowInsets =
                        if (inSession) {
                            ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        } else {
                            ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Horizontal)
                        },
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.navigationBarsPadding(),
                        )
                    },
                ) { contentPadding ->
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(contentPadding)
                                .consumeWindowInsets(contentPadding),
                    ) {
                        val context = LocalContext.current
                        val statusText = serviceState.resolveStatusText(context)
                        val alertMessages =
                            listOfNotNull(
                                serviceState.microphoneError?.resolve(context),
                                if (serviceState.hasPlaybackFailure) stringResource(R.string.playback_failed) else null,
                                serviceState.channelError?.resolve(context),
                                serviceState.audioRouting.error
                                    ?.takeUnless { (connected || inCarMode) && serviceState.audioRouting.showsPlaybackSafetyNotice }
                                    ?.let { UserMessage.AudioRouting(it).resolve(context) },
                            )

                        if (inSession) {
                            val speakerTelemetry = rememberSpeakerTelemetryState(serviceState)
                            if (serviceState.status.phase == ConnectionPhase.CONNECTED) {
                                statusText?.let { detail -> StatusMessage(serviceState.status.phase, detail) }
                            }
                            alertMessages.forEach { detail -> StatusMessage(ConnectionPhase.ERROR, detail) }
                            if (inCarMode) {
                                CarModeScreen(
                                    state = serviceState,
                                    telemetry = speakerTelemetry,
                                    onBack = { showCarMode = false },
                                    onPlaybackMutedChange = onPlaybackMutedChange,
                                    onAudioRouteSelected = onAudioRouteSelected,
                                    onMicrophoneModeChanged = onMicrophoneModeChanged,
                                    onPushToTalkChanged = dispatchPtt,
                                    onJoinChannel = onJoinChannel,
                                    onOpenTalkPower = onSetTalkPowerRequest?.let { { showTalkPower = true } },
                                    modifier = arrival,
                                )
                            } else {
                                pages.SaveableStateProvider("connected") {
                                    ConnectedContent(
                                        modifier = arrival,
                                        viewChannel = viewChannel,
                                        onChannelViewed = { viewChannel = false },
                                        onOpenMicrophoneSettings = {
                                            dispatchPtt(false)
                                            directSettingsDestination = SettingsDestination.MICROPHONE
                                            showSettings = true
                                        },
                                        state = serviceState,
                                        onDisconnect = onDisconnect,
                                        onPlaybackMutedChange = onPlaybackMutedChange,
                                        onParticipantMutedChange = onParticipantMutedChange,
                                        onParticipantVolumeChange = onParticipantVolumeChange,
                                        onAudioRouteSelected = onAudioRouteSelected,
                                        onMicrophoneModeChanged = onMicrophoneModeChanged,
                                        onPushToTalkChanged = dispatchPtt,
                                        onJoinChannel = onJoinChannel,
                                        chat = chatState,
                                        onChatDraft = onChatDraft,
                                        onChatSend = onChatSend,
                                        onChatVisible = onChatVisible,
                                        onOpenPrivateChat = onOpenPrivateChat,
                                        onChatConversationSelected = onChatConversationSelected,
                                        onChatConversationClosed = onChatConversationClosed,
                                        onPoke = onPoke,
                                        onOpenSearch = { showSearch = true },
                                        onOpenPresence = { showPresence = true },
                                        chatNotification = chatNotification,
                                        onChatNotificationConsumed = onChatNotificationConsumed,
                                        onUserNavigation = onUserNavigation,
                                        openServerImages = openServerImages,
                                        serverImages = serverImages,
                                        openChatAttachment = openChatAttachment,
                                        onSendChannelMessage = onSendChannelMessage,
                                        openChatImageFiles = openChatImageFiles,
                                        guideNavigation = navigation,
                                        onOpenChannelDetails =
                                            onLoadChannelDetails?.let { { channel -> detailsChannelId = channel.id } },
                                        onLoadClientDetails = onLoadClientDetails,
                                        onOpenTalkPower = onSetTalkPowerRequest?.let { { showTalkPower = true } },
                                        moderationActionsFor = moderationHost.participantActions,
                                        onMoveParticipantToChannel = moderationHost.moveParticipantToChannel,
                                        onOpenMoveChannelPicker = moderationHost.openMoveChannelPicker,
                                        onToggleParticipantTalker = moderationHost.toggleParticipantTalker,
                                        welcomeDismissed = welcomeDismissed,
                                        onDismissWelcome = { welcomeDismissed = true },
                                        moreMenu = {
                                            MainScreenMoreMenu(
                                                openMenuCallback,
                                                menuActions,
                                                expectedRoute?.menuLabel,
                                                onDarkStage = true,
                                            )
                                        },
                                        microphoneVolumeShortcut = {
                                            MicrophoneVolumeShortcut(
                                                volumePercent = serviceState.microphoneSettings.volumePercent,
                                                preferenceStatus = microphonePreferenceStatus,
                                                onVolumeChanged = {
                                                    onMicrophonePreferenceEdit(
                                                        MicrophonePreferenceField.VOLUME,
                                                        serviceState.microphoneSettings.copy(volumePercent = it),
                                                    )
                                                },
                                                onCommit = onMicrophonePreferenceCommit,
                                                onRetry = onMicrophonePreferenceRetry,
                                                onOpen = { dispatchPtt(false) },
                                            )
                                        },
                                    )
                                }
                            }
                        } else {
                            ConnectionForm(
                                form = form,
                                history = history,
                                historyError = historyError,
                                phase = serviceState.status.phase,
                                onHostChanged = onHostChanged,
                                onClearIdentityProfile = onClearIdentityProfile,
                                onResetConnectionMemory = onResetConnectionMemory,
                                onPortChanged = onPortChanged,
                                onNicknameChanged = onNicknameChanged,
                                onPasswordChanged = onPasswordChanged,
                                onHistorySelected = onHistorySelected,
                                onHistoryRemoved = onHistoryRemoved,
                                onConnect = onConnect,
                                onDisconnect = onDisconnect,
                                statusText = statusText,
                                alertMessages = alertMessages,
                                onOpenBookmarks = openBookmarks,
                                bookmarks = bookmarks,
                                onBookmarkSelect = onBookmarkSelect,
                                guideToBookmarks = expectedRoute == GuideRoute.BOOKMARKS,
                                revealReady = connectionRevealReady,
                                moreMenu = {
                                    MainScreenMoreMenu(
                                        openMenuCallback,
                                        menuActions,
                                        expectedRoute?.menuLabel,
                                        onDarkStage = true,
                                    )
                                },
                                actions = connectionActions,
                            )
                        }
                    }
                }
            }
        }
    }
}
