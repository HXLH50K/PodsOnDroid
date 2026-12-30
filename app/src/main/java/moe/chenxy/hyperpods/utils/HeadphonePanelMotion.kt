package moe.chenxy.hyperpods.utils

import kotlin.math.roundToInt

internal object HeadphonePanelMotion {
    const val ENTER_DURATION_MS = 200L
    const val ENTER_START_SCALE = 0.90f
    const val EXIT_DURATION_MS = 220L
    const val EXIT_END_SCALE = 0.86f
    const val PANEL_BLUR_DP = 72f
    const val BEHIND_BLUR_DP = 24f
    const val BLUR_DIM_AMOUNT = 0.22f
    const val OPAQUE_DIM_AMOUNT = 0.48f
    private const val PANEL_BLUR_CLEAR_PROGRESS = 0.65f
    private const val BACKDROP_CLEAR_PROGRESS = 0.85f

    data class Frame(
        val alpha: Float,
        val scale: Float,
        val panelBlurAlpha: Int,
        val panelBlurRadiusPx: Int,
        val behindBlurRadiusPx: Int,
        val dimAmount: Float,
    )

    fun shouldAnimateExit(
        animated: Boolean,
        animatorsEnabled: Boolean,
        windowVisible: Boolean,
        hasWindowSize: Boolean,
    ): Boolean = animated && animatorsEnabled && windowVisible && hasWindowSize

    fun restingFrame(blurEnabled: Boolean, density: Float): Frame =
        exitFrame(progress = 0f, blurEnabled = blurEnabled, density = density)

    fun enterFrame(progress: Float, blurEnabled: Boolean, density: Float): Frame {
        require(progress.isFinite() && density.isFinite() && density > 0f)
        val clamped = progress.coerceIn(0f, 1f)
        val basePanelBlur = if (blurEnabled) (PANEL_BLUR_DP * density).toInt() else 0
        val baseBehindBlur = if (blurEnabled) (BEHIND_BLUR_DP * density).toInt() else 0
        val baseDim = if (blurEnabled) BLUR_DIM_AMOUNT else OPAQUE_DIM_AMOUNT
        return Frame(
            alpha = clamped,
            scale = ENTER_START_SCALE + (1f - ENTER_START_SCALE) * clamped,
            panelBlurAlpha = if (blurEnabled) (clamped * 255f).roundToInt().coerceIn(0, 255) else 0,
            panelBlurRadiusPx = (basePanelBlur * clamped).roundToInt().coerceIn(0, basePanelBlur),
            behindBlurRadiusPx = (baseBehindBlur * clamped).roundToInt().coerceIn(0, baseBehindBlur),
            dimAmount = baseDim * clamped,
        )
    }

    fun exitFrame(progress: Float, blurEnabled: Boolean, density: Float): Frame {
        require(progress.isFinite() && density.isFinite() && density > 0f)
        val clamped = progress.coerceIn(0f, 1f)
        val remaining = 1f - clamped
        // Clear the card's cross-window blur region earlier so no ghost blur box outlives the fading card.
        val panelBlurFactor = (1f - (clamped / PANEL_BLUR_CLEAR_PROGRESS).coerceIn(0f, 1f)).let { it * it }
        val backdropRemaining = 1f - (clamped / BACKDROP_CLEAR_PROGRESS).coerceIn(0f, 1f)
        val basePanelBlur = if (blurEnabled) (PANEL_BLUR_DP * density).toInt() else 0
        val baseBehindBlur = if (blurEnabled) (BEHIND_BLUR_DP * density).toInt() else 0
        val baseDim = if (blurEnabled) BLUR_DIM_AMOUNT else OPAQUE_DIM_AMOUNT
        return Frame(
            alpha = remaining,
            scale = 1f - (1f - EXIT_END_SCALE) * clamped,
            panelBlurAlpha = if (blurEnabled) (panelBlurFactor * 255f).roundToInt().coerceIn(0, 255) else 0,
            panelBlurRadiusPx = (basePanelBlur * panelBlurFactor).roundToInt().coerceIn(0, basePanelBlur),
            behindBlurRadiusPx = (baseBehindBlur * backdropRemaining * backdropRemaining)
                .roundToInt().coerceIn(0, baseBehindBlur),
            dimAmount = baseDim * backdropRemaining,
        )
    }
}
