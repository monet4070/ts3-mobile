package io.github.ts3mobile.app.ui

import android.app.Activity
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.BuildConfig
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.appearance.InlineAppearanceSection
import io.github.ts3mobile.app.identity.IdentityOperationException
import io.github.ts3mobile.app.probe.FloatingPttStyle
import io.github.ts3mobile.app.probe.floatingPttStyle
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.settings.SoundCueMode
import io.github.ts3mobile.app.settings.SoundCueStyle

@Composable
internal fun SettingsOverviewScreen(
    state: TeamSpeakServiceState,
    resumeTick: Int,
    snackbar: SnackbarHostState,
    activeGuide: GuideRoute?,
    onDismissGuide: () -> Unit,
    onNavigate: (SettingsDestination) -> Unit,
    onSearchResult: (SettingsDestination, Int) -> Unit = { page, _ -> onNavigate(page) },
    onOpenFloatingPtt: () -> Unit,
    onOpenIdentity: () -> Unit,
    onOpenHealth: () -> Unit,
    onCheckUpdates: () -> Unit,
    onOpenRepository: () -> Unit,
    onOpenIssues: () -> Unit = {},
    onBack: () -> Unit,
    onOpenBookmarkBackup: (() -> Unit)? = null,
    searchTarget: Int? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext as Ts3MobileApplication
    val soundCuePreference by app.soundCuePreferences.state.collectAsStateWithLifecycle()
    val appearanceState by app.appearance.state.collectAsStateWithLifecycle()
    val appLanguage by app.appLocale.language.collectAsStateWithLifecycle()
    val chatHistoryState by app.chatHistory.state.collectAsStateWithLifecycle()

    LaunchedEffect(resumeTick) { app.appLocale.refresh(context) }

    val notificationStatus = remember(resumeTick, context) { context.readNotificationChannelStatus() }
    val overlayAllowed = remember(resumeTick, context) { Settings.canDrawOverlays(context) }
    val pttStyle = remember(resumeTick, context) { context.floatingPttStyle }

    val selectedOutput = state.audioRouting.selectedRoute.resolveLabel(context)
    val micShortValue = stringResource(state.microphoneMode.settingsLabelResource)
    val pttShortValue =
        if (overlayAllowed) {
            stringResource(if (pttStyle == FloatingPttStyle.MINIMAL) R.string.ptt_minimal_style else R.string.ptt_standard_style)
        } else {
            null
        }
    val soundCueShortValue =
        when (soundCuePreference.settings.mode) {
            SoundCueMode.EARCON_AND_HAPTIC ->
                stringResource(
                    when (soundCuePreference.settings.style) {
                        SoundCueStyle.CLASSIC_VOICE -> R.string.sound_cues_style_classic_voice_short
                        SoundCueStyle.COMPACT_TONES -> R.string.sound_cues_style_compact_tones_short
                    },
                )
            SoundCueMode.HAPTIC_ONLY -> stringResource(R.string.sound_cues_mode_haptic)
            SoundCueMode.OFF -> stringResource(R.string.sound_cues_mode_off)
        }

    val batteryExempt = state.backgroundRuntime.batteryOptimizationExempt
    val notifBlocked = !notificationStatus.appEnabled || notificationStatus.disabledCount > 0
    val healthNeedsAttention = !batteryExempt || notifBlocked

    val identityVersion by app.identities.readVersion.collectAsStateWithLifecycle()
    var identitySummary by remember(identityVersion) { mutableIntStateOf(R.string.identity_loading) }
    var identityUnreadable by remember(identityVersion) { mutableIntStateOf(0) }
    LaunchedEffect(identityVersion) {
        if (identityVersion.changing) {
            identitySummary = R.string.identity_loading
            identityUnreadable = 0
        } else {
            try {
                val identity = app.identities.snapshot()
                identityUnreadable = if (identity.unreadable) 1 else 0
                identitySummary =
                    when {
                        identity.unreadable -> R.string.settings_summary_identity_unreadable
                        identity.active == null -> R.string.settings_summary_identity_empty
                        else -> R.string.settings_summary_identity_encrypted
                    }
            } catch (_: IdentityOperationException) {
                identityUnreadable = 1
                identitySummary = R.string.settings_summary_identity_unreadable
            }
        }
    }

    val diagnosticsValue =
        if (state.audioDiagnostics.sessions > 0) {
            pluralStringResource(
                R.plurals.settings_summary_diagnostics_count,
                state.audioDiagnostics.sessions,
                state.audioDiagnostics.sessions,
            )
        } else {
            null
        }

    val attentionCount =
        (if (!batteryExempt) 1 else 0) + (if (notifBlocked) 1 else 0) + (if (!overlayAllowed) 1 else 0)

    GuideSettingsEntry(activeGuide, onDismissGuide) {
        SettingsPage(R.string.settings_title, onBack, snackbar, actions = {
            if (activeGuide == null) SettingsSearch(onSearchResult, onOpenFloatingPtt, onOpenIdentity, onOpenBookmarkBackup)
        }) {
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
                        valueText = selectedOutput,
                        guideTarget = GuideAnchor.SETTINGS_PLAYBACK,
                    ) { onNavigate(SettingsDestination.AUDIO_DEVICES) },
                    SettingsAction(
                        R.string.microphone_settings,
                        UiIcon.Mic,
                        valueText = micShortValue,
                        guideTarget = GuideAnchor.SETTINGS_MICROPHONE,
                    ) { onNavigate(SettingsDestination.MICROPHONE) },
                    SettingsAction(
                        R.string.sound_cues_title,
                        UiIcon.Volume,
                        valueText = soundCueShortValue,
                    ) { onNavigate(SettingsDestination.SOUND_CUES) },
                    SettingsAction(
                        R.string.settings_floating_ptt,
                        UiIcon.FloatingPtt,
                        valueText = pttShortValue,
                        badgeText = if (!overlayAllowed) stringResource(R.string.settings_badge_needs_permission) else null,
                        badgeTone = if (!overlayAllowed) SettingsBadgeTone.WARNING else null,
                        guideTarget = GuideAnchor.SETTINGS_FLOATING,
                        onClick = onOpenFloatingPtt,
                    ),
                ),
                R.string.settings_voice_and_audio,
            )

            SettingsChannelChatGroup(
                chatHistoryEnabled = chatHistoryState.enabled,
                onOpenChatHistory = { onNavigate(SettingsDestination.CHAT_HISTORY) },
                searchTarget = searchTarget,
            )

            SettingsActionGroup(
                buildList {
                    add(
                        SettingsAction(
                            R.string.identity_title,
                            UiIcon.Shield,
                            valueText = if (identityUnreadable == 0) stringResource(identitySummary) else null,
                            badgeText = if (identityUnreadable != 0) stringResource(identitySummary) else null,
                            badgeTone = if (identityUnreadable != 0) SettingsBadgeTone.WARNING else null,
                            guideTarget = GuideAnchor.SETTINGS_IDENTITY,
                            onClick = onOpenIdentity,
                        ),
                    )
                    if (onOpenBookmarkBackup != null) {
                        add(
                            SettingsAction(
                                R.string.bookmark_backup_title,
                                UiIcon.Archive,
                                valueText = stringResource(R.string.settings_value_export_restore),
                                onClick = onOpenBookmarkBackup,
                            ),
                        )
                    }
                    add(
                        SettingsAction(
                            R.string.background_and_notifications_title,
                            UiIcon.Battery,
                            valueText = if (!healthNeedsAttention) stringResource(R.string.settings_value_healthy) else null,
                            badgeText = if (healthNeedsAttention) stringResource(R.string.settings_badge_attention) else null,
                            badgeTone = if (healthNeedsAttention) SettingsBadgeTone.WARNING else null,
                            guideTarget = GuideAnchor.NOTIFICATION_SETTINGS,
                            onClick = onOpenHealth,
                        ),
                    )
                },
                R.string.settings_identity_backup_keepalive,
            )

            Box(
                Modifier.searchTarget(
                    searchTarget == R.string.appearance_title || searchTarget == R.string.appearance_dark,
                ),
            ) {
                InlineAppearanceSection(
                    state = appearanceState,
                    onSelect = app.appearance::select,
                    onRetry = app.appearance::retry,
                    onReset = app.appearance::reset,
                    enabled = activeGuide == null,
                )
            }

            StageSettingsEntry { onNavigate(SettingsDestination.APPEARANCE) }

            Box(
                Modifier.searchTarget(
                    searchTarget == R.string.language_section_title || searchTarget == R.string.language_title,
                ),
            ) {
                InlineLanguageSection(
                    selected = appLanguage,
                    onSelect = { selected ->
                        if (app.appLocale.select(context, selected)) {
                            (context as? Activity)?.recreate()
                        }
                    },
                    enabled = activeGuide == null,
                )
            }

            SettingsActionGroup(
                listOf(
                    SettingsAction(
                        R.string.guide_help,
                        UiIcon.Search,
                    ) { onNavigate(SettingsDestination.FEATURE_HELP) },
                    SettingsAction(
                        R.string.tab_diagnostics,
                        UiIcon.Activity,
                        valueText = diagnosticsValue,
                        guideTarget = GuideAnchor.SETTINGS_DIAGNOSTICS,
                    ) { onNavigate(SettingsDestination.DIAGNOSTICS) },
                ),
                R.string.settings_help_and_support,
            )

            SettingsActionGroup(
                listOf(
                    SettingsAction(
                        R.string.updates_title,
                        UiIcon.Refresh,
                        valueText = stringResource(R.string.settings_value_version, BuildConfig.VERSION_NAME),
                        onClick = if (activeGuide == null) onCheckUpdates else null,
                    ),
                    SettingsAction(
                        R.string.about_feedback_action,
                        UiIcon.Chat,
                        external = true,
                        onClick = if (activeGuide == null) onOpenIssues else null,
                    ),
                    SettingsAction(
                        R.string.about_github_action,
                        UiIcon.Star,
                        external = true,
                        onClick = if (activeGuide == null) onOpenRepository else null,
                    ),
                ),
                R.string.about_updates_title,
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
        shape = RoundedCornerShape(18.dp),
        color = colors.tertiaryContainer,
        contentColor = colors.onTertiaryContainer,
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(UiIcon.Info, null, Modifier.size(18.dp), tint = colors.onTertiaryContainer)
            Text(
                pluralStringResource(R.plurals.settings_attention_title, issueCount, issueCount),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
            )
            AppIcon(UiIcon.ChevronRight, null, Modifier.size(16.dp), tint = colors.onTertiaryContainer)
        }
    }
}
