package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.ConnectionFormState
import io.github.ts3mobile.app.bookmarks.BookmarkState
import io.github.ts3mobile.app.bookmarks.ServerBookmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionServerLabelsTest {
    private val form = ConnectionFormState(host = " Voice.Example.org ", port = "09987")
    private val server = ServerBookmark("a", name = "Studio", host = "voice.example.org")
    private val ready = BookmarkState(listOf(server), loading = false)

    @Test fun labelUsesTheNormalizedEndpointButDoesNotApplyBookmarkDetails() {
        assertEquals("Studio", ready.labelFor(form))
        assertEquals("TS3 Mobile", form.nickname)
        assertTrue(form.matchesEndpoint(server.host, server.port))
        assertFalse(form.matchesEndpoint(server.host, 9988))
        assertNull(ready.labelFor(form.copy(port = "9988")))
        assertNull(ready.labelFor(form.copy(port = "")))
        assertNull(ready.labelFor(form.copy(host = "other.example.org")))
    }

    @Test fun longNamesStayInTheListAndEditedCredentialsClearTheFilledMarkerAndButtonTitle() {
        val longName = server.copy(name = "A very long server name")
        assertNull(ready.copy(entries = listOf(longName)).labelFor(form))
        assertEquals(longName, ready.copy(entries = listOf(longName)).uniqueBookmark(form.host, server.port))
        assertTrue(form.matchesBookmarkFields(server))
        assertFalse(form.copy(password = "fixture").matchesBookmarkFields(server))
        assertFalse(form.copy(identityProfileId = "alternate").matchesBookmarkFields(server))
        assertFalse(form.copy(nickname = "changed").matchesBookmarkFields(server))
        assertNull(ready.labelFor(form.copy(password = "fixture")))
        assertNull(ready.labelFor(form.copy(identityProfileId = "alternate")))
        assertNull(ready.labelFor(form.copy(nickname = "changed")))
    }

    @Test fun ambiguousOrUnreadableBookmarksNeverSupplyTheButtonTitle() {
        val second = server.copy(id = "b", name = "Other room", defaultChannelId = 7)
        assertNull(ready.copy(entries = listOf(server, second)).labelFor(form))
        assertNull(ready.copy(failed = true).labelFor(form))
        assertNull(ready.copy(storageUnreadable = true).labelFor(form))
        assertNull(ready.copy(loading = true).labelFor(form))
        assertNull(ready.copy(busy = true).labelFor(form))
    }
}
