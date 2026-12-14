package io.github.ts3mobile.app.settings

import android.content.Context

/**
 * Pure, fail-closed policy for the one-time 1.5.0 community maintenance notice.
 * Shows once when the user opens the app from the launcher onto an idle home screen,
 * never interrupts deep links or active sessions, and stays permanently dismissed after any action.
 */
internal object CommunityNoticePolicy {
    const val CURRENT_NOTICE_ID = "release_1_5_0_community"

    fun shouldShow(
        dismissedNoticeId: String?,
        isLauncherEntry: Boolean,
        isServiceBound: Boolean,
        isDisconnected: Boolean,
        hasPendingConnection: Boolean,
        isIntroFinished: Boolean,
        hasBlockingModal: Boolean,
        targetNoticeId: String = CURRENT_NOTICE_ID,
    ): Boolean {
        if (dismissedNoticeId == targetNoticeId) return false
        if (!isLauncherEntry || !isServiceBound || !isDisconnected) return false
        if (hasPendingConnection || !isIntroFinished || hasBlockingModal) return false
        return true
    }
}

internal object CommunityNoticePrefs {
    private const val PREFS_NAME = "community_notice_state"
    private const val KEY_DISMISSED_NOTICE_ID = "dismissed_notice_id"

    /** Fail-closed: if local storage cannot be read, suppress the notice rather than showing it repeatedly. */
    fun readDismissedNoticeId(context: Context): String? =
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DISMISSED_NOTICE_ID, null)
        }.getOrElse { CommunityNoticePolicy.CURRENT_NOTICE_ID }

    fun markDismissed(
        context: Context,
        noticeId: String = CommunityNoticePolicy.CURRENT_NOTICE_ID,
    ) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DISMISSED_NOTICE_ID, noticeId)
                .apply()
        }
    }
}
