package io.github.ts3mobile.app.ui

import io.github.ts3mobile.app.R

internal enum class GuideCategory(val title: Int) {
    QUICK_START(R.string.guide_group_quick_start),
    VOICE_PTT(R.string.guide_group_voice_ptt),
    CHAT_FILES_IDENTITY(R.string.guide_group_chat_files_identity),
}

internal enum class GuideRoute(
    val anchor: GuideAnchor,
    val settings: SettingsDestination? = null,
    val tab: SessionTab? = null,
    val fallback: GuideAnchor? = null,
    val settingsEntry: GuideAnchor? = null,
) {
    BOOKMARKS(GuideAnchor.BOOKMARK_ADD),
    IDENTITY(GuideAnchor.IDENTITY_OPERATIONS, settingsEntry = GuideAnchor.SETTINGS_IDENTITY),
    MICROPHONE(GuideAnchor.TEST_MIC, SettingsDestination.MICROPHONE, settingsEntry = GuideAnchor.SETTINGS_MICROPHONE),
    PLAYBACK(GuideAnchor.PLAYBACK_PROFILE, SettingsDestination.AUDIO_DEVICES, settingsEntry = GuideAnchor.SETTINGS_PLAYBACK),
    FLOATING_SETUP(GuideAnchor.PTT_AUTOSHOW, settingsEntry = GuideAnchor.SETTINGS_FLOATING),
    FLOATING_USE(GuideAnchor.PTT_SHOW, settingsEntry = GuideAnchor.SETTINGS_FLOATING),
    CHAT(GuideAnchor.CHAT_CONVERSATIONS, tab = SessionTab.CHAT),
    USERS(GuideAnchor.MEMBER_ACTIONS, tab = SessionTab.PARTICIPANTS, fallback = GuideAnchor.USERS_TAB),
    FILES(GuideAnchor.FILE_ENTRY, fallback = GuideAnchor.FILE_LIST),
    ATTACHMENT(GuideAnchor.CHAT_MESSAGES, tab = SessionTab.CHAT),
    HISTORY(GuideAnchor.HISTORY_TOGGLE, SettingsDestination.CHAT_HISTORY, settingsEntry = GuideAnchor.SETTINGS_HISTORY),
    NOTIFICATIONS(GuideAnchor.NOTIFICATION_SETTINGS, SettingsDestination.NOTIFICATIONS, settingsEntry = GuideAnchor.NOTIFICATION_SETTINGS),
    DIAGNOSTICS(GuideAnchor.DIAGNOSTIC_MARK, SettingsDestination.DIAGNOSTICS, settingsEntry = GuideAnchor.SETTINGS_DIAGNOSTICS),
    ;

    val step: GuideStep
        get() = guideTopics.first { it.route == this }

    val menuLabel: Int?
        get() =
            when {
                settingsEntry != null -> R.string.settings_title
                this == BOOKMARKS -> R.string.bookmarks_title
                this == FILES -> R.string.channel_files_probe_title
                else -> null
            }
}

internal data class GuideNavigation(
    val route: GuideRoute,
    val onTabSelected: (SessionTab) -> Unit,
    val onDestinationOpened: () -> Unit,
)

internal val SessionTab.guideEntry: GuideAnchor
    get() =
        when (this) {
            SessionTab.CHANNELS -> GuideAnchor.CHANNELS_TAB
            SessionTab.PARTICIPANTS -> GuideAnchor.USERS_TAB
            SessionTab.CHAT -> GuideAnchor.CHAT_TAB
            SessionTab.CAR -> GuideAnchor.CAR_TAB
        }

internal data class GuideStep(
    val title: Int,
    val description: Int,
    val icon: UiIcon,
    val anchor: GuideAnchor? = null,
    val route: GuideRoute? = null,
    val needsConnection: Boolean = false,
    val category: GuideCategory = GuideCategory.QUICK_START,
)

internal val guideTopics =
    listOf(
        GuideStep(
            R.string.guide_connect_title,
            R.string.guide_connect_body,
            UiIcon.Server,
            GuideAnchor.SERVER,
            category = GuideCategory.QUICK_START,
        ),
        GuideStep(
            R.string.guide_invite_title,
            R.string.guide_invite_body,
            UiIcon.Copy,
            GuideAnchor.INVITE,
            category = GuideCategory.QUICK_START,
        ),
        GuideStep(
            R.string.guide_bookmarks_title,
            R.string.guide_bookmarks_body,
            UiIcon.Bookmark,
            GuideAnchor.BOOKMARKS,
            GuideRoute.BOOKMARKS,
            category = GuideCategory.QUICK_START,
        ),
        GuideStep(
            R.string.guide_leave_title,
            R.string.guide_leave_body,
            UiIcon.Power,
            GuideAnchor.DISCONNECT,
            needsConnection = true,
            category = GuideCategory.QUICK_START,
        ),
        GuideStep(
            R.string.guide_trial_title,
            R.string.guide_trial_body,
            UiIcon.Audio,
            route = GuideRoute.MICROPHONE,
            category = GuideCategory.VOICE_PTT,
        ),
        GuideStep(
            R.string.guide_playback_title,
            R.string.guide_playback_body,
            UiIcon.Headphones,
            route = GuideRoute.PLAYBACK,
            category = GuideCategory.VOICE_PTT,
        ),
        GuideStep(
            R.string.guide_overlay_title,
            R.string.guide_overlay_body,
            UiIcon.FloatingPtt,
            route = GuideRoute.FLOATING_SETUP,
            category = GuideCategory.VOICE_PTT,
        ),
        GuideStep(
            R.string.guide_overlay_use_title,
            R.string.guide_overlay_use_body,
            UiIcon.Radio,
            route = GuideRoute.FLOATING_USE,
            category = GuideCategory.VOICE_PTT,
        ),
        GuideStep(
            R.string.guide_diagnostics_title,
            R.string.guide_diagnostics_body,
            UiIcon.Activity,
            route = GuideRoute.DIAGNOSTICS,
            category = GuideCategory.VOICE_PTT,
        ),
        GuideStep(
            R.string.guide_chat_title,
            R.string.guide_chat_body,
            UiIcon.Chat,
            route = GuideRoute.CHAT,
            needsConnection = true,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_member_title,
            R.string.guide_member_body,
            UiIcon.User,
            route = GuideRoute.USERS,
            needsConnection = true,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_files_title,
            R.string.guide_files_body,
            UiIcon.Folder,
            route = GuideRoute.FILES,
            needsConnection = true,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_attachment_title,
            R.string.guide_attachment_body,
            UiIcon.Download,
            route = GuideRoute.ATTACHMENT,
            needsConnection = true,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_history_title,
            R.string.guide_history_body,
            UiIcon.History,
            route = GuideRoute.HISTORY,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_notifications_title,
            R.string.guide_notifications_body,
            UiIcon.Poke,
            route = GuideRoute.NOTIFICATIONS,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
        GuideStep(
            R.string.guide_identity_title,
            R.string.guide_identity_body,
            UiIcon.Shield,
            route = GuideRoute.IDENTITY,
            category = GuideCategory.CHAT_FILES_IDENTITY,
        ),
    )
