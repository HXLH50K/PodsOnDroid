package moe.chenxy.hyperpods.utils

import org.junit.Assert.*
import org.junit.Test

class HeadphonePanelMotionTest {
    @Test fun restingFrameMatchesGlassAndOpaqueWindowBaselines() {
        val glass = HeadphonePanelMotion.restingFrame(blurEnabled = true, density = 3f)
        assertEquals(1f, glass.alpha, .0001f)
        assertEquals(1f, glass.scale, .0001f)
        assertEquals(255, glass.panelBlurAlpha)
        assertEquals(216, glass.panelBlurRadiusPx)
        assertEquals(72, glass.behindBlurRadiusPx)
        assertEquals(.22f, glass.dimAmount, .0001f)

        val opaque = HeadphonePanelMotion.restingFrame(blurEnabled = false, density = 3f)
        assertEquals(1f, opaque.alpha, .0001f)
        assertEquals(1f, opaque.scale, .0001f)
        assertEquals(0, opaque.panelBlurAlpha)
        assertEquals(0, opaque.panelBlurRadiusPx)
        assertEquals(0, opaque.behindBlurRadiusPx)
        assertEquals(.48f, opaque.dimAmount, .0001f)
    }

    @Test fun enterFadesScalesAndRampsBlurToRestingFrame() {
        val start = HeadphonePanelMotion.enterFrame(0f, blurEnabled = true, density = 3f)
        val mid = HeadphonePanelMotion.enterFrame(.5f, blurEnabled = true, density = 3f)
        val end = HeadphonePanelMotion.enterFrame(1f, blurEnabled = true, density = 3f)
        val resting = HeadphonePanelMotion.restingFrame(blurEnabled = true, density = 3f)

        assertEquals(0f, start.alpha, .0001f)
        assertEquals(HeadphonePanelMotion.ENTER_START_SCALE, start.scale, .0001f)
        assertEquals(0, start.panelBlurAlpha)
        assertEquals(0, start.panelBlurRadiusPx)
        assertEquals(0, start.behindBlurRadiusPx)
        assertEquals(0f, start.dimAmount, .0001f)

        assertTrue(mid.alpha in 0f..1f && mid.scale in start.scale..end.scale)
        assertTrue(mid.panelBlurRadiusPx in 1 until resting.panelBlurRadiusPx)
        assertTrue(mid.behindBlurRadiusPx in 1 until resting.behindBlurRadiusPx)
        assertEquals(resting, end)

        assertEquals(
            HeadphonePanelMotion.restingFrame(blurEnabled = false, density = 3f),
            HeadphonePanelMotion.enterFrame(1f, blurEnabled = false, density = 3f),
        )
        assertEquals(0, HeadphonePanelMotion.enterFrame(.5f, blurEnabled = false, density = 3f).panelBlurRadiusPx)
    }

    @Test fun exitFadesScalesAndClearsPanelBlurBeforeFadeCompletes() {
        val start = HeadphonePanelMotion.exitFrame(0f, blurEnabled = true, density = 2.75f)
        val early = HeadphonePanelMotion.exitFrame(.35f, blurEnabled = true, density = 2.75f)
        val cleared = HeadphonePanelMotion.exitFrame(.70f, blurEnabled = true, density = 2.75f)
        val end = HeadphonePanelMotion.exitFrame(1f, blurEnabled = true, density = 2.75f)

        assertTrue(early.alpha in 0f..1f && early.alpha < start.alpha && cleared.alpha in 0f..early.alpha && end.alpha == 0f)
        assertTrue(early.scale < start.scale && cleared.scale < early.scale && cleared.scale > end.scale)
        assertEquals(HeadphonePanelMotion.EXIT_END_SCALE, end.scale, .0001f)
        assertTrue(early.panelBlurAlpha in 1 until 255 && cleared.panelBlurAlpha == 0 && end.panelBlurAlpha == 0)
        assertTrue(early.panelBlurRadiusPx in 1 until start.panelBlurRadiusPx && cleared.panelBlurRadiusPx == 0 && end.panelBlurRadiusPx == 0)
        assertTrue(early.behindBlurRadiusPx in 1 until start.behindBlurRadiusPx && end.behindBlurRadiusPx == 0)
        assertTrue(early.dimAmount > 0f && early.dimAmount < start.dimAmount && end.dimAmount == 0f)
    }

    @Test fun opaqueExitNeverIntroducesBlurWhileClearingDim() {
        val mid = HeadphonePanelMotion.exitFrame(.5f, blurEnabled = false, density = 3f)
        val end = HeadphonePanelMotion.exitFrame(1f, blurEnabled = false, density = 3f)

        assertEquals(0, mid.panelBlurAlpha)
        assertEquals(0, mid.panelBlurRadiusPx)
        assertEquals(0, mid.behindBlurRadiusPx)
        assertTrue(mid.dimAmount > 0f && mid.dimAmount < HeadphonePanelMotion.OPAQUE_DIM_AMOUNT)
        assertEquals(0f, end.dimAmount, .0001f)
    }

    @Test fun progressClampsSafelyAndInvalidInputsAreRejected() {
        assertEquals(
            HeadphonePanelMotion.exitFrame(0f, blurEnabled = true, density = 2f),
            HeadphonePanelMotion.exitFrame(-.25f, blurEnabled = true, density = 2f),
        )
        assertEquals(
            HeadphonePanelMotion.exitFrame(1f, blurEnabled = true, density = 2f),
            HeadphonePanelMotion.exitFrame(1.5f, blurEnabled = true, density = 2f),
        )
        assertThrows(IllegalArgumentException::class.java) {
            HeadphonePanelMotion.exitFrame(Float.NaN, blurEnabled = true, density = 2f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HeadphonePanelMotion.exitFrame(.5f, blurEnabled = true, density = 0f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            HeadphonePanelMotion.exitFrame(.5f, blurEnabled = true, density = Float.POSITIVE_INFINITY)
        }
    }

    @Test fun exitAnimationRespectsReducedMotionAndWindowReadiness() {
        assertTrue(HeadphonePanelMotion.shouldAnimateExit(
            animated = true, animatorsEnabled = true, windowVisible = true, hasWindowSize = true))
        assertFalse(HeadphonePanelMotion.shouldAnimateExit(
            animated = false, animatorsEnabled = true, windowVisible = true, hasWindowSize = true))
        assertFalse(HeadphonePanelMotion.shouldAnimateExit(
            animated = true, animatorsEnabled = false, windowVisible = true, hasWindowSize = true))
        assertFalse(HeadphonePanelMotion.shouldAnimateExit(
            animated = true, animatorsEnabled = true, windowVisible = false, hasWindowSize = true))
        assertFalse(HeadphonePanelMotion.shouldAnimateExit(
            animated = true, animatorsEnabled = true, windowVisible = true, hasWindowSize = false))
    }
}
