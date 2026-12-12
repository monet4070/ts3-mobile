package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.protocol.GroupIconRef
import io.github.ts3mobile.protocol.SessionSnapshot
import io.github.ts3mobile.protocol.Ts3Participant

private const val MAX_VISIBLE_GROUP_ICONS = 3

internal fun resolveParticipantGroupIcons(
    participant: Ts3Participant,
    snapshot: SessionSnapshot,
): List<GroupIconRef> =
    buildList {
        participant.channelGroupId?.let { snapshot.channelGroupIcons[it] ?: snapshot.channelGroups[it]?.icon }?.let(::add)
        participant.serverGroupIds.forEach { groupId ->
            (snapshot.serverGroupIcons[groupId] ?: snapshot.serverGroups[groupId]?.icon)?.let(::add)
        }
    }.distinct()

internal fun builtInGroupLetter(id: Int): String? =
    when (id) {
        300 -> "S"
        100 -> "C"
        200 -> "O"
        500 -> "V"
        600 -> "P"
        else -> null
    }

@Composable
internal fun ParticipantGroupIconsRow(
    participant: Ts3Participant,
    snapshot: SessionSnapshot,
    previews: ServerImagePreviewScope?,
    maxVisible: Int = MAX_VISIBLE_GROUP_ICONS,
) {
    val icons =
        remember(
            participant.channelGroupId,
            participant.serverGroupIds,
            snapshot.channelGroupIcons,
            snapshot.serverGroupIcons,
            snapshot.channelGroups,
            snapshot.serverGroups,
        ) {
            resolveParticipantGroupIcons(participant, snapshot)
        }
    if (icons.isEmpty() || maxVisible <= 0) return
    val visible = icons.take(maxVisible)
    val overflow = icons.size - visible.size
    Row(
        modifier = Modifier.padding(start = 4.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        visible.forEach { ref -> GroupIconBadge(ref, previews) }
        if (overflow > 0) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    "+$overflow",
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun GroupIconBadge(
    ref: GroupIconRef,
    previews: ServerImagePreviewScope?,
) {
    when (ref) {
        is GroupIconRef.BuiltIn -> BuiltInGroupBadge(ref.id)
        is GroupIconRef.Custom -> CustomGroupIcon(ref, previews)
    }
}

/**
 * Original vector-drawn silhouette inspired by classic desktop TeamSpeak
 * person + letter role markers (`S`, `C`, `O`, `V`, `P`), rendered crisply
 * for both light and dark themes without copying proprietary bitmap assets.
 */
@Composable
private fun BuiltInGroupBadge(id: Int) {
    val letter = builtInGroupLetter(id)
    if (letter != null) {
        val darkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val silhouetteColor =
            when {
                id == 300 -> if (darkTheme) Color(0xFF7CA4CC) else Color(0xFF47698E)
                id == 100 -> if (darkTheme) Color(0xFF7CA4CC) else Color(0xFF4D6F92)
                id == 200 -> if (darkTheme) Color(0xFF8AA3BC) else Color(0xFF5D758E)
                else -> if (darkTheme) Color(0xFF8CA69A) else Color(0xFF5A7A6E)
            }
        val letterColor =
            if (id == 300) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        Box(
            modifier = Modifier.size(width = 17.dp, height = 17.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(modifier = Modifier.size(width = 13.dp, height = 16.dp)) {
                val w = size.width
                val h = size.height
                // Head
                drawCircle(
                    color = silhouetteColor,
                    radius = w * 0.27f,
                    center = Offset(w * 0.46f, h * 0.27f),
                )
                // Neck + rounded shoulders silhouette
                val body =
                    Path().apply {
                        moveTo(w * 0.06f, h * 0.94f)
                        cubicTo(w * 0.06f, h * 0.62f, w * 0.24f, h * 0.54f, w * 0.46f, h * 0.54f)
                        cubicTo(w * 0.68f, h * 0.54f, w * 0.86f, h * 0.62f, w * 0.86f, h * 0.94f)
                        close()
                    }
                drawPath(body, color = silhouetteColor)
            }
            Text(
                text = letter,
                modifier = Modifier.align(Alignment.BottomEnd).offset(x = 0.dp, y = 0.5.dp),
                fontSize = 10.5.sp,
                lineHeight = 10.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = letterColor,
            )
        }
    } else {
        AppIcon(
            icon = if (id in 500..600) UiIcon.Mic else UiIcon.Shield,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CustomGroupIcon(
    ref: GroupIconRef.Custom,
    previews: ServerImagePreviewScope?,
) {
    if (previews == null) return
    var bitmap by remember(ref.icon, previews) { mutableStateOf<Bitmap?>(previews.cachedIcon(ref.icon)) }
    LaunchedEffect(ref.icon, previews) {
        if (bitmap == null) {
            bitmap = previews.loadIcon(ref.icon)
        }
    }
    bitmap?.takeIf { !it.isRecycled }?.let { loaded ->
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)),
            contentScale = ContentScale.Fit,
        )
    }
}
