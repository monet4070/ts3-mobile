package io.github.ts3mobile.app.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SoundCuePreferencesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun safetyMuteNeverPlaysSpeakerAudioAndMutedOrPendingBluetoothSuppressesAudio() {
        val allOn = SoundCueSettings(mode = SoundCueMode.EARCON_AND_HAPTIC, channelMemberCues = true, pokeCue = true)

        // Safety mute event strictly vibrates and never plays audio out of the speaker.
        val safetyAction =
            FeedbackPolicy.resolveLive(
                allOn,
                FeedbackEvent.SAFETY_MUTE,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
            )
        assertFalse(safetyAction.playAudio)
        assertTrue(safetyAction.vibrate)

        // While safety muted or playback muted or Bluetooth route is pending, PTT & voice audio are suppressed.
        for (event in listOf(FeedbackEvent.PTT_START, FeedbackEvent.CONNECTED, FeedbackEvent.POKE_RECEIVED)) {
            for ((muted, safety, pending) in listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true))) {
                val action = FeedbackPolicy.resolveLive(allOn, event, muted, safety, pending)
                assertFalse(action.playAudio)
                assertTrue(action.vibrate)
            }
        }

        // Normal unmuted confirmed route plays both audio and haptics.
        val normal =
            FeedbackPolicy.resolveLive(
                allOn,
                FeedbackEvent.PTT_START,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
            )
        assertTrue(normal.playAudio)
        assertTrue(normal.vibrate)

        // Haptic-only mode never plays audio.
        val hapticOnly =
            FeedbackPolicy.resolveLive(
                allOn.copy(mode = SoundCueMode.HAPTIC_ONLY),
                FeedbackEvent.RECONNECT_RESTORED,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
            )
        assertFalse(hapticOnly.playAudio)
        assertTrue(hapticOnly.vibrate)

        // Disabled per-event toggle suppresses both audio and haptics.
        val channelDisabled =
            FeedbackPolicy.resolveLive(
                SoundCueSettings(mode = SoundCueMode.EARCON_AND_HAPTIC, channelMemberCues = false),
                FeedbackEvent.CHANNEL_MEMBER_JOIN,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
            )
        assertFalse(channelDisabled.playAudio)
        assertFalse(channelDisabled.vibrate)

        // Preview of SAFETY_MUTE and any preview under active safetyMute stay vibration-only.
        val safetyPreview = FeedbackPolicy.resolvePreview(allOn, FeedbackEvent.SAFETY_MUTE, safetyMuted = false)
        assertFalse(safetyPreview.playAudio)
        assertTrue(safetyPreview.vibrate)

        val mutedPreview = FeedbackPolicy.resolvePreview(allOn, FeedbackEvent.PTT_START, safetyMuted = true)
        assertFalse(mutedPreview.playAudio)
        assertTrue(mutedPreview.vibrate)

        val normalPreview = FeedbackPolicy.resolvePreview(allOn, FeedbackEvent.PTT_START, safetyMuted = false)
        assertTrue(normalPreview.playAudio)
        assertTrue(normalPreview.vibrate)
    }

    @Test
    fun persistsModeAndEventTogglesAcrossReload() =
        runTest {
            val file = temp.newFile("sound_cues.preferences_pb")
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val prefs = SoundCuePreferences(store, scope)
            advanceUntilIdle()

            prefs.setMode(SoundCueMode.HAPTIC_ONLY)
            prefs.setStyle(SoundCueStyle.COMPACT_TONES)
            prefs.setPttCues(false)
            prefs.setChannelMemberCues(false)
            prefs.setPokeCue(false)
            advanceUntilIdle()

            // Mutating a single field before init reload completes must preserve other persisted keys.
            val reloaded = SoundCuePreferences(store, scope)
            reloaded.setReconnectCues(false)
            advanceUntilIdle()
            assertEquals(
                SoundCueSettings(
                    mode = SoundCueMode.HAPTIC_ONLY,
                    style = SoundCueStyle.COMPACT_TONES,
                    pttCues = false,
                    safetyMuteCue = true,
                    reconnectCues = false,
                    channelMemberCues = false,
                    pokeCue = false,
                ),
                reloaded.state.value.settings,
            )
        }

    @Test
    fun pendingAndFailedPreferencesSuppressTheFirstCueAndPreview() {
        val event = FeedbackEvent.PTT_START
        val none = FeedbackAction(playAudio = false, vibrate = false)
        val pending = SoundCuePreferenceState()
        val failed = pending.copy(loaded = true, failed = true)
        for (preferences in listOf(pending, failed)) {
            assertEquals(none, FeedbackPolicy.resolveLive(preferences, event, false, false, false))
            assertEquals(none, FeedbackPolicy.resolvePreview(preferences, event))
        }
        val loaded = SoundCuePreferenceState(settings = SoundCueSettings(mode = SoundCueMode.OFF), loaded = true)
        assertEquals(none, FeedbackPolicy.resolveLive(loaded, event, false, false, false))
        val haptic = loaded.copy(settings = SoundCueSettings(mode = SoundCueMode.HAPTIC_ONLY))
        assertEquals(FeedbackAction(false, true), FeedbackPolicy.resolveLive(haptic, event, false, false, false))
    }

    @Test
    fun pokeAlertPolicyUnifiesBackgroundSoundAndRespectsMutedNotificationChannel() {
        val defaultPrefs = SoundCuePreferenceState(settings = SoundCueSettings(), loaded = true)

        // Foreground: in-app voice + haptics, no system notification.
        assertEquals(
            PokeAlertDecision(postNotification = false, silentNotification = false, playInAppAudio = true, vibrateInApp = true),
            FeedbackPolicy.resolvePoke(
                defaultPrefs,
                foreground = true,
                customBackgroundFeedbackAllowed = false,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )

        // Background default: visual notification posted silently so in-app voice does not double-ring with system sound.
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = true, playInAppAudio = true, vibrateInApp = true),
            FeedbackPolicy.resolvePoke(
                defaultPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = true,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )

        // Android owns background delivery in silent, vibrate, and Do Not Disturb modes.
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = false, playInAppAudio = false, vibrateInApp = false),
            FeedbackPolicy.resolvePoke(
                defaultPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = false,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = true, playInAppAudio = false, vibrateInApp = false),
            FeedbackPolicy.resolvePoke(
                defaultPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = false,
                playbackMuted = false,
                safetyMuted = true,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )

        // Background with HAPTIC_ONLY: visual notification is silent and only in-app haptics run.
        val hapticPrefs = defaultPrefs.copy(settings = SoundCueSettings(mode = SoundCueMode.HAPTIC_ONLY))
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = true, playInAppAudio = false, vibrateInApp = true),
            FeedbackPolicy.resolvePoke(
                hapticPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = true,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )

        // Background with in-app cues OFF (unmuted): Android notification channel handles the single alert.
        val offPrefs = defaultPrefs.copy(settings = SoundCueSettings(mode = SoundCueMode.OFF))
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = false, playInAppAudio = false, vibrateInApp = false),
            FeedbackPolicy.resolvePoke(
                offPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = true,
                playbackMuted = false,
                safetyMuted = false,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )

        // Background with in-app cues OFF while safety muted: keep notification silent to avoid speaker leak.
        assertEquals(
            PokeAlertDecision(postNotification = true, silentNotification = true, playInAppAudio = false, vibrateInApp = false),
            FeedbackPolicy.resolvePoke(
                offPrefs,
                foreground = false,
                customBackgroundFeedbackAllowed = true,
                playbackMuted = false,
                safetyMuted = true,
                bluetoothRoutePending = false,
                sessionConnected = true,
            ),
        )
    }

    @Test
    fun effectiveStateImmediatelyReflectsQueuedStyleAndModeChangesBeforeDiskFlush() =
        runTest {
            val file = temp.newFile("sound_cues_effective.preferences_pb")
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = TestScope(dispatcher)
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            val prefs = SoundCuePreferences(store, scope)
            advanceUntilIdle()

            assertEquals(SoundCueStyle.CLASSIC_VOICE, prefs.state.value.settings.style)
            prefs.setStyle(SoundCueStyle.COMPACT_TONES)
            // Before disk flush finishes, published state still holds the old style,
            // while effectiveState already exposes the newly selected style for immediate preview.
            assertEquals(SoundCueStyle.CLASSIC_VOICE, prefs.state.value.settings.style)
            assertEquals(SoundCueStyle.COMPACT_TONES, prefs.effectiveState().settings.style)

            advanceUntilIdle()
            assertEquals(SoundCueStyle.COMPACT_TONES, prefs.state.value.settings.style)
            assertEquals(SoundCueStyle.COMPACT_TONES, prefs.effectiveState().settings.style)
        }
}
