package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.R
import io.github.ts3mobile.protocol.ConnectionPhase

internal const val CONNECTION_STAGE_HEADER_TAG = "connection_stage_header"
internal const val CONNECTION_SHEET_TAG = "connection_sheet"

@Composable
internal fun ConnectionStageHeader(
    phase: ConnectionPhase,
    reveal: ConnectionReveal,
    viewportHeight: Dp,
    moreMenu: @Composable () -> Unit,
    invite: @Composable () -> Unit,
) {
    // The 760 dp reference has 158 dp of art below the status bar. Share extra height with the form.
    val artHeight = (158.dp + (viewportHeight - 736.dp) * .4f).coerceIn(110.dp, 240.dp)
    val shoulder = 24.dp
    Box(
        Modifier.fillMaxWidth().background(sessionStageBackground()).clipToBounds().testTag(CONNECTION_STAGE_HEADER_TAG),
        contentAlignment = Alignment.TopCenter,
    ) {
        StageArtwork(Modifier.matchParentSize().then(reveal.artwork), connectionHeader = true)
        BoxWithConstraints(Modifier.widthIn(max = 560.dp).fillMaxWidth().statusBarsPadding().then(reveal.heading)) {
            val fontScale = LocalDensity.current.fontScale
            val stacked = fontScale > 1.25f || maxWidth < 340.dp
            Column(
                Modifier.fillMaxWidth().heightIn(min = artHeight + shoulder)
                    .padding(start = 20.dp, top = 8.dp, end = 8.dp, bottom = shoulder + 16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(UiIcon.Audio, null, Modifier.size(24.dp), StageAccent)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.app_name),
                            Modifier.weight(1f),
                            color = StageInk,
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = if (stacked) 19.sp else 21.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (!stacked) StatusIndicator(phase, onDarkStage = true)
                        moreMenu()
                    }
                    if (stacked) StatusIndicator(phase, onDarkStage = true)
                }
                val title: @Composable () -> Unit = {
                    Text(
                        stringResource(R.string.connect_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontSize = if (stacked) 23.sp else 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = StageInk,
                    )
                }
                if (stacked) {
                    title()
                    invite()
                } else {
                    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { title() }
                        invite()
                    }
                }
            }
        }
        // Continue the artwork behind the rounded shoulders of the paper sheet.
        Spacer(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(shoulder)
                .background(MaterialTheme.colorScheme.background, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)),
        )
    }
}
