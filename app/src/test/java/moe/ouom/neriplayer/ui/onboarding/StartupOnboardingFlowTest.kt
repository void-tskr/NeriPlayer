package moe.ouom.neriplayer.ui.onboarding

import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingControlPlacement
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupOnboardingFlowTest {

    @Test
    fun `onboarding keeps only language motion and permissions in order`() {
        val steps = StartupStep.entries
        assertEquals(
            listOf(StartupStep.Language, StartupStep.Motion, StartupStep.Permissions),
            steps
        )
        assertEquals(StartupStep.Permissions, steps.last())
        // 权限说明是最后一步，同意门禁挂在离开这一步之前，不需要先同意才能进入
        steps.forEach { assertFalse(it.requiresConsent) }
    }

    @Test
    fun `permissions step cannot be left before the privacy notice is accepted`() {
        assertTrue(canEnterStartupStep(StartupStep.Motion, disclaimerAccepted = false))
        assertTrue(canEnterStartupStep(StartupStep.Permissions, disclaimerAccepted = false))
        assertTrue(canEnterStartupStep(StartupStep.Permissions, disclaimerAccepted = true))
        assertTrue(canLeaveStartupStepForward(StartupStep.Language, disclaimerAccepted = false))
        assertTrue(canLeaveStartupStepForward(StartupStep.Motion, disclaimerAccepted = false))
        assertFalse(canLeaveStartupStepForward(StartupStep.Permissions, disclaimerAccepted = false))
        assertTrue(canLeaveStartupStepForward(StartupStep.Permissions, disclaimerAccepted = true))
        assertTrue(shouldAdvanceAfterStartupConsent(StartupStep.Permissions))
        assertFalse(shouldAdvanceAfterStartupConsent(StartupStep.Motion))
    }

    @Test
    fun `chapters group the three steps for the segmented progress`() {
        val segments = startupChapterSegments()
        assertEquals(StartupChapter.entries, segments.map(StartupChapterSegment::chapter))
        assertEquals(StartupStep.entries.size, segments.sumOf(StartupChapterSegment::stepCount))
        assertEquals(
            listOf(
                StartupChapterSegment(StartupChapter.Look, 0, 2),
                StartupChapterSegment(StartupChapter.Privacy, 2, 1)
            ),
            segments
        )
    }

    @Test
    fun `every screen shape keeps all three steps`() {
        assertTrue(isStartupTabletLandscape(isLandscape = true, smallestScreenWidthDp = 800))
        assertFalse(isStartupTabletLandscape(isLandscape = false, smallestScreenWidthDp = 800))
        // 手机横屏不再有单独的歌词步骤
        assertFalse(isStartupTabletLandscape(isLandscape = true, smallestScreenWidthDp = 411))

        assertEquals(StartupStep.entries, startupStepsFor(tabletLandscape = false))
        assertEquals(StartupStep.entries, startupStepsFor(tabletLandscape = true))
    }

    @Test
    fun `portrait tablets read in one column like phones and only wide landscape splits panes`() {
        assertFalse(isStartupOnboardingTwoPane(width = 800.dp, height = 1_200.dp))
        assertFalse(isStartupOnboardingTwoPane(width = 600.dp, height = 900.dp))
        assertFalse(isStartupOnboardingTwoPane(width = 360.dp, height = 640.dp))
        assertFalse(isStartupOnboardingTwoPane(width = 568.dp, height = 320.dp))
        assertTrue(isStartupOnboardingTwoPane(width = 1_200.dp, height = 800.dp))
        assertTrue(isStartupOnboardingTwoPane(width = 720.dp, height = 320.dp))
    }

    @Test
    fun `only a short two pane sidebar tightens the heading`() {
        assertTrue(isStartupOnboardingShortSidebar(twoPane = true, height = 552.dp))
        assertFalse(isStartupOnboardingShortSidebar(twoPane = true, height = 752.dp))
        assertFalse(isStartupOnboardingShortSidebar(twoPane = false, height = 552.dp))
    }

    @Test
    fun `a step missing from the sequence falls back to the closest earlier step`() {
        val steps = startupStepsFor(tabletLandscape = false)
        steps.forEach { step ->
            assertEquals(step, resolveStartupStepInSequence(step, steps))
        }
        assertEquals(
            StartupStep.Motion,
            resolveStartupStepInSequence(StartupStep.Permissions, steps - StartupStep.Permissions)
        )
        assertEquals(
            StartupStep.Permissions,
            resolveStartupStepInSequence(StartupStep.Language, listOf(StartupStep.Permissions))
        )
    }

    @Test
    fun `changing the now playing size carries the lyrics size only while they match`() {
        val following = PlaybackControlLayoutPreferences()
        assertEquals(
            PlaybackControlLayoutPreferences(nowPlayingSize = PlaybackControlSize.LARGE, lyricsSize = PlaybackControlSize.LARGE),
            linkStartupLyricsControlSize(following, following.copy(nowPlayingSize = PlaybackControlSize.LARGE))
        )
        val custom = PlaybackControlLayoutPreferences(lyricsSize = PlaybackControlSize.SMALL)
        assertEquals(
            custom.copy(nowPlayingSize = PlaybackControlSize.LARGE),
            linkStartupLyricsControlSize(custom, custom.copy(nowPlayingSize = PlaybackControlSize.LARGE))
        )
        val placementOnly = following.copy(nowPlayingPlacement = NowPlayingControlPlacement.BOTTOM)
        assertEquals(placementOnly, linkStartupLyricsControlSize(following, placementOnly))
    }

    @Test
    fun `a choice joins the rail after its own step`() {
        assertFalse(isStartupChoiceInRail(StartupChoice.Language, StartupStep.Language))
        assertTrue(isStartupChoiceInRail(StartupChoice.Language, StartupStep.Motion))
        assertTrue(isStartupChoiceInRail(StartupChoice.Language, StartupStep.Permissions))
        assertFalse(isStartupChoiceInRail(StartupChoice.Motion, StartupStep.Motion))
        assertTrue(isStartupChoiceInRail(StartupChoice.Motion, StartupStep.Permissions))
    }

    @Test
    fun `privacy countdown progress fills the button as seconds pass`() {
        assertEquals(0f, resolveStartupPrivacyCountdownProgress(STARTUP_PRIVACY_COUNTDOWN_SECONDS), 0.0001f)
        assertEquals(0.6f, resolveStartupPrivacyCountdownProgress(2, 5), 0.0001f)
        assertEquals(1f, resolveStartupPrivacyCountdownProgress(0), 0.0001f)
        assertEquals(1f, resolveStartupPrivacyCountdownProgress(3, 0), 0.0001f)
    }

    @Test
    fun `notification permission confirmation ignores taps outside the dialog`() {
        assertFalse(StartupNotificationWarningDialogProperties.dismissOnClickOutside)
        assertTrue(StartupNotificationWarningDialogProperties.dismissOnBackPress)
    }
}
