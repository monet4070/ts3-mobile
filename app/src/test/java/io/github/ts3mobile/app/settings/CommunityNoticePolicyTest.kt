package io.github.ts3mobile.app.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityNoticePolicyTest {
    @Test fun showsOnceOnCleanIdleLauncherEntryWhenNotDismissed() {
        assertTrue(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
    }

    @Test fun staysSuppressedAfterCurrentNoticeIsDismissed() {
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = CommunityNoticePolicy.CURRENT_NOTICE_ID,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
    }

    @Test fun allowsFutureNoticeIdWhenPreviousNoticeWasDismissed() {
        assertTrue(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = "release_1_4_0_notice",
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
                targetNoticeId = CommunityNoticePolicy.CURRENT_NOTICE_ID,
            ),
        )
    }

    @Test fun neverInterruptsDirectEntriesActiveSessionsSplashOrOtherModals() {
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = false,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = false,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = false,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = true,
                isIntroFinished = true,
                hasBlockingModal = false,
            ),
        )
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = false,
                hasBlockingModal = false,
            ),
        )
        assertFalse(
            CommunityNoticePolicy.shouldShow(
                dismissedNoticeId = null,
                isLauncherEntry = true,
                isServiceBound = true,
                isDisconnected = true,
                hasPendingConnection = false,
                isIntroFinished = true,
                hasBlockingModal = true,
            ),
        )
    }
}
