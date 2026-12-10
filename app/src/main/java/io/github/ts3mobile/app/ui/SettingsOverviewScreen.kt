package io.github.ts3mobile.app.ui

import android.app.Activity
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.BuildConfig
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.appearance.InlineAppearanceSection
import io.github.ts3mobile.app.identity.IdentityOperationException
import io.github.ts3mobile.app.probe.FloatingPttStyle
import io.github.ts3mobile.app.probe.autoShowFloatingPtt
import io.github.ts3mobile.app.probe.floatingPttIdleOpacityPercent
import io.github.ts3mobile.app.probe.floatingPttStyle
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.SoundCueMode
import io.github.ts3mobile.app.settings.SoundCueStyle
import io.github.ts3mobile.audio.opus.ReceiveDelayProfile

@Composable
internal fun SettingsOverviewScreen(
    state: TeamSpeakServiceState,
    resumeTick: Int,
    snackbar: SnackbarHostState,
    activeGuide: GuideRoute?,
    onDismissGuide: () -> Unit,
    onNavigate: (SettingsDestination) -> Unit,
    onOpenFloatingPtt: () -> Unit,
    onOpenIdentity: () -> Unit,
    onOpenHealth: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenRepository: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as Ts3MobileApplication
    val playbackPreference by app.playbackPreferences.state.collectAsStateWithLifecycle()
    val participantAudioPreference by app.participantAudioPreferences.state.collectAsStateWithLifecycle()
    val soundCuePreference by app.soundCuePreferences.state.collectAsStateWithLifecycle()
    val appearanceState by app.appearance.state.collectAsStateWithLifecycle()
    val appLanguage by app.appLocale.language.collectAsStateWithLifecycle()
    val chatHistoryState by app.chatHistory.state.collectAsStateWithLifecycle()

    LaunchedEffect(resumeTick) { app.appLocale.refresh(context) }

    val notificationStatus = remember(resumeTick, context) { context.readNotificationChannelStatus() }
    val overlayAllowed = remember(resumeTick, context) { Settings.canDrawOverlays(context) }
    val pttStyle = remember(resumeTick, context) { context.floatingPttStyle }
    val pttAutoShow = remember(resumeTick, context) { context.autoShowFloatingPtt }
    val pttOpacity = remember(resumeTick, context) { context.floatingPttIdleOpacityPercent }

    val selectedOutput = state.audioRouting.selectedRoute.resolveLabel(context)
    val playbackSummary =
        stringResource(
            when (playbackPreference.profile) {
                ReceiveDelayProfile.BALANCED -> R.string.playback_profile_balanced
                ReceiveDelayProfile.STABILITY, null -> R.string.playback_profile_stability
            },
        )
    val listeningSummary = stringResource(R.string.settings_summary_pair, selectedOutput, playbackSummary)
    val micSummary =
        stringResource(
            R.string.settings_summary_pair,
            stringResource(state.microphoneMode.settingsLabelResource),
            stringResource(
                if (state.microphoneSettings.noiseSuppression) {
                    R.string.settings_summary_rnnoise_on
                } else {
                    R.string.settings_summary_rnnoise_off
                },
            ),
        )
    val pttSummary =
        if (!overlayAllowed) {
            stringResource(R.string.settings_summary_ptt_needs_permission)
        } else {
            stringResource(
                R.string.settings_summary_pair,
                stringResource(
                    if (pttStyle == FloatingPttStyle.MINIMAL) R.string.ptt_minimal_style else R.string.ptt_standard_style,
                ),
                if (pttAutoShow) {
                    stringResource(R.string.settings_summary_ptt_auto)
                } else {
                    stringResource(R.string.ptt_live_preview_opacity, pttOpacity)
                },
            )
        }
    val soundCueSummary =
        when (soundCuePreference.settings.mode) {
            SoundCueMode.EARCON_AND_HAPTIC ->
                stringResource(
                    R.string.settings_summary_pair,
                    stringResource(
                        when (soundCuePreference.settings.style) {
                            SoundCueStyle.CLASSIC_VOICE -> R.string.sound_cues_style_classic_voice_short
                            SoundCueStyle.COMPACT_TONES -> R.string.sound_cues_style_compact_tones_short
                        },
                    ),
                    stringResource(R.string.sound_cues_mode_both),
                )
            SoundCueMode.HAPTIC_ONLY -> stringResource(R.string.sound_cues_mode_haptic)
            SoundCueMode.OFF -> stringResource(R.string.sound_cues_mode_off)
        }

    val batteryExempt = state.backgroundRuntime.batteryOptimizationExempt
    val notifBlocked = !notificationStatus.appEnabled || notificationStatus.disabledCount > 0
    val healthNeedsAttention = !batteryExempt || notifBlocked
    val healthSummary =
        when {
            !notificationStatus.appEnabled -> stringResource(R.string.notifications_app_disabled)
            notificationStatus.disabledCount > 0 ->
                pluralStringResource(
                    R.plurals.notifications_summary_missing,
                    notificationStatus.disabledCount,
                    notificationStatus.disabledCount,
                )
            !batteryExempt -> stringResource(R.string.settings_summary_battery_restricted)
            else -> stringResource(R.string.settings_summary_health_ready)
        }

    val identityVersion by app.identities.readVersion.collectAsStateWithLifecycle()
    var identitySummary by remember(identityVersion) { mutableIntStateOf(R.string.identity_loading) }
    LaunchedEffect(identityVersion) {
        identitySummary =
            if (identityVersion.changing) {
                R.string.identity_loading
            } else {
                try {
                    val identity = app.identities.snapshot()
                    when {
                        identity.unreadable -> R.string.settings_summary_identity_unreadable
                        identity.active == null -> R.string.settings_summary_identity_empty
                        else -> R.string.settings_summary_identity_encrypted
                    }
                } catch (_: IdentityOperationException) {
                    R.string.settings_summary_identity_unreadable
                }
            }
    }

    val localDataSummary =
        stringResource(
            R.string.settings_summary_pair,
            stringResource(
                if (chatHistoryState.enabled) R.string.settings_summary_chat_history_on else R.string.settings_summary_chat_history_off,
            ),
            stringResource(R.string.participant_audio_saved_count, participantAudioPreference.entries.size),
        )
    val diagnosticsSummary =
        pluralStringResource(
            R.plurals.settings_summary_diagnostics_count,
            state.audioDiagnostics.sessions,
            state.audioDiagnostics.sessions,
        )

    val attentionCount =
        (if (!batteryExempt) 1 else 0) + (if (notifBlocked) 1 else 0) + (if (!overlayAllowed) 1 else 0)

    GuideSettingsEntry(activeGuide, onDismissGuide) {
        SettingsPage(R.string.settings_title, onBack, snackbar) {
            if (attentionCount > 0 && activeGuide == null) {
                SettingsAttentionBanner(
                    issueCount = attentionCount,
                    onClick = if (healthNeedsAttention) onOpenHealth else onOpenFloatingPtt,
                )
            }

            SettingsActionGroup(
                listOf(
                    SettingsAction(
                        R.string.listening_audio_settings_title,
                        UiIcon.Audio,
                        detailText = listeningSummary,
                        guideTarget = GuideAnchor.SETTINGS_PLAYBACK,
                    ) { onNavigate(SettingsDestination.AUDIO_DEVICES) },
                    SettingsAction(
                        R.string.microphone_settings,
                        UiIcon.Mic,
                        detailText = micSummary,
                        guideTarget = GuideAnchor.SETTINGS_MICROPHONE,
                    ) { onNavigate(SettingsDestination.MICROPHONE) },
                    SettingsAction(
                        R.string.settings_floating_ptt,
                        UiIcon.FloatingPtt,
                        detailText = pttSummary,
                        badgeText = if (!overlayAllowed) stringResource(R.string.settings_badge_needs_permission) else null,
                        badgeTone = if (!overlayAllowed) SettingsBadgeTone.WARNING else null,
                        guideTarget = GuideAnchor.SETTINGS_FLOATING,
                        onClick = onOpenFloatingPtt,
                    ),
                    SettingsAction(
                        R.string.sound_cues_title,
                        UiIcon.Volume,
                        detailText = soundCueSummary,
                    ) { onNavigate(SettingsDestination.SOUND_CUES) },
                ),
                R.string.settings_voice_and_audio,
            )

            SettingsActionGroup(
                listOf(
                    SettingsAction(
                        R.string.background_and_notifications_title,
                        UiIcon.Battery,
                        detailText = healthSummary,
                        badgeText =
                            stringResource(
                                if (healthNeedsAttention) R.string.settings_badge_attention else R.string.settings_badge_ready,
                            ),
                        badgeTone = if (healthNeedsAttention) SettingsBadgeTone.WARNING else SettingsBadgeTone.OK,
                        guideTarget = GuideAnchor.NOTIFICATION_SETTINGS,
                        onClick = onOpenHealth,
                    ),
                    SettingsAction(
                        R.string.identity_title,
                        UiIcon.Shield,
                        detail = identitySummary,
                        guideTarget = GuideAnchor.SETTINGS_IDENTITY,
                        onClick = onOpenIdentity,
                    ),
                    SettingsAction(
                        R.string.local_data_title,
                        UiIcon.History,
                        detailText = localDataSummary,
                        guideTarget = GuideAnchor.SETTINGS_HISTORY,
                    ) { onNavigate(SettingsDestination.CHAT_HISTORY) },
                ),
                R.string.settings_reliability_identity_data,
            )

            InlineAppearanceSection(
                state = appearanceState,
                onSelect = app.appearance::select,
                onRetry = app.appearance::retry,
                onReset = app.appearance::reset,
                enabled = activeGuide == null,
            )

            InlineLanguageSection(
                selected = appLanguage,
                onSelect = { selected ->
                    if (app.appLocale.select(context, selected)) {
                        (context as? Activity)?.recreate()
                    }
                },
                enabled = activeGuide == null,
            )

            SettingsActionGroup(
                listOf(
                    SettingsAction(
                        R.string.guide_help,
                        UiIcon.Search,
                        detailText = stringResource(R.string.settings_summary_guide_count, guideTopics.size),
                    ) { onNavigate(SettingsDestination.FEATURE_HELP) },
                    SettingsAction(
                        R.string.tab_diagnostics,
                        UiIcon.Activity,
                        detailText = diagnosticsSummary,
                        guideTarget = GuideAnchor.SETTINGS_DIAGNOSTICS,
                    ) { onNavigate(SettingsDestination.DIAGNOSTICS) },
                ),
                R.string.settings_help_and_support,
            )

            InlineAboutAndUpdatesCard(
                enabled = activeGuide == null,
                onCheckUpdates = onCheckUpdates,
                onOpenRepository = onOpenRepository,
            )
        }
    }
}

