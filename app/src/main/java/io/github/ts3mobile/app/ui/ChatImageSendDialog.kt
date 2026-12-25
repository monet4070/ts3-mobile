package io.github.ts3mobile.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.chat.ChatBinding
import io.github.ts3mobile.app.service.TeamSpeakServiceState
import io.github.ts3mobile.protocol.ChannelAttachmentFormatter
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.TextSendOutcome

@Composable
internal fun rememberChatImageSender(
    state: TeamSpeakServiceState,
    binding: ChatBinding?,
    openFiles: ((ChatBinding) -> ChannelFiles?)?,
    onSendChannelMessage: SendChannelImageMessage?,
    onBeforePick: () -> Unit,
): (() -> Unit)? {
    val picker = LocalUploadPicker.current ?: return null
    val scope = picker.state.scope ?: return null
    val connection = state.bookmarkConnection ?: return null
    val serverUid = state.snapshot.serverUid ?: return null
    val channelId = binding?.channelId ?: return null
    val channelName = state.snapshot.channels.firstOrNull { it.id == channelId }?.name ?: return null
    if (openFiles == null || onSendChannelMessage == null) return null
    val target = UploadPickerTarget.ChatImage(connection.token, binding.attempt, channelId)
    val context = LocalContext.current.applicationContext
    val choice = picker.state.pending?.takeIf { it.target == target && it.ready }
    LaunchedEffect(choice) {
        if (choice == null) return@LaunchedEffect
        val uri = picker.state.take(target)?.uri ?: return@LaunchedEffect
        val files = openFiles(binding)?.takeIf { it.supportsUpload && it.isCurrent() } ?: return@LaunchedEffect
        val session =
            ChatImageSendSession(
                target,
                files,
                channelName,
                scope,
                formatLink = { name ->
                    ChannelAttachmentFormatter.formatChannelMessage(connection.host, connection.port, serverUid, channelId, "/", name)
                },
                sendLink = { link -> onSendChannelMessage(binding, link, files::isCurrent) },
                onSent = picker.state::clearChatImage,
            )
        picker.state.retainChatImage(session)
        session.prepareImage { prepareChatImageFromUri(context.contentResolver, uri, context.cacheDir.toPath()) }
    }

    picker.state.activeChatImage?.takeIf { it.target == target && it.files.isCurrent() }?.let { session ->
        ChatImageSendDialog(session) { picker.state.clearChatImage(session) }
    }

    return {
        onBeforePick()
        val files = openFiles(binding)
        if (files != null && files.supportsUpload && files.isCurrent()) picker.open(target, files::isCurrent)
    }
}

@Composable
private fun ChatImageSendDialog(
    session: ChatImageSendSession,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val prepared = session.prepared
    val uploading = session.uploading
    val sending = session.sending
    val link = session.uploadedLink
    var linkCopied by remember(link) { mutableStateOf(false) }

    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!uploading && !sending) close() },
        title = { FeatureTitle(UiIcon.Image, stringResource(R.string.chat_send_image_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.chat_send_image_notice, session.channelName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    session.preparing -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.chat_send_image_preparing))
                    prepared == null -> FeatureNotice(UiIcon.Info, stringResource(R.string.chat_send_image_prepare_failed), error = true)
                    else -> {
                        val image = prepared
                        if (!image.preview.isRecycled) {
                            Panel(Modifier.fillMaxWidth()) {
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp).padding(8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        bitmap = image.preview.asImageBitmap(),
                                        contentDescription = image.fileName,
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 244.dp),
                                        contentScale = ContentScale.Fit,
                                    )
                                }
                            }
                        }
                        Text(
                            stringResource(
                                R.string.chat_send_image_size,
                                image.fileName,
                                Formatter.formatFileSize(context, image.byteSize),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (uploading) {
                    LinearProgressIndicator(
                        progress = { (session.progress / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.chat_send_image_progress, session.progress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (sending) FeatureNotice(UiIcon.Refresh, stringResource(R.string.chat_sending))
                session.uploadFailure?.let {
                    FeatureNotice(UiIcon.Info, stringResource(it.uploadMessage()), error = true)
                }
                session.sendOutcome?.takeUnless { it == TextSendOutcome.Accepted }?.let { outcome ->
                    val message =
                        if (outcome == TextSendOutcome.Unknown) {
                            R.string.chat_send_image_link_unknown
                        } else {
                            R.string.chat_send_image_link_failed
                        }
                    FeatureNotice(UiIcon.Info, stringResource(message), error = true)
                    Text(stringResource(outcome.statusResource()), style = MaterialTheme.typography.bodySmall)
                }
                if (linkCopied) FeatureNotice(UiIcon.Check, stringResource(R.string.chat_send_image_link_copied))
            }
        },
        confirmButton = {
            if (prepared != null && !uploading && !sending && link == null) {
                FeatureAction(
                    UiIcon.ArrowRight,
                    stringResource(R.string.chat_send_image_confirm),
                    onClick = session::uploadAndSend,
                    enabled = session.files.isCurrent(),
                    style = FeatureActionStyle.PRIMARY,
                )
            }
            if (link != null && session.sendOutcome != null && !sending) {
                FeatureAction(
                    UiIcon.Copy,
                    stringResource(R.string.chat_copy),
                    onClick = {
                        clipboard?.let {
                            it.setPrimaryClip(ClipData.newPlainText(session.channelName, link))
                            linkCopied = true
                        }
                    },
                    enabled = clipboard != null,
                )
                if (session.canRetryLink) {
                    FeatureAction(
                        UiIcon.ArrowRight,
                        stringResource(R.string.chat_send_image_retry_link),
                        onClick = session::retryLink,
                        style = FeatureActionStyle.PRIMARY,
                    )
                }
            }
            FeatureAction(
                UiIcon.Close,
                stringResource(if (uploading) R.string.action_cancel else R.string.action_close),
                onClick = close,
                enabled = !sending,
            )
        },
    )
}
