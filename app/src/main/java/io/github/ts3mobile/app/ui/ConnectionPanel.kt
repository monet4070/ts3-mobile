package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.history.ServerHistoryEntry
import io.github.ts3mobile.protocol.ConnectionPhase

@Composable
internal fun ConnectionForm(
    form: ConnectionFormState,
    history: List<ServerHistoryEntry>,
    historyError: Boolean,
    phase: ConnectionPhase,
    onHostChanged: (String) -> Unit,
    onPortChanged: (String) -> Unit,
    onNicknameChanged: (String) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onHistorySelected: (ServerHistoryEntry) -> Unit,
    onHistoryRemoved: (ServerHistoryEntry) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    statusText: String? = null,
    onOpenBookmarks: () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    val busy = phase == ConnectionPhase.CONNECTING || phase == ConnectionPhase.RECONNECTING || phase == ConnectionPhase.DISCONNECTING
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            statusText?.let { StatusMessage(phase, it) }
            if (form.memoryError) StatusMessage(ConnectionPhase.ERROR, stringResource(R.string.connection_memory_failed))

            Text(
                stringResource(R.string.connect_title),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )

            ConnectionFields(form, !busy, onHostChanged, onPortChanged, onNicknameChanged, onPasswordChanged)

            Spacer(Modifier.height(4.dp))
            if (busy) {
                OutlinedButton(
                    onClick = onDisconnect,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(12.dp),
                    enabled = phase != ConnectionPhase.DISCONNECTING,
                ) {
                    if (phase != ConnectionPhase.DISCONNECTING) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(
                        stringResource(
                            when (phase) {
                                ConnectionPhase.RECONNECTING -> R.string.action_cancel_reconnect
                                ConnectionPhase.DISCONNECTING -> R.string.action_disconnecting
                                else -> R.string.action_cancel_connect
                            },
                        ),
                    )
                }
            } else {
                Button(
                    onClick = onConnect,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    AppIcon(UiIcon.Connect, null)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(if (phase == ConnectionPhase.ERROR) R.string.action_reconnect else R.string.action_connect),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    AppIcon(UiIcon.ArrowRight, null, Modifier.size(18.dp))
                }
                OutlinedButton(
                    onClick = onOpenBookmarks,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).guideAnchor(GuideAnchor.BOOKMARKS),
                    shape = RoundedCornerShape(12.dp),
                    enabled = !busy,
                ) {
                    AppIcon(UiIcon.Bookmark, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.bookmark_open))
                }
                actions()
            }
        }

        if (history.isNotEmpty() || historyError) {
            ServerHistorySection(
                history = history,
                historyError = historyError,
                enabled = !busy,
                onSelected = onHistorySelected,
                onRemoved = onHistoryRemoved,
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            )
        }
    }
}
