package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.core.ProtectionState
import tw.kuies.block.ui.ShieldRingAnimation

/**
 * The shield rings animate only in the verified active foreground state, expand slowly and fade
 * out; the shield itself has no animated geometry at all.
 */
class ShieldRingAnimationTest {

    @Test
    fun onlyActiveForegroundRunningServiceWithAnimationsOnGetsRings() {
        assertTrue(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.ACTIVE,
                isServiceRunning = true,
                isForeground = true,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.ACTIVE,
                isServiceRunning = false,
                isForeground = true,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.ACTIVE,
                isServiceRunning = true,
                isForeground = false,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.ACTIVE,
                isServiceRunning = true,
                isForeground = true,
                animationsEnabled = false
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.STARTING,
                isServiceRunning = true,
                isForeground = true,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.ERROR,
                isServiceRunning = true,
                isForeground = true,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.NOT_AUTHORIZED,
                isServiceRunning = false,
                isForeground = true,
                animationsEnabled = true
            )
        )
        assertFalse(
            ShieldRingAnimation.shouldAnimate(
                ProtectionState.AUTHORIZED_IDLE,
                isServiceRunning = false,
                isForeground = true,
                animationsEnabled = true
            )
        )
    }

    @Test
    fun ringsArePhaseShiftedAndExpandOutwardsWithinTheMedallion() {
        val progress = 0.2f
        val phases = (0 until ShieldRingAnimation.RING_COUNT)
            .map { ShieldRingAnimation.phase(it, progress) }
        assertEquals(ShieldRingAnimation.RING_COUNT, phases.distinct().size)
        phases.forEach { phase ->
            assertTrue(phase >= 0f && phase < 1f)
        }

        (0 until ShieldRingAnimation.RING_COUNT).forEach { index ->
            val start = ShieldRingAnimation.radiusFraction(index, 0f)
            val later = ShieldRingAnimation.radiusFraction(index, 0.01f)
            assertTrue(later > start)
            assertTrue(start >= ShieldRingAnimation.BASE_RADIUS_FRACTION - 0.0001f)
            assertTrue(later <= ShieldRingAnimation.MAX_RADIUS_FRACTION + 0.0001f)
            assertEquals(
                ShieldRingAnimation.MAX_RADIUS_FRACTION,
                ShieldRingAnimation.radiusFraction(index, progressForPhase(index, 0.9999f)),
                0.01f
            )
        }
    }

    @Test
    fun ringsFadeOutAndNeverExceedTheLowKeyAlpha() {
        (0 until ShieldRingAnimation.RING_COUNT).forEach { index ->
            val alphaAtStart = ShieldRingAnimation.alpha(index, progressForPhase(index, 0f))
            val alphaAtEnd = ShieldRingAnimation.alpha(index, progressForPhase(index, 0.9999f))
            assertTrue(
                "ring $index must be nearly transparent before it restarts",
                alphaAtEnd < 0.01f
            )
            assertTrue(alphaAtStart <= ShieldRingAnimation.MAX_ALPHA + 0.0001f)
            var previous = alphaAtStart
            var rising = true
            var sawFall = false
            var t = 0f
            while (t <= 1f) {
                val alpha = ShieldRingAnimation.alpha(index, progressForPhase(index, t))
                assertTrue(alpha >= 0f)
                assertTrue(alpha <= ShieldRingAnimation.MAX_ALPHA + 0.0001f)
                if (rising && alpha < previous) {
                    rising = false
                    sawFall = true
                }
                if (!rising) {
                    assertTrue(
                        "ring $index must only fade after its short fade-in",
                        alpha <= previous + 0.0001f
                    )
                }
                previous = alpha
                t += 0.01f
            }
            assertTrue("ring $index must fade out", sawFall)
        }
    }

    private fun progressForPhase(index: Int, phase: Float): Float {
        val raw = phase - index.toFloat() / ShieldRingAnimation.RING_COUNT
        return ((raw % 1f) + 1f) % 1f
    }

    @Test
    fun cycleStaysSlowAndDoesNotFlash() {
        assertTrue(ShieldRingAnimation.CYCLE_MILLIS in 2000..4000)
        assertEquals(3, ShieldRingAnimation.RING_COUNT)
        assertTrue(ShieldRingAnimation.MAX_ALPHA <= 0.5f)
    }
}
