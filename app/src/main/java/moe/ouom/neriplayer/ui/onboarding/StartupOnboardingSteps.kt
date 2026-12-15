package moe.ouom.neriplayer.ui.onboarding

import moe.ouom.neriplayer.data.model.auth.SavedCookieAuthState
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthState
import moe.ouom.neriplayer.ui.screen.nowplaying.isNowPlayingPhoneLandscape

internal enum class StartupChapter {
    Look,
    Privacy
}

/**
 * 引导只保留三步: 选语言、按设备选性能档位、说明权限与隐私。
 * 界面风格已固定为简洁风格, 不再让用户选择。
 */
internal enum class StartupStep(val chapter: StartupChapter) {
    Language(StartupChapter.Look),
    Motion(StartupChapter.Look),
    Permissions(StartupChapter.Privacy);

    /** 权限说明是最后一步, 没有需要同意后才能进入的后续步骤 */
    val requiresConsent: Boolean
        get() = ordinal > Permissions.ordinal
}

internal enum class StartupChoice(val step: StartupStep) {
    Language(StartupStep.Language),
    Motion(StartupStep.Motion)
}

/** 与播放页同一套判断, 引导里看到的布局和实际进入播放页时一致 */
internal fun isStartupTabletLandscape(isLandscape: Boolean, smallestScreenWidthDp: Int): Boolean =
    isLandscape && !isNowPlayingPhoneLandscape(isLandscape, smallestScreenWidthDp)

/** 三步精简后的引导在所有屏幕形态下都保留全部步骤 */
internal fun startupStepsFor(tabletLandscape: Boolean): List<StartupStep> = StartupStep.entries

/** 旋转后当前步骤可能不在新序列里, 落到它之前最近的一步, 不让用户被推着往前走 */
internal fun resolveStartupStepInSequence(step: StartupStep, steps: List<StartupStep>): StartupStep =
    if (step in steps) step else steps.lastOrNull { it.ordinal < step.ordinal } ?: steps.first()

internal data class StartupChapterSegment(
    val chapter: StartupChapter,
    val firstStepIndex: Int,
    val stepCount: Int
)

internal fun startupChapterSegments(
    steps: List<StartupStep> = StartupStep.entries
): List<StartupChapterSegment> {
    val segments = mutableListOf<StartupChapterSegment>()
    steps.forEachIndexed { index, step ->
        val last = segments.lastOrNull()
        if (last != null && last.chapter == step.chapter) {
            segments[segments.lastIndex] = last.copy(stepCount = last.stepCount + 1)
        } else {
            segments += StartupChapterSegment(step.chapter, index, 1)
        }
    }
    return segments
}

internal fun calculateStartupOnboardingProgress(stepIndex: Int, stepCount: Int): Float {
    if (stepCount <= 0) return 0f
    return ((stepIndex + 1).toFloat() / stepCount).coerceIn(0f, 1f)
}

internal fun shouldAdvanceStartupOnboarding(
    permissionRequestActive: Boolean,
    permissionNavigationBlocked: Boolean
): Boolean = !permissionRequestActive && !permissionNavigationBlocked

internal const val STARTUP_STEP_TAP_GUARD_MILLIS = 250L

// 只拦截切页后极短时间内的重复点按, 防止双击越过一步; 不等动画收尾, 连续点按都会生效
internal fun canNavigateStartupOnboardingStep(
    finishing: Boolean,
    millisSinceLastStepChange: Long
): Boolean = !finishing && millisSinceLastStepChange >= STARTUP_STEP_TAP_GUARD_MILLIS

// 返回允许打断动画, 切页本身可逆
internal fun canNavigateStartupOnboardingBack(
    finishing: Boolean,
    stepIndex: Int
): Boolean = !finishing && stepIndex > 0

/** 权限说明是最后一步, 隐私同意门禁挂在这里: 同意之前不能继续完成引导 */
internal fun canLeaveStartupStepForward(
    step: StartupStep,
    disclaimerAccepted: Boolean
): Boolean = step != StartupStep.Permissions || disclaimerAccepted

internal fun canEnterStartupStep(
    step: StartupStep,
    disclaimerAccepted: Boolean
): Boolean = !step.requiresConsent || disclaimerAccepted

// 同意要等完整说明收起才写入, 这段时间里用户可能已经返回上一步, 那时不能再把人拉去下一步
// 权限说明是最后一步, 在这里同意就直接完成引导
internal fun shouldAdvanceAfterStartupConsent(currentStep: StartupStep): Boolean =
    currentStep == StartupStep.Permissions

/** 已经做过的选择收进顶部胶囊, 当前步骤和完成页用各自的大卡片承接同一个共享元素 */
internal fun isStartupChoiceInRail(choice: StartupChoice, currentStep: StartupStep): Boolean =
    currentStep.ordinal > choice.step.ordinal

internal const val STARTUP_PRIVACY_COUNTDOWN_SECONDS = 5

internal fun resolveStartupPrivacyCountdownProgress(
    remainingSeconds: Int,
    totalSeconds: Int = STARTUP_PRIVACY_COUNTDOWN_SECONDS
): Float {
    if (totalSeconds <= 0) return 1f
    return (1f - remainingSeconds.toFloat() / totalSeconds).coerceIn(0f, 1f)
}

internal const val STARTUP_NOTIFICATION_PERMISSION_WARNING_ATTEMPTS = 2

internal fun shouldShowStartupNotificationPermissionWarning(
    permissionSupported: Boolean,
    permissionGranted: Boolean,
    attempts: Int
): Boolean = permissionSupported && !permissionGranted &&
    attempts < STARTUP_NOTIFICATION_PERMISSION_WARNING_ATTEMPTS

internal fun hasFinishedStartupNotificationPermissionWarning(
    attempts: Int
): Boolean = attempts >= STARTUP_NOTIFICATION_PERMISSION_WARNING_ATTEMPTS

internal fun shouldWarnStartupNoPlatformConnected(
    biliState: SavedCookieAuthState,
    neteaseState: SavedCookieAuthState,
    youTubeState: YouTubeAuthState
): Boolean = biliState == SavedCookieAuthState.Missing &&
    neteaseState == SavedCookieAuthState.Missing &&
    youTubeState == YouTubeAuthState.Missing

internal fun shouldPromptStartupEnhancedAdvancedBlur(
    advancedBlurAvailable: Boolean,
    enhancedAdvancedBlurEnabled: Boolean,
    backgroundImageImported: Boolean
): Boolean = advancedBlurAvailable && backgroundImageImported && !enhancedAdvancedBlurEnabled

/**
 * 步骤切换时新旧两页的玻璃卡片都要保持活跃
 * 只激活目标页会让旧页卡片在淡出前先失去底板, 前进后退时看起来一闪
 */
internal fun resolveStartupGlassNavigationOwners(currentStep: StartupStep, targetStep: StartupStep): Set<Any> =
    linkedSetOf(currentStep, targetStep)
