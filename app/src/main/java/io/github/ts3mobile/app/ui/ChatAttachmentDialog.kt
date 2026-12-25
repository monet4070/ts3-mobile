package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import io.github.ts3mobile.app.settings.ChatImagePreviewPreferences
import io.github.ts3mobile.protocol.AttachmentDownload
import io.github.ts3mobile.protocol.ChannelAttachment
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import io.github.ts3mobile.protocol.VirtualServerUid
import io.github.ts3mobile.protocol.isPreviewableImageName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

internal typealias OpenChatAttachment = (String, Long, ChannelAttachment) -> AttachmentDownload?

internal class ChatAttachmentActions(
    val uid: VirtualServerUid,
    val channels: Set<Int>,
    val inlineImages: ChatInlineImageScope? = null,
    private val onOpen: (ChannelAttachment) -> Unit,
) {
    fun accepts(file: ChannelAttachment): Boolean = file.serverUid == uid && file.channelId in channels

    fun open(file: ChannelAttachment) {
        if (accepts(file)) onOpen(file)
    }
}

private data class AttachmentSelection(val file: ChannelAttachment, val download: AttachmentDownload?)

@Composable
internal fun rememberChatAttachmentActions(
    state: TeamSpeakServiceState,
    binding: ChatBinding?,
    showDialog: Boolean = true,
    open: OpenChatAttachment?,
): ChatAttachmentActions? {
    val token = state.bookmarkConnection?.token ?: return null
    val uid = state.snapshot.serverUid ?: return null
    val attempt = binding?.attempt ?: return null
    if (open == null) return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(open)
    val inlineImages =
        remember(token, uid, attempt) {
            ChatInlineImageScope(
                scope = scope,
                cacheDirectory = context.applicationContext.cacheDir,
                autoPreviewEnabled = { ChatImagePreviewPreferences.shouldAutoPreview(context) },
                openAttachment = { file -> currentOpen(token, attempt, file) },
            )
        }
    DisposableEffect(inlineImages) {
        onDispose { inlineImages.clear() }
    }
    if (!showDialog) return null
    val channels = remember(state.snapshot.channels) { state.snapshot.channels.associateBy { it.id } }
    var selection by remember(token, uid, attempt) { mutableStateOf<AttachmentSelection?>(null) }
    selection?.let { selected ->
        val channel = channels[selected.file.channelId]
        if (channel != null) {
            ChatAttachmentDialog(selected.file, channel.name, selected.download, inlineImages) { selection = null }
        } else {
            LaunchedEffect(selected) { if (selection == selected) selection = null }
        }
    }
    return ChatAttachmentActions(uid, channels.keys, inlineImages) { file ->
        selection = AttachmentSelection(file, open(token, attempt, file))
    }
}

@Composable
internal fun ChatAttachmentDialog(
    file: ChannelAttachment,
    channelName: String,
    download: AttachmentDownload?,
    inlineImages: ChatInlineImageScope? = null,
    onDismiss: () -> Unit,
) {
    val isImage = remember(file.fileName) { file.fileName.isPreviewableImageName() }
    val (transfer, chooseDestination) = rememberVerifiedFileTransfer(file) { download?.isCurrent() == true }
    val stagedPath = transfer.stagedPath
    var previewRequested by remember(file, download) { mutableStateOf(false) }
    var decodedPath by remember(file, download) { mutableStateOf<Path?>(null) }
    var previewBitmap by remember(file, download) { mutableStateOf<Bitmap?>(null) }
    var previewDecodeFailed by remember(file, download) { mutableStateOf(false) }
    var previewSkippedTooLarge by remember(file, download) { mutableStateOf(false) }
    var lastAttemptPreviewOnly by remember(file, download) { mutableStateOf(false) }
    val previewLoading =
        isImage && download != null && (!previewRequested || transfer.downloading || stagedPath != null && decodedPath != stagedPath)

    suspend fun stage(
        directory: Path,
        previewOnly: Boolean,
    ): ChannelFileResult<Path> {
        val attachment = checkNotNull(download)
        val transferFile: suspend () -> ChannelFileResult<Path> = {
            if (previewOnly) attachment.stage(directory, ChannelFiles.MAX_IMAGE_PREVIEW_BYTES) else attachment.stage(directory)
        }
        return if (isImage && inlineImages != null) inlineImages.stageFullPreview(file, transferFile) else transferFile()
    }

    LaunchedEffect(file, download, isImage) {
        if (isImage && download != null) {
            lastAttemptPreviewOnly = true
            transfer.start(file.fileName) { directory -> stage(directory, previewOnly = true) }
        }
        previewRequested = true
    }
    LaunchedEffect(stagedPath) {
        if (!isImage || stagedPath == null) return@LaunchedEffect
        val (tooLarge, bitmap) =
            withContext(Dispatchers.IO) {
                val tooLarge = stagedPath.toFile().length() > ChannelFiles.MAX_IMAGE_PREVIEW_BYTES
                tooLarge to if (tooLarge) null else decodeChannelFileImagePreview(stagedPath)
            }
        previewBitmap = bitmap
        previewSkippedTooLarge = tooLarge
        previewDecodeFailed = !tooLarge && bitmap == null
        decodedPath = stagedPath
    }

    val dismiss = {
        transfer.dismiss()
        onDismiss()
    }
    InputDialog(
        scrollable = false,
        onDismissRequest = { if (!transfer.saving) dismiss() },
        title = { FeatureTitle(if (isImage) UiIcon.Image else UiIcon.FileText, stringResource(R.string.chat_attachment_title)) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Panel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(file.fileName, style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.chat_attachment_channel, channelName, file.directory),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val previewRejectedTooLarge =
                    isImage && lastAttemptPreviewOnly && transfer.failure == ChannelFileFailure.TOO_LARGE
                if (isImage && download != null) {
                    when {
                        previewLoading -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.channel_files_image_loading))
                        previewSkippedTooLarge || previewRejectedTooLarge ->
                            FeatureNotice(UiIcon.Info, stringResource(R.string.chat_attachment_preview_skipped_too_large))
                        previewDecodeFailed ->
                            FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_image_decode_failed), error = true)
                        previewBitmap != null ->
                            Panel(Modifier.fillMaxWidth()) {
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 300.dp).padding(8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        bitmap = checkNotNull(previewBitmap).asImageBitmap(),
                                        contentDescription = file.fileName,
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 284.dp),
                                        contentScale = ContentScale.Fit,
                                    )
                                }
                            }
                    }
                }
                if (download == null) FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_session_changed), error = true)
                if (!previewRejectedTooLarge) FileTransferFeedback(transfer)
            }
        },
        confirmButton = {
            if (transfer.canSave) {
                FeatureAction(
                    UiIcon.Download,
                    stringResource(R.string.channel_files_save),
                    chooseDestination,
                    enabled = !previewLoading,
                    style = FeatureActionStyle.PRIMARY,
                )
            } else if (download != null && !transfer.locked && !transfer.saved) {
                FeatureAction(
                    UiIcon.Download,
                    stringResource(if (isImage) R.string.channel_files_image_save else R.string.chat_attachment_download),
                    {
                        lastAttemptPreviewOnly = false
                        transfer.start(file.fileName) { directory -> stage(directory, previewOnly = false) }
                    },
                    enabled = !previewLoading,
                    style = FeatureActionStyle.PRIMARY,
                )
            }
        },
        dismissButton = { FeatureAction(UiIcon.Close, stringResource(R.string.action_close), dismiss, enabled = !transfer.saving) },
    )
}