@Composable
private fun SettingsAttentionBanner(
    issueCount: Int,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(UiIcon.Info, null, Modifier.size(20.dp), tint = colors.onTertiaryContainer)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    pluralStringResource(R.plurals.settings_attention_title, issueCount, issueCount),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(R.string.settings_attention_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            AppIcon(UiIcon.ChevronRight, null, Modifier.size(16.dp), tint = colors.onTertiaryContainer)
        }
    }
}

@Composable
private fun InlineAboutAndUpdatesCard(
    enabled: Boolean,
    onCheckUpdates: () -> Unit,
    onOpenRepository: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.about_updates_title), Modifier.padding(start = 4.dp).semantics { heading() })
        Panel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.about_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        stringResource(R.string.about_open_source_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (LocalDensity.current.fontScale > 1.3f) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FeatureAction(
                            UiIcon.Refresh,
                            stringResource(R.string.updates_title),
                            onCheckUpdates,
                            Modifier.fillMaxWidth(),
                            enabled = enabled,
                            style = FeatureActionStyle.PRIMARY,
                        )
                        FeatureAction(
                            UiIcon.Star,
                            stringResource(R.string.about_github_action),
                            onOpenRepository,
                            Modifier.fillMaxWidth(),
                            enabled = enabled,
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FeatureAction(
                            UiIcon.Refresh,
                            stringResource(R.string.updates_title),
                            onCheckUpdates,
                            Modifier.weight(1f),
                            enabled = enabled,
                            style = FeatureActionStyle.PRIMARY,
                        )
                        FeatureAction(
                            UiIcon.Star,
                            stringResource(R.string.about_github_action),
                            onOpenRepository,
                            Modifier.weight(1f),
                            enabled = enabled,
                        )
                    }
                }
            }
        }
    }
}
