package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.documents.removeVerifiedStaging
import io.github.ts3mobile.protocol.ChannelFileEntry
import io.github.ts3mobile.protocol.ChannelFileFailure
import io.github.ts3mobile.protocol.ChannelFileResult
import io.github.ts3mobile.protocol.ChannelFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path

private const val MAX_PREVIEW_SOURCE_EDGE_PX = 16_384
private const val MAX_PREVIEW_DECODED_EDGE_PX = 1_600

@Composable
internal fun ChannelFileImagePreviewDialog(
    files: ChannelFiles,
    entry: ChannelFileEntry,
    remotePath: String,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var loading by remember(files, remotePath) { mutableStateOf(true) }
    var bitmap by remember(files, remotePath) { mutableStateOf<Bitmap?>(null) }
    var failure by remember(files, remotePath) { mutableStateOf<ChannelFileFailure?>(null) }
    var decodeFailed by remember(files, remotePath) { mutableStateOf(false) }

    LaunchedEffect(files, remotePath) {
        loading = true
        bitmap = null
        failure = null
        decodeFailed = false
        val cacheDir = File(context.cacheDir, "channel_image_preview").apply { mkdirs() }.toPath()
        var nextBitmap: Bitmap? = null
        var nextFailure: ChannelFileFailure? = null
        var nextDecodeFailed = false
        when (val result = files.stageDownload(remotePath, cacheDir)) {
            is ChannelFileResult.Failed -> nextFailure = result.reason
            is ChannelFileResult.Success -> {
                val decoded =
                    try {
                        withContext(Dispatchers.IO) { decodeChannelFileImagePreview(result.value) }
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { removeVerifiedStaging(result.value) }
                    }
                if (decoded != null) {
                    nextBitmap = decoded
                } else {
                    nextDecodeFailed = true
                }
            }
        }
        withContext(Dispatchers.Main.immediate) {
            Snapshot.withMutableSnapshot {
                bitmap = nextBitmap
                failure = nextFailure
                decodeFailed = nextDecodeFailed
                loading = false
            }
        }
    }

    InputDialog(
        onDismissRequest = onDismiss,
        title = { FeatureTitle(UiIcon.Image, entry.name) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    Formatter.formatFileSize(context, entry.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                when {
                    loading -> FeatureNotice(UiIcon.Refresh, stringResource(R.string.channel_files_image_loading))
                    failure != null -> FeatureNotice(UiIcon.Info, stringResource(checkNotNull(failure).fileMessage()), error = true)
                    decodeFailed -> FeatureNotice(UiIcon.Info, stringResource(R.string.channel_files_image_decode_failed), error = true)
                    bitmap != null ->
                        Panel(Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 360.dp).padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = checkNotNull(bitmap).asImageBitmap(),
                                    contentDescription = entry.name,
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 344.dp),
                                    contentScale = ContentScale.Fit,
                                )
                            }
                        }
                }
            }
        },
        confirmButton = {
            FeatureAction(
                UiIcon.Download,
                stringResource(R.string.channel_files_image_save),
                onClick = {
                    onDismiss()
                    onSave()
                },
                enabled = !loading && files.isCurrent(),
                style = FeatureActionStyle.PRIMARY,
            )
            FeatureAction(UiIcon.Close, stringResource(R.string.action_close), onClick = onDismiss)
        },
    )
}

internal fun decodeChannelFileImagePreview(stagedPath: Path): Bitmap? {
    return try {
        val file = stagedPath.toFile()
        if (!file.isFile || file.length() !in 1..ChannelFiles.MAX_IMAGE_PREVIEW_BYTES) {
            null
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width !in 1..MAX_PREVIEW_SOURCE_EDGE_PX || height !in 1..MAX_PREVIEW_SOURCE_EDGE_PX) {
                null
            } else {
                var sampleSize = 1
                while (maxOf(width, height) / sampleSize > MAX_PREVIEW_DECODED_EDGE_PX) {
                    sampleSize *= 2
                }
                val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val matrix = imageExifMatrix(file.inputStream().use(::readImageExifOrientation))
                val source = BitmapFactory.decodeFile(file.path, options) ?: return null
                if (matrix.isIdentity) return source
                try {
                    Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                } finally {
                    source.recycle()
                }
            }
        }
    } catch (_: Exception) {
        null
    }
}
