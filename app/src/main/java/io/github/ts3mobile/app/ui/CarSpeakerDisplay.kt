package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R

@Composable
internal fun CarSpeakerDisplay(
    name: String,
    others: Int,
    signal: Color,
    compact: Boolean,
    speaker: Boolean,
    modifier: Modifier,
) {
    val useSessionTitle = speaker && !compact && name.length <= 16
    val font =
        when {
            name.length > 16 -> 23.sp
            compact -> 28.sp
            speaker && name.length <= 5 -> 46.sp
            else -> 36.sp
        }
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Text(
            name,
            Modifier.weight(1f, fill = false).testTag("car_speaker"),
            style = if (useSessionTitle) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            fontSize = font,
            lineHeight = font * 1.18f,
            letterSpacing = (-0.5).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (others > 0) {
            val description = pluralStringResource(R.plurals.car_mode_more_speakers, others, others)
            Text(
                "+$others",
                Modifier.semantics { contentDescription = description }
                    .background(signal.copy(alpha = 0.1f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                color = signal,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}
