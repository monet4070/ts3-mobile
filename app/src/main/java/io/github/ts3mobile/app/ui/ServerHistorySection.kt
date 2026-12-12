package io.github.ts3mobile.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.R
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.history.ServerHistoryEntry

@Composable
internal fun ServerHistorySection(
    form: ConnectionFormState,
    history: List<ServerHistoryEntry>,
    historyError: Boolean,
    bookmarks: BookmarkState,
    enabled: Boolean,
    guideToBookmarks: Boolean,
    onSelected: (ServerHistoryEntry) -> Unit,
    onRemoved: (ServerHistoryEntry) -> Unit,
    onBookmarkSelected: ((ServerBookmark) -> Unit)?,
    onOpenBookmarks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var favorites by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable(favorites, history.isEmpty(), enabled) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        SourceSelector(
            favorites = favorites,
            enabled = enabled,
            hasHistory = history.isNotEmpty(),
            managing = managing,
            onRecent = { favorites = false },
            onFavorites = { if (guideToBookmarks) onOpenBookmarks() else favorites = true },
            onAction = { if (favorites) onOpenBookmarks() else managing = !managing },
        )
        Spacer(Modifier.height(6.dp))
        if (historyError) ListMessage(R.string.history_remove_failed, error = true)
        if (favorites) {
            when {
                bookmarks.loading -> ListMessage(R.string.bookmark_loading)
                bookmarks.failed || bookmarks.storageUnreadable -> ListMessage(R.string.bookmark_failed, error = true)
                bookmarks.entries.isEmpty() -> ListMessage(R.string.bookmark_empty)
                else -> {
                    val previewLimit = 3
                    bookmarks.entries.take(previewLimit).forEachIndexed { index, bookmark ->
                        key(bookmark.id) {
                            if (index > 0) RowDivider()
                            ServerRow(
                                endpoint = bookmark.endpoint(),
                                bookmark = bookmark,
                                filled =
                                    form.matchesBookmarkFields(bookmark) &&
                                        bookmarks.uniqueBookmark(bookmark.host, bookmark.port) == bookmark,
                                enabled = enabled && !bookmarks.busy && onBookmarkSelected != null,
                                onSelect = { onBookmarkSelected?.invoke(bookmark) },
                            )
                        }
                    }
                    val remaining = bookmarks.entries.size - previewLimit
                    if (remaining > 0) {
                        RowDivider()
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = enabled, role = Role.Button, onClick = onOpenBookmarks)
                                    .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                pluralStringResource(R.plurals.connection_more_bookmarks, remaining, remaining),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            AppIcon(
                                UiIcon.ArrowRight,
                                null,
                                Modifier.size(16.dp),
                                MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        } else {
            if (history.isEmpty() && !historyError) ListMessage(R.string.connection_history_empty)
            history.forEachIndexed { index, entry ->
                key(entry.host, entry.port) {
                    if (index > 0) RowDivider()
                    ServerRow(
                        endpoint = entry,
                        bookmark = bookmarks.uniqueBookmark(entry.host, entry.port),
                        filled = form.matchesEndpoint(entry.host, entry.port),
                        enabled = enabled,
                        onSelect = { onSelected(entry) },
                        remove = if (managing) ({ onRemoved(entry) }) else null,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceSelector(
    favorites: Boolean,
    enabled: Boolean,
    hasHistory: Boolean,
    managing: Boolean,
    onRecent: () -> Unit,
    onFavorites: () -> Unit,
    onAction: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wrap = maxWidth < 302.dp || LocalDensity.current.fontScale > 1.2f
        val tabs: @Composable () -> Unit = {
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(21.dp)) {
                SourceTab(R.string.history_title, !favorites, enabled, onRecent, Modifier)
                SourceTab(
                    R.string.connection_bookmarks,
                    favorites,
                    enabled,
                    onFavorites,
                    Modifier.guideAnchor(GuideAnchor.BOOKMARKS),
                )
            }
        }
        val action: @Composable () -> Unit = {
            if (favorites || hasHistory) {
                val label =
                    when {
                        favorites -> R.string.bookmark_open
                        managing -> R.string.connection_done
                        else -> R.string.connection_manage
                    }
                Box(
                    Modifier.sizeIn(
                        minWidth = 48.dp,
                        minHeight = 48.dp,
                    ).clickable(enabled = enabled, role = Role.Button, onClick = onAction)
                        .padding(start = 8.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        stringResource(label),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (wrap) {
            Column {
                tabs()
                Box(Modifier.align(Alignment.End)) { action() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { tabs() }
                action()
            }
        }
    }
}

@Composable
private fun SourceTab(
    label: Int,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val typography = MaterialTheme.typography
    Column(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).selectable(active, enabled, Role.Tab, onClick),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(label),
            style = if (active) typography.headlineSmall else typography.bodyLarge,
            fontSize = if (active) 19.sp else 15.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Box(Modifier.width(24.dp).height(2.dp).then(if (active) Modifier.background(MaterialTheme.colorScheme.primary) else Modifier))
    }
}

@Composable
private fun ServerRow(
    endpoint: ServerHistoryEntry,
    bookmark: ServerBookmark?,
    filled: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    remove: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 68.dp)
                .clickable(
                    enabled = enabled && remove == null,
                    role = Role.Button,
                    onClick = onSelect,
                    onClickLabel = stringResource(R.string.bookmark_fill),
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ServerArtwork(bookmark?.id)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    bookmark?.name ?: endpoint.host,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                Text(
                    if (bookmark == null) stringResource(R.string.connection_port, endpoint.port.toString()) else endpoint.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            if (remove == null) {
                if (filled) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        AppIcon(UiIcon.Check, null, Modifier.size(15.dp), colors.primary)
                        Text(stringResource(R.string.connection_filled), style = MaterialTheme.typography.bodySmall, color = colors.primary)
                    }
                } else {
                    AppIcon(UiIcon.ArrowRight, null, Modifier.size(17.dp).rotate(-135f), colors.onSurfaceVariant)
                }
            }
        }
        if (remove != null) {
            IconButton(onClick = remove, enabled = enabled) {
                AppIcon(UiIcon.Trash, stringResource(R.string.action_remove_history_entry, endpoint.label), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun RowDivider() = HorizontalDivider(Modifier.padding(start = 52.dp))

@Composable
private fun ListMessage(
    label: Int,
    error: Boolean = false,
) {
    Text(
        stringResource(label),
        Modifier.padding(vertical = 16.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
