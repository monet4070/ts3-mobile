package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import io.github.ts3mobile.app.bookmarks.sameBookmarkHost
import io.github.ts3mobile.app.history.ServerHistoryEntry

internal fun ConnectionFormState.matchesEndpoint(
    host: String,
    port: Int,
): Boolean = this.port.toIntOrNull() == port && sameBookmarkHost(this.host, host)

/** A label is only a display hint. Never infer credentials, an identity or a default channel from history. */
internal fun BookmarkState.uniqueBookmark(
    host: String,
    port: Int?,
): ServerBookmark? {
    if (loading || failed || storageUnreadable || busy || port == null) return null
    return entries.singleOrNull { it.port == port && sameBookmarkHost(it.host, host) }
}

// Keep the primary action honest and single-line: only show a saved name when form fields still match that bookmark.
internal fun BookmarkState.labelFor(form: ConnectionFormState): String? =
    uniqueBookmark(form.host, form.port.toIntOrNull())
        ?.takeIf { form.matchesBookmarkFields(it) }
        ?.name
        ?.takeIf { it.codePointCount(0, it.length) <= 11 }

internal fun ConnectionFormState.matchesBookmarkFields(bookmark: ServerBookmark): Boolean =
    matchesEndpoint(bookmark.host, bookmark.port) && nickname == bookmark.nickname &&
        password == bookmark.password && identityProfileId == bookmark.identityProfileId &&
        defaultChannelId == bookmark.defaultChannelId

internal fun ServerBookmark.endpoint() = ServerHistoryEntry(host, port)
