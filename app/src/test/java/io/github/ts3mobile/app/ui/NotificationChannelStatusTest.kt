package io.github.ts3mobile.app.ui

import android.app.NotificationManager
import io.github.ts3mobile.app.ui.NotificationChannelState.DISABLED
import io.github.ts3mobile.app.ui.NotificationChannelState.ENABLED
import io.github.ts3mobile.app.ui.NotificationChannelState.NOT_CREATED
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationChannelStatusTest {
    @Test fun missingChannelIsDistinctFromEnabledAndDisabled() {
        assertEquals(NOT_CREATED, notificationChannelState(null))
        assertEquals(DISABLED, notificationChannelState(NotificationManager.IMPORTANCE_NONE))
        assertEquals(ENABLED, notificationChannelState(NotificationManager.IMPORTANCE_DEFAULT))
    }

    @Test fun countsBlockedAndPendingChannelsSeparately() {
        val status = NotificationChannelStatus(true, ENABLED, NOT_CREATED, DISABLED)
        assertEquals(1, status.disabledCount)
        assertEquals(1, status.pendingCount)
        assertEquals(3, status.copy(appEnabled = false).disabledCount)
        assertEquals(0, status.copy(appEnabled = false).pendingCount)
        assertEquals(0, NotificationChannelStatus(true, ENABLED, ENABLED, ENABLED).disabledCount)
    }
}
