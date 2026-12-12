package io.github.ts3mobile.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.service.audioControlKey
import io.github.ts3mobile.protocol.Ts3Participant

@Composable
internal fun ParticipantAvatarTile(
    participant: Ts3Participant,
    previews: ServerImagePreviewScope?,
    visible: Boolean,
    isSpeaking: Boolean = participant.isTalking,
) {
    val (icon, statusLabel) =
        when {
            isSpeaking -> UiIcon.Audio to R.string.participant_talking
            participant.isInputMuted -> UiIcon.MicOff to R.string.participant_input_muted
            participant.isOutputMuted -> UiIcon.VolumeOff to R.string.participant_output_muted
            else -> UiIcon.User to null
        }
    val status = statusLabel?.let { stringResource(it) }
    val avatar = participant.avatar
    var bitmap by remember(avatar, previews) { mutableStateOf(avatar?.let { previews?.cachedAvatar(it) }) }
    LaunchedEffect(avatar, previews, visible) {
        if (visible && bitmap == null && avatar != null && previews != null) bitmap = previews.loadAvatar(avatar)
    }
    val previewLabel = stringResource(R.string.server_image_avatar)
    Box(
        Modifier.size(40.dp).then(
            if (avatar != null && previews != null) {
                Modifier.clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button) { previews.open(ServerImageTarget.Participant(participant.id), avatar) }
                    .semantics {
                        contentDescription = previewLabel
                        if (status != null) stateDescription = status
                    }
            } else {
                Modifier.semantics { if (status != null) contentDescription = status }
            },
        ),
    ) {
        val thumbnail = previews?.uploadedThumbnail(avatar) ?: bitmap
        if (thumbnail == null) {
            DefaultAvatar(participant.nickname, participant.audioControlKey(), Modifier.fillMaxSize())
        } else {
            Image(
                remember(thumbnail) { thumbnail.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag("participant_avatar_thumbnail"),
                contentScale = ContentScale.Crop,
            )
        }
        if (status != null) {
            val colors = MaterialTheme.colorScheme
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).size(16.dp),
                shape = MaterialTheme.shapes.extraSmall,
                color = if (isSpeaking) colors.primaryContainer else colors.surfaceVariant,
                contentColor = if (isSpeaking) colors.onPrimaryContainer else colors.onSurfaceVariant,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (isSpeaking) {
                        SpeakingWaveIcon(null, colors.onPrimaryContainer, Modifier.size(11.dp))
                    } else {
                        AppIcon(icon, null, Modifier.size(11.dp))
                    }
                }
            }
        }
    }
}
