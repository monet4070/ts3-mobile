package io.github.ts3mobile.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

private val covers = listOf(R.drawable.stage_orbit, R.drawable.stage_hills, R.drawable.stage_tide, R.drawable.stage_city)

// Fixed 4-entry cache for bundled 40 dp cover thumbnails; avoids re-decoding and flashing on tab switches.
private val bundledCoverCache = ConcurrentHashMap<Int, ImageBitmap>()

@Composable
internal fun ServerArtwork(bookmarkId: String?) {
    val resources = LocalContext.current.resources
    val image = bookmarkId?.let { covers[Math.floorMod(it.hashCode(), covers.size)] }
    var thumbnail by remember(image) { mutableStateOf(image?.let { bundledCoverCache[it] }) }
    if (image != null && thumbnail == null) {
        LaunchedEffect(image, resources) {
            val decoded =
                withContext(Dispatchers.IO) {
                    bundledCoverCache[image]
                        ?: BitmapFactory.decodeResource(
                            resources,
                            image,
                            BitmapFactory.Options().apply { inSampleSize = 4 },
                        )?.asImageBitmap()?.also { bundledCoverCache.putIfAbsent(image, it) }
                }
            thumbnail = decoded
        }
    }
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = thumbnail
        if (bitmap != null) {
            Image(
                bitmap,
                null,
                Modifier.matchParentSize(),
                alignment = Alignment.CenterEnd,
                contentScale = ContentScale.Crop,
            )
        } else {
            AppIcon(UiIcon.Server, null, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
