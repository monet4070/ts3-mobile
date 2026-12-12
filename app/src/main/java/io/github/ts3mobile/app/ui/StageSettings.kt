package io.github.ts3mobile.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.Ts3MobileApplication
import io.github.ts3mobile.app.appearance.AvatarStyle
import io.github.ts3mobile.app.appearance.InlineAppearanceSection
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.appearance.STAGE_RATIO
import io.github.ts3mobile.app.appearance.StageBackground
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.app.service.isParticipantSpeaking
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
internal fun StageSettings(
    state: TeamSpeakServiceState,
    previews: ServerImagePreviewScope?,
    target: Int?,
    onBack: () -> Unit,
    onViewChannel: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as Ts3MobileApplication
    val store = app.stageAppearance
    val stage = LocalStage.current
    val theme by app.appearance.state.collectAsStateWithLifecycle()
    val connected = state.status.phase == ConnectionPhase.CONNECTED
    val preview: @Composable () -> Unit = { StagePreview(state, previews) }
    SettingsPage(R.string.appearance_title, onBack) {
        Box(Modifier.fillMaxWidth().aspectRatio(STAGE_RATIO).clip(RoundedCornerShape(20.dp))) {
            StageArtwork(Modifier.matchParentSize())
            preview()
        }
        if (connected) Button(onClick = onViewChannel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.stage_return)) }
        if (stage.failed) {
            Text(stringResource(R.string.stage_store_error), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = store::reload) { Text(stringResource(R.string.action_retry_control)) }
        }
        InlineAppearanceSection(
            theme,
            app.appearance::select,
            app.appearance::retry,
            app.appearance::reset,
            title = R.string.appearance_mode_title,
        )
        SettingsSection(
            stringResource(R.string.stage_background),
            UiIcon.Image,
            Modifier.searchTarget(target == R.string.stage_background),
        ) {
            val options = StageBackground.entries.filter { it != StageBackground.CUSTOM || stage.photo != null }
            val columns = if (LocalDensity.current.fontScale > 1.35f) 1 else 2
            options.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { option ->
                        val selected = option == stage.background
                        val palette = MaterialTheme.colorScheme
                        Surface(
                            modifier = Modifier.weight(1f).searchTarget(target == option.label),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) palette.primary else palette.outlineVariant),
                            color = if (selected) palette.primaryContainer else palette.surface,
                        ) {
                            Column(Modifier.selectable(selected, !stage.loading, Role.RadioButton) { store.select(option) }) {
                                StageArtwork(Modifier.fillMaxWidth().aspectRatio(STAGE_RATIO), option, preview = true)
                                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(option.label), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                    if (selected) AppIcon(UiIcon.Check, null, Modifier.size(16.dp), palette.onPrimaryContainer)
                                }
                            }
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
            Box(Modifier.searchTarget(target == R.string.stage_choose || (stage.photo == null && target == R.string.stage_custom))) {
                Column { StagePhotoPicker(store, preview) }
            }
        }
        SettingsSection(stringResource(R.string.stage_avatar), UiIcon.User, Modifier.searchTarget(target == R.string.stage_avatar)) {
            Text(stringResource(R.string.stage_avatar_hint), style = MaterialTheme.typography.bodyMedium)
            AvatarStyle.entries.forEach { style ->
                Box(Modifier.searchTarget(target == style.label)) {
                    SettingsChoiceCard(
                        stringResource(style.label),
                        style == stage.avatar,
                        !stage.loading,
                        { DefaultAvatar("E", "E", Modifier.size(38.dp), style) },
                        { store.select(style) },
                    )
                }
            }
        }
        SettingsToggleRow(
            stringResource(R.string.stage_motion),
            stage.reduceMotion,
            store::reduceMotion,
            enabled = !stage.loading,
            modifier = Modifier.searchTarget(target == R.string.stage_motion),
        )
    }
}

@Composable
private fun StagePreview(
    state: TeamSpeakServiceState,
    previews: ServerImagePreviewScope?,
) {
    val online = state.status.phase == ConnectionPhase.CONNECTED
    val channel = state.snapshot.currentChannelId
    val peers =
        state.snapshot.participants.filter { online && it.channelId == channel }
            .sortedBy {
                if (it.id == state.snapshot.ownClientId) {
                    0
                } else if (state.isParticipantSpeaking(it)) {
                    1
                } else {
                    2
                }
            }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.serverLabel?.takeIf { online } ?: stringResource(R.string.stage_preview),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                color = StageInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AppIcon(UiIcon.Headphones, null, tint = StageInk)
            AppIcon(UiIcon.More, null, Modifier.padding(start = 16.dp), tint = StageInk)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (peers.isEmpty()) {
                listOf("林", "E", "青").forEach { DefaultAvatar(it, it, Modifier.size(36.dp)) }
            } else {
                peers.take(4).forEach { member ->
                    StageAvatar(member, previews, Modifier.size(36.dp))
                }
                if (peers.size > 4) Text("+" + (peers.size - 4), color = StageInk)
            }
        }
    }
}

@Composable
internal fun StageSettingsEntry(onOpen: () -> Unit) {
    val stage = LocalStage.current
    val summary = stringResource(stage.background.label) + " · " + stringResource(stage.avatar.label)
    SettingsActionGroup(listOf(SettingsAction(R.string.stage_title, UiIcon.Image, detailText = summary, onClick = onOpen)))
}
