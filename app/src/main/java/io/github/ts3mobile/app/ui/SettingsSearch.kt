package io.github.ts3mobile.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.AvatarStyle
import io.github.ts3mobile.app.appearance.StageBackground

internal val LocalSettingsSearchToken = compositionLocalOf { 0 }

private val searchableSettings =
    mapOf(
        SettingsDestination.APPEARANCE to listOf(
            R.string.stage_title, R.string.stage_background, R.string.stage_choose, R.string.stage_avatar, R.string.stage_motion,
        ) + StageBackground.entries.map { it.label } + AvatarStyle.entries.map { it.label },
        SettingsDestination.MICROPHONE to
            listOf(
                R.string.microphone_settings, R.string.microphone_gate_threshold, R.string.microphone_noise_suppression,
                R.string.microphone_echo_cancellation, R.string.microphone_input_volume, R.string.microphone_mode_section_title,
            ),
        SettingsDestination.AUDIO_DEVICES to
            listOf(
                R.string.listening_audio_settings_title,
                R.string.audio_device_output_title,
                R.string.priority_speaker_ducking_title,
                R.string.participant_audio_persist_title,
                R.string.playback_profile_title,
            ),
        SettingsDestination.OVERVIEW to
            listOf(
                R.string.moderation_settings_title,
                R.string.chat_image_preview_short_title,
                R.string.appearance_title,
                R.string.appearance_dark,
                R.string.language_section_title,
                R.string.language_title,
            ),
        SettingsDestination.SOUND_CUES to listOf(R.string.sound_cues_title),
        SettingsDestination.NOTIFICATIONS to
            listOf(
                R.string.background_and_notifications_title, R.string.stage_health_search, R.string.private_message_notification_settings,
                R.string.background_battery_exempt, R.string.background_keep_cpu_awake,
            ),
        SettingsDestination.CHAT_HISTORY to listOf(R.string.chat_history_title),
        SettingsDestination.DIAGNOSTICS to listOf(R.string.tab_diagnostics, R.string.stage_stats_search),
        SettingsDestination.FEATURE_HELP to listOf(R.string.guide_help),
        SettingsDestination.ABOUT to listOf(R.string.about_updates_title, R.string.about_feedback_action),
    )

@Composable
internal fun SettingsSearch(
    navigate: (SettingsDestination, Int) -> Unit,
    openFloating: () -> Unit,
    openIdentity: () -> Unit,
    openBookmarkBackup: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val title = stringResource(R.string.stage_search)
    IconButton(onClick = { open = true }) { AppIcon(UiIcon.Search, title) }
    if (!open) return
    SessionSheet(title, { open = false }) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(title) },
            trailingIcon =
                if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            AppIcon(UiIcon.Close, stringResource(R.string.stage_search_clear))
                        }
                    }
                } else {
                    null
                },
        )
        val results =
            buildList<Pair<Int, () -> Unit>> {
                searchableSettings.forEach { (page, labels) ->
                    labels.forEach { label -> add(label to { navigate(page, label) }) }
                }
                add(R.string.settings_floating_ptt to openFloating)
                add(R.string.ptt_idle_opacity_title to openFloating)
                add(R.string.ptt_edge_snap_title to openFloating)
                add(R.string.quick_tile_settings_title to openFloating)
                add(R.string.identity_title to openIdentity)
                add(R.string.identity_security_section_title to openIdentity)
                add(R.string.identity_profiles_title to openIdentity)
                if (openBookmarkBackup != null) {
                    add(R.string.bookmark_backup_title to openBookmarkBackup)
                }
            }
        var found = false
        results.forEach { (label, action) ->
            val text = stringResource(label)
            if (text.contains(query.trim(), ignoreCase = true)) {
                found = true
                DropdownMenuItem(text = { Text(text) }, onClick = {
                    open = false
                    action()
                })
            }
        }
        if (!found) Text(stringResource(R.string.stage_search_empty))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.searchTarget(active: Boolean): Modifier {
    if (!active) return this
    val token = LocalSettingsSearchToken.current
    val requester = remember { BringIntoViewRequester() }
    val highlightAlpha = remember { Animatable(0f) }
    LaunchedEffect(requester, token) {
        androidx.compose.runtime.withFrameNanos { }
        requester.bringIntoView()
        highlightAlpha.snapTo(0.45f)
        highlightAlpha.animateTo(0f, tween(durationMillis = 900))
    }
    return this
        .background(
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = highlightAlpha.value),
            RoundedCornerShape(14.dp),
        )
        .bringIntoViewRequester(requester)
}
