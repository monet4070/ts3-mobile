package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.appearance.STAGE_RATIO
import io.github.ts3mobile.app.appearance.StageAppearanceStore
import io.github.ts3mobile.app.appearance.StageCrop
import io.github.ts3mobile.app.appearance.readStagePhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

@Composable
internal fun StagePhotoPicker(
    store: StageAppearanceStore,
    preview: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val draftFile = remember(context) { File(context.cacheDir, "stage_crop_draft.jpg") }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Bitmap?>(null) }
    var hasDraft by rememberSaveable { mutableStateOf(false) }
    var editingExisting by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val clearPending: () -> Unit = {
        pending = null
        hasDraft = false
        editingExisting = false
        scope.launch(Dispatchers.IO) { runCatching { draftFile.delete() } }
    }
    LaunchedEffect(hasDraft, editingExisting) {
        if (pending != null) return@LaunchedEffect
        if (editingExisting) {
            pending = store.state.value.photo
        } else if (hasDraft) {
            val restored = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(draftFile.path) }.getOrNull() }
            if (restored != null) pending = restored else hasDraft = false
        }
    }
    val picker =
        rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
            if (uri != null) {
                scope.launch {
                    loading = true
                    failed = false
                    try {
                        val decoded =
                            withContext(Dispatchers.IO) {
                                val image = readStagePhoto(resolver, uri)
                                runCatching {
                                    FileOutputStream(draftFile).use { image.compress(Bitmap.CompressFormat.JPEG, 96, it) }
                                }
                                image
                            }
                        editingExisting = false
                        hasDraft = true
                        pending = decoded
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } catch (_: OutOfMemoryError) {
                        failed = true
                    } finally {
                        loading = false
                    }
                }
            }
        }
    OutlinedButton(
        onClick = {
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: android.content.ActivityNotFoundException) {
                failed = true
            }
        },
        enabled = !loading && !LocalStage.current.loading,
        modifier = Modifier.fillMaxWidth(),
    ) {
        AppIcon(UiIcon.Image, null)
        Text(stringResource(R.string.stage_choose), Modifier.padding(start = 8.dp))
    }
    if (failed) Text(stringResource(R.string.stage_photo_error), color = MaterialTheme.colorScheme.error)
    if (LocalStage.current.photo != null) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    editingExisting = true
                    hasDraft = false
                    pending = store.state.value.photo
                },
            ) { Text(stringResource(R.string.stage_crop)) }
            OutlinedButton(
                onClick = { removing = true },
            ) { Text(stringResource(R.string.stage_remove), color = MaterialTheme.colorScheme.error) }
        }
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.stage_remove)) },
            text = { Text(stringResource(R.string.stage_remove_hint)) },
            confirmButton = {
                OutlinedButton(onClick = {
                    removing = false
                    store.removePhoto()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { OutlinedButton(onClick = { removing = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    pending?.let { source ->
        StageCropSheet(source, preview, clearPending) { crop, dim ->
            store.apply(source, crop, dim)
            clearPending()
        }
    }
}

@Composable
internal fun StageCropSheet(
    source: Bitmap,
    preview: @Composable () -> Unit,
    dismiss: () -> Unit,
    apply: (StageCrop, Float) -> Unit,
) {
    val initialDim = LocalStage.current.dim
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var cropX by rememberSaveable { mutableFloatStateOf(.5f) }
    var cropY by rememberSaveable { mutableFloatStateOf(.5f) }
    var dim by rememberSaveable { mutableFloatStateOf(initialDim) }
    val crop = StageCrop(zoom, cropX, cropY)
    val updateCrop: (StageCrop) -> Unit = { updated ->
        zoom = updated.zoom
        cropX = updated.x
        cropY = updated.y
    }
    val bitmap = remember(source) { source.asImageBitmap() }
    val zoomLabel = stringResource(R.string.stage_zoom)
    val dimLabel = stringResource(R.string.stage_dim)
    SessionSheet(stringResource(R.string.stage_crop), dismiss) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(STAGE_RATIO).clip(RoundedCornerShape(16.dp))
                .pointerInput(source) {
                    detectDragGestures { change, delta ->
                        change.consume()
                        val current = StageCrop(zoom, cropX, cropY)
                        updateCrop(current.panBy(source.width, source.height, size.width, size.height, delta.x, delta.y))
                    }
                }.onKeyEvent {
                    if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val current = StageCrop(zoom, cropX, cropY)
                    val rect = current.bounds(source)
                    val canMoveX = source.width - rect.width() > 0
                    val canMoveY = source.height - rect.height() > 0
                    val next =
                        when (it.key) {
                            Key.DirectionLeft -> if (canMoveX) current.copy(x = (current.x - .05f).coerceAtLeast(0f)) else current
                            Key.DirectionRight -> if (canMoveX) current.copy(x = (current.x + .05f).coerceAtMost(1f)) else current
                            Key.DirectionUp -> if (canMoveY) current.copy(y = (current.y - .05f).coerceAtLeast(0f)) else current
                            Key.DirectionDown -> if (canMoveY) current.copy(y = (current.y + .05f).coerceAtMost(1f)) else current
                            else -> return@onKeyEvent false
                        }
                    updateCrop(next)
                    true
                }.focusable(),
        ) {
            Canvas(Modifier.matchParentSize()) {
                val rect = crop.bounds(source)
                drawImage(
                    bitmap,
                    IntOffset(rect.left, rect.top),
                    IntSize(rect.width(), rect.height()),
                    dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                )
            }
            Box(Modifier.matchParentSize()) { StageScrim(dim) }
            preview()
        }
        val currentRect = crop.bounds(source)
        val canPan = source.width - currentRect.width() > 0 || source.height - currentRect.height() > 0
        Text(
            stringResource(if (canPan) R.string.stage_photo_hint else R.string.stage_photo_zoom_to_pan),
            Modifier.padding(vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(zoomLabel + "  " + (crop.zoom * 100).roundToInt() + "%")
        CapsuleSlider(
            value = crop.zoom,
            onValueChange = { zoom = it },
            valueRange = 1f..3f,
            modifier = Modifier.semantics { contentDescription = zoomLabel },
        )
        Text(dimLabel + "  " + (dim * 100).roundToInt() + "%")
        CapsuleSlider(
            value = dim,
            onValueChange = { dim = it },
            valueRange = 0.25f..0.8f,
            modifier = Modifier.semantics { contentDescription = dimLabel },
        )
        Button({ apply(crop, dim) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.stage_apply)) }
        OutlinedButton(dismiss, Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_cancel)) }
    }
}
