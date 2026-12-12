package io.github.ts3mobile.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ChannelAttachment
import io.github.ts3mobile.protocol.ChannelFileFailure

@Composable
internal fun ChatInlineImageCard(
    file: ChannelAttachment,
    scope: ChatInlineImageScope,
    onOpenFull: (ChannelAttachment) -> Unit,
) {
    DisposableEffect(scope, file.channelId, file.directory, file.fileName) {
        val stopObserving = scope.observeVisible(file)
        onDispose(stopObserving)
    }
    val state = scope.stateFor(file)
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("chat_inline_image_${file.fileName}")
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    when (val current = scope.stateFor(file)) {
                        is ChatInlineImageState.Manual -> scope.request(file, userInitiated = true)
                        is ChatInlineImageState.Failed ->
                            if (current.reason.isTransientInlineFailure()) {
                                scope.request(file, userInitiated = true)
                            } else {
                                onOpenFull(file)
                            }
                        else -> onOpenFull(file)
                    }
                },
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        when (state) {
            is ChatInlineImageState.Ready ->
                if (!state.bitmap.isRecycled) {
                    Image(
                        bitmap = state.bitmap.asImageBitmap(),
                        contentDescription = file.fileName,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp, max = 220.dp),
                        contentScale = ContentScale.Crop,
                    )
                }
            ChatInlineImageState.Loading ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.chat_inline_image_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            ChatInlineImageState.Manual ->
                InlineImagePlaceholder(
                    title = file.fileName,
                    subtitle = stringResource(R.string.chat_inline_image_tap_preview),
                )
            ChatInlineImageState.TooLarge ->
                InlineImagePlaceholder(
                    title = file.fileName,
                    subtitle = stringResource(R.string.chat_inline_image_too_large),
                )
            is ChatInlineImageState.Failed ->
                InlineImagePlaceholder(
                    title = file.fileName,
                    subtitle =
                        stringResource(
                            state.reason?.fileMessage() ?: R.string.channel_files_image_decode_failed,
                        ),
                )
        }
    }
}

@Composable
private fun InlineImagePlaceholder(
    title: String,
    subtitle: String,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AppIcon(UiIcon.Image, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun ChannelFileFailure?.isTransientInlineFailure(): Boolean =
    this == ChannelFileFailure.BUSY ||
        this == ChannelFileFailure.TIMED_OUT ||
        this == ChannelFileFailure.RECONNECT_REQUIRED
