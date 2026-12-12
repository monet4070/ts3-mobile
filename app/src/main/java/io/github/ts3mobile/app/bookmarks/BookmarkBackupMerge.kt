package io.github.ts3mobile.app.bookmarks

import java.util.UUID

internal data class BookmarkImportPreview(
    val incomingCount: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val overflowCount: Int,
    val incomingWithPasswordsCount: Int,
    val resultingCount: Int,
)

internal data class BookmarkImportPlan(
    val preview: BookmarkImportPreview,
    val merged: List<ServerBookmark>,
)

/**
 * Pure deterministic merge planner for encrypted bookmark imports.
 * Matches existing entries by id or normalized `(host, port, name)`, skips exact duplicates,
 * updates changed matches in place, and strictly enforces [BookmarkCodec.MAX_ENTRIES].
 */
internal fun planBookmarkImport(
    existing: List<ServerBookmark>,
    incoming: List<ServerBookmark>,
    newId: () -> String = { UUID.randomUUID().toString() },
): BookmarkImportPlan {
    val result = existing.toMutableList()
    val usedIds = existing.mapTo(mutableSetOf()) { it.id }
    var added = 0
    var updated = 0
    var skipped = 0
    var overflow = 0
    val withPasswords = incoming.count { it.rememberPasswords && (it.password.isNotEmpty() || it.channelPassword.isNotEmpty()) }

    incoming.forEach { raw ->
        val normalized = raw.normalizedForSave().copy(identityProfileId = null)
        normalized.validate()
        val matchIndex = findMatchingBookmarkIndex(result, normalized)
        if (matchIndex >= 0) {
            val current = result[matchIndex]
            val sameEndpoint = sameBookmarkHost(current.host, normalized.host) && current.port == normalized.port
            val localPasswordFields = sameEndpoint && !normalized.rememberPasswords && current.rememberPasswords
            val matched =
                normalized.copy(
                    id = current.id,
                    identityProfileId = current.identityProfileId.takeIf { sameEndpoint },
                    rememberPasswords = normalized.rememberPasswords || localPasswordFields,
                    password = if (localPasswordFields) current.password else normalized.password,
                    channelPassword =
                        if (localPasswordFields && current.defaultChannelId == normalized.defaultChannelId) {
                            current.channelPassword
                        } else {
                            normalized.channelPassword
                        },
                )
            if (hasSameBookmarkFields(current, matched)) {
                skipped++
            } else {
                result[matchIndex] =
                    matched.copy(revision = Math.addExact(current.revision, 1))
                updated++
            }
        } else if (result.size >= BookmarkCodec.MAX_ENTRIES) {
            overflow++
        } else {
            val assignedId =
                if (normalized.id !in usedIds) {
                    normalized.id
                } else {
                    generateUniqueId(usedIds, newId)
                }
            usedIds.add(assignedId)
            result.add(normalized.copy(id = assignedId, revision = 1L))
            added++
        }
    }

    val preview =
        BookmarkImportPreview(
            incomingCount = incoming.size,
            addedCount = added,
            updatedCount = updated,
            skippedCount = skipped,
            overflowCount = overflow,
            incomingWithPasswordsCount = withPasswords,
            resultingCount = result.size,
        )
    return BookmarkImportPlan(preview = preview, merged = result)
}

private fun findMatchingBookmarkIndex(
    existing: List<ServerBookmark>,
    incoming: ServerBookmark,
): Int {
    val byId = existing.indexOfFirst { it.id == incoming.id }
    if (byId >= 0) return byId
    return existing.indexOfFirst { candidate ->
        sameBookmarkHost(candidate.host, incoming.host) &&
            candidate.port == incoming.port &&
            candidate.name.trim().equals(incoming.name.trim(), ignoreCase = true)
    }
}

private fun hasSameBookmarkFields(
    first: ServerBookmark,
    second: ServerBookmark,
): Boolean =
    first.name == second.name &&
        sameBookmarkHost(first.host, second.host) &&
        first.port == second.port &&
        first.nickname == second.nickname &&
        first.defaultChannelId == second.defaultChannelId &&
        first.identityProfileId == second.identityProfileId &&
        first.rememberPasswords == second.rememberPasswords &&
        first.password == second.password &&
        first.channelPassword == second.channelPassword

private fun generateUniqueId(
    usedIds: Set<String>,
    newId: () -> String,
): String {
    while (true) {
        val candidate = newId()
        if (candidate !in usedIds) return candidate
    }
}
