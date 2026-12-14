package io.github.ts3mobile.app.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.service.MicrophoneMode
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.FeedbackEvent
import io.github.ts3mobile.app.settings.MicrophonePreferenceField
import io.github.ts3mobile.app.settings.MicrophonePreferenceStatus
import io.github.ts3mobile.audio.opus.MicrophoneLevel
import io.github.ts3mobile.audio.opus.MicrophoneSettings
import kotlinx.coroutines.flow.Flow

internal enum class SettingsDestination {
    OVERVIEW,
    APPEARANCE,
    AUDIO_DEVICES,
    MICROPHONE,
    PLAYBACK,
    SOUND_CUES,
    NOTIFICATIONS,
    BACKGROUND,
    DIAGNOSTICS,
    CHAT_HISTORY,
    FEATURE_HELP,
    ABOUT,
}

@Composable
internal fun AppSettings(
    state: TeamSpeakServiceState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onMicrophonePreferenceEdit: (MicrophonePreferenceField, MicrophoneSettings) -> Unit,
    microphonePreferenceStatus: MicrophonePreferenceStatus,
    onMicrophonePreferenceCommit: () -> Unit,
    onMicrophonePreferenceRetry: () -> Unit,
    onMicrophonePreferenceReset: () -> Unit,
    microphoneLevels: Flow<MicrophoneLevel?>,
    onPushToTalkChanged: (Boolean) -> Unit,
    onMicrophoneModeChanged: (MicrophoneMode) -> Unit,
    microphoneTrial: MicrophoneTrialController?,
    onNotificationSettings: () -> Unit,
    onIdentityManagement: () -> Unit,
    onRefreshBackgroundRuntime: () -> Unit,
    onKeepCpuAwakeChanged: (Boolean) -> Unit,
    onBatterySettings: () -> Unit,
    onAppSettings: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onSaveDiagnostics: () -> Unit,
    onMarkAudioIssue: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenRepository: () -> Unit,
    onOpenIssues: () -> Unit = {},
    onHelpTopicRequested: (Int) -> Unit,
    guideRoute: GuideRoute? = null,
    onPreviewSoundCue: (FeedbackEvent) -> Unit,
    onAudioInputSelected: (Int) -> Unit = {},
    onAudioOutputSelected: (Int) -> Unit = {},
    onOpenBookmarkBackup: (() -> Unit)? = null,
    previews: ServerImagePreviewScope? = null,
    openAppearance: Boolean = false,
    initialDestination: SettingsDestination? = null,
    onViewChannel: () -> Unit = onBack,
) {
    val directDestination = initialDestination ?: SettingsDestination.APPEARANCE.takeIf { openAppearance }
    var destination by rememberSaveable(directDestination) {
        mutableStateOf(directDestination ?: SettingsDestination.OVERVIEW)
    }
    var searchTarget by rememberSaveable { mutableStateOf<Int?>(null) }
    var searchToken by remember { mutableIntStateOf(0) }
    var guideDismissed by rememberSaveable(guideRoute) { mutableStateOf(false) }
    var settingsHelpRoute by rememberSaveable { mutableStateOf<GuideRoute?>(null) }
    val activeGuide = (settingsHelpRoute ?: guideRoute).takeUnless { guideDismissed }
    val pages = rememberSaveableStateHolder()
    val dismissGuide = { guideDismissed = true }
    val backToOverview = {
        dismissGuide()
        searchTarget = null
        destination = SettingsDestination.OVERVIEW
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) resumeTick++
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val app = context.applicationContext as Ts3MobileApplication
    val playbackPreference by app.playbackPreferences.state.collectAsStateWithLifecycle()
    val participantAudioPreference by app.participantAudioPreferences.state.collectAsStateWithLifecycle()
    val soundCuePreference by app.soundCuePreferences.state.collectAsStateWithLifecycle()

    val openFloatingPtt: (GuideRoute?) -> Unit = { route ->
        context.startActivity(context.guidedFloatingPttIntent(route))
        dismissGuide()
    }
    val openIdentity: (GuideRoute?) -> Unit = { route ->
        if (route == GuideRoute.IDENTITY) {
            context.startActivity(context.guidedIdentityIntent())
            dismissGuide()
        } else {
            onIdentityManagement()
        }
    }
    val openHealth = {
        onRefreshBackgroundRuntime()
        destination = SettingsDestination.NOTIFICATIONS
    }

    val routeMatchesDestination =
        activeGuide?.settings == destination ||
            (activeGuide?.settings == SettingsDestination.NOTIFICATIONS && destination == SettingsDestination.BACKGROUND)

    androidx.compose.runtime.CompositionLocalProvider(
        LocalLiveMicrophone provides state.liveMicrophone(onMicrophoneModeChanged),
        LocalSettingsSearchToken provides searchToken,
    ) {
        GuideDestinationTip(activeGuide.takeIf { routeMatchesDestination }) {
            when (destination) {
                SettingsDestination.APPEARANCE ->
                    StageSettings(
                        state,
                        previews,
                        searchTarget,
                        if (directDestination == SettingsDestination.APPEARANCE) onBack else backToOverview,
                        onViewChannel,
                    )
                SettingsDestination.AUDIO_DEVICES,
                SettingsDestination.PLAYBACK,
                ->
                    ListeningAudioSettingsScreen(
                        session = state,
                        playback = playbackPreference,
                        onPlaybackSelect = app.playbackPreferences::select,
                        onPlaybackRetry = app.playbackPreferences::reload,
                        onComparisonSelected = app.playbackPreferences::selectComparison,
                        onOutputSelected = onAudioOutputSelected,
                        onBack = backToOverview,
                        searchTarget = searchTarget,
                        listeningEnhancements = {
                            ListeningEnhancementsSection(
                                participantAudio = participantAudioPreference,
                                onPersistParticipantAudioChanged = app.participantAudioPreferences::setEnabled,
                                onPrioritySpeakerDuckingChanged = app.participantAudioPreferences::setPrioritySpeakerDucking,
                                onResetParticipantAudio = app.participantAudioPreferences::clearAll,
                                onReloadParticipantAudio = app.participantAudioPreferences::reload,
                                searchTarget = searchTarget,
                            )
                        },
                    )
                SettingsDestination.MICROPHONE ->
                    MicrophoneSettingsScreen(
                        searchTarget = searchTarget,
                        state = state,
                        snackbar = snackbar,
                        onChange = onMicrophonePreferenceEdit,
                        onBack = if (directDestination == SettingsDestination.MICROPHONE) onBack else backToOverview,
                        preferenceStatus = microphonePreferenceStatus,
                        onCommit = onMicrophonePreferenceCommit,
                        onRetry = onMicrophonePreferenceRetry,
                        onReset = onMicrophonePreferenceReset,
                        levels = microphoneLevels,
                        onPushToTalkChanged = onPushToTalkChanged,
                        onMicrophoneModeChanged = onMicrophoneModeChanged,
                        onAudioInputSelected = onAudioInputSelected,
                        trialController = microphoneTrial,
                    )
                SettingsDestination.SOUND_CUES ->
                    SoundCuesSettingsScreen(
                        settings = soundCuePreference.settings,
                        onModeSelected = app.soundCuePreferences::setMode,
                        onStyleSelected = app.soundCuePreferences::setStyle,
                        onPttCuesChanged = app.soundCuePreferences::setPttCues,
                        onSafetyMuteCueChanged = app.soundCuePreferences::setSafetyMuteCue,
                        onReconnectCuesChanged = app.soundCuePreferences::setReconnectCues,
                        onChannelMemberCuesChanged = app.soundCuePreferences::setChannelMemberCues,
                        onPokeCueChanged = app.soundCuePreferences::setPokeCue,
                        onPreview = onPreviewSoundCue,
                        onBack = backToOverview,
                        playbackMuted = state.playbackMuted,
                        safetyMuted = state.audioRouting.safetyMuted,
                    )
                SettingsDestination.NOTIFICATIONS,
                SettingsDestination.BACKGROUND,
                ->
                    BackgroundAndNotificationsScreen(
                        background = state.backgroundRuntime,
                        snackbar = snackbar,
                        onKeepCpuAwakeChanged = onKeepCpuAwakeChanged,
                        onBatterySettings = onBatterySettings,
                        onAppSettings = onAppSettings,
                        onOpenPrivateMessageChannel = {
                            dismissGuide()
                            onNotificationSettings()
                        },
                        onBack = backToOverview,
                        searchTarget = searchTarget,
                    )
                SettingsDestination.CHAT_HISTORY -> {
                    val identityVersion by app.identities.readVersion.collectAsStateWithLifecycle()
                    val profilesState by app.identityProfiles.state.collectAsStateWithLifecycle()
                    ChatHistorySettingsScreen(
                        history = app.chatHistory,
                        identity = identityVersion,
                        readIdentity = app.identities::snapshot,
                        onBack = backToOverview,
                        extraIdentities = profilesState.entries,
                    )
                }
                SettingsDestination.OVERVIEW ->
                    pages.SaveableStateProvider(SettingsDestination.OVERVIEW.name) {
                        SettingsOverviewScreen(
                            state = state,
                            resumeTick = resumeTick,
                            snackbar = snackbar,
                            activeGuide = activeGuide,
                            onDismissGuide = dismissGuide,
                            onNavigate = {
                                searchTarget = null
                                destination = it
                            },
                            onSearchResult = { page, target ->
                                searchTarget = target
                                searchToken += 1
                                if (page == SettingsDestination.NOTIFICATIONS) onRefreshBackgroundRuntime()
                                destination = page
                            },
                            onOpenFloatingPtt = { openFloatingPtt(activeGuide) },
                            onOpenIdentity = { openIdentity(activeGuide) },
                            onOpenHealth = openHealth,
                            onCheckUpdates = onCheckUpdates,
                            onOpenRepository = onOpenRepository,
                            onOpenIssues = onOpenIssues,
                            onBack = onBack,
                            onOpenBookmarkBackup = onOpenBookmarkBackup,
                            searchTarget = searchTarget,
                        )
                    }
                SettingsDestination.DIAGNOSTICS ->
                    SettingsPage(R.string.tab_diagnostics, backToOverview, snackbar) {
                        DiagnosticsPanel(state.diagnostics, onCopyDiagnostics, state.audioDiagnostics, onSaveDiagnostics, onMarkAudioIssue)
                    }
                SettingsDestination.FEATURE_HELP ->
                    FeatureHelpScreen(
                        snackbar = snackbar,
                        onTopicSelected = { topic ->
                            val route = topic.route
                            when {
                                route?.settings != null -> {
                                    settingsHelpRoute = route
                                    guideDismissed = false
                                    if (route.settings == SettingsDestination.NOTIFICATIONS ||
                                        route.settings == SettingsDestination.BACKGROUND
                                    ) {
                                        onRefreshBackgroundRuntime()
                                    }
                                    destination = route.settings
                                }
                                route == GuideRoute.FLOATING_SETUP || route == GuideRoute.FLOATING_USE -> openFloatingPtt(route)
                                route == GuideRoute.IDENTITY -> openIdentity(route)
                                else -> onHelpTopicRequested(topic.title)
                            }
                        },
                        onBack = backToOverview,
                    )
                SettingsDestination.ABOUT ->
                    AboutUpdatesScreen(
                        onCheckUpdates = onCheckUpdates,
                        onOpenIssues = onOpenIssues,
                        onOpenRepository = onOpenRepository,
                        onBack = backToOverview,
                    )
            }
        }
    }
}
