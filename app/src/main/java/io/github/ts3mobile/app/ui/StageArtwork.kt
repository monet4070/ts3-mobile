package io.github.ts3mobile.app.ui

import android.icu.text.BreakIterator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.appearance.AvatarStyle
import io.github.ts3mobile.app.appearance.LocalStage
import io.github.ts3mobile.app.appearance.StageBackground
import java.util.Locale

@Composable
internal fun StageArtwork(
    modifier: Modifier,
    background: StageBackground = LocalStage.current.background,
    preview: Boolean = false,
    connectionHeader: Boolean = false,
) {
    val style = LocalStage.current
    val photo = style.photo.takeIf { background == StageBackground.CUSTOM }
    Crossfade(
        background to photo,
        modifier.background(Color(0xFF211E1B)),
        animationSpec = tween(if (style.reduceMotion || preview) 0 else 160),
        label = "stage",
    ) { (option, bitmap) ->
        Box(Modifier.fillMaxSize()) {
            if (option.image != null) {
                Image(
                    painterResource(option.image),
                    null,
                    Modifier.fillMaxSize(),
                    alignment = Alignment.CenterEnd,
                    contentScale = ContentScale.Crop,
                )
            } else if (bitmap != null) {
                Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (!preview) {
                if (connectionHeader && option.image != null) {
                    ConnectionArtworkShade()
                } else {
                    StageScrim(if (bitmap == null) .10f else style.dim, custom = bitmap != null)
                }
            }
        }
    }
}

@Composable
private fun ConnectionArtworkShade() {
    Box(
        Modifier.fillMaxSize()
            .background(Brush.horizontalGradient(listOf(Color(0x5216120F), Color.Transparent)))
            .background(
                Brush.verticalGradient(
                    0f to Color(0x66120F0C),
                    .30f to Color(0x2E14100D),
                    .60f to Color(0x1814100D),
                    1f to Color(0x5C14100D),
                ),
            ),
    )
}

@Composable
internal fun StageScrim(
    dim: Float,
    custom: Boolean = true,
) {
    val centerShade = if (custom) Color(0x800E0C09) else Color(0x440E0C09)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim))
            .background(Brush.horizontalGradient(listOf(Color(0x99201A16), Color(0x18201A16))))
            .background(Brush.verticalGradient(listOf(Color(0x880E0C09), centerShade, Color(0xBB100E0B)))),
    )
}

internal fun firstAvatarGlyph(name: String): String {
    val text = name.trim()
    if (text.isEmpty()) return ""
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    return text.substring(0, iterator.next())
}

private val warmColors =
    listOf(
        Color(0xFFF1D9B7) to Color(0xFF604430),
        Color(0xFFBB6345) to Color(0xFFFFFBF3),
        Color(0xFF80533E) to Color(0xFFFFEADB),
        Color(0xFFF4C1A4) to Color(0xFF71361F),
    )

@Composable
internal fun DefaultAvatar(
    name: String,
    key: String,
    modifier: Modifier,
    style: AvatarStyle = LocalStage.current.avatar,
) {
    val glyph =
        remember(name) {
            firstAvatarGlyph(name).takeIf { it.isNotBlank() && android.graphics.Paint().hasGlyph(it) }.orEmpty()
        }
    val colors =
        if (style == AvatarStyle.WARM) {
            warmColors[Math.floorMod(key.hashCode(), warmColors.size)]
        } else {
            MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurface
        }
    Box(modifier.clip(CircleShape).background(colors.first).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (style == AvatarStyle.CLASSIC || glyph.isBlank()) {
            AppIcon(UiIcon.User, null, tint = colors.second)
        } else {
            Text(glyph, fontSize = 17.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.second, maxLines = 1)
        }
    }
}
