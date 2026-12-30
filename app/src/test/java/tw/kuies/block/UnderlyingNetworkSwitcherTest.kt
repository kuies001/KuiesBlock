package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.vpn.UnderlyingCandidate
import tw.kuies.block.vpn.UnderlyingNetworkReason
import tw.kuies.block.vpn.UnderlyingNetworkSwitcher
import tw.kuies.block.vpn.UnderlyingSwitchAction
import tw.kuies.block.vpn.UnderlyingTransport

/**
 * Deterministic regression tests for the handover decision itself: duplicate callbacks, an
 * unvalidated Wi-Fi appearing, a candidate flapping inside the stability window, a lost current
 * network, and a candidate whose transport failed verification.
 */
class UnderlyingNetworkSwitcherTest {

    private fun wifi(handle: Long = 100L, validated: Boolean = true) =
        UnderlyingCandidate(handle, UnderlyingTransport.LOCAL, validated, metered = false)

    private fun cellular(handle: Long = 50L, validated: Boolean = true) =
        UnderlyingCandidate(handle, UnderlyingTransport.CELLULAR, validated, metered = true)

    private fun switcher(stabilityMillis: Long = 500L) = UnderlyingNetworkSwitcher(stabilityMillis)

    @Test
    fun noUsableNetworkAsksForNoChange() {
        val decision = switcher().evaluate(emptyList(), nowMillis = 1_000L)
        assertNull(decision.candidate)
        assertEquals(UnderlyingSwitchAction.NO_CANDIDATE, decision.action)
        assertEquals(UnderlyingNetworkReason.NO_USABLE_NETWORK, decision.reason)
    }

    @Test
    fun firstNetworkIsAppliedImmediately() {
        val s = switcher()
        val decision = s.evaluate(listOf(wifi()), nowMillis = 1_000L)
        assertEquals(UnderlyingSwitchAction.APPLY, decision.action)
        assertEquals(100L, decision.candidate?.handle)
    }

    @Test
    fun duplicateCallbacksForTheChosenNetworkDoNotRebuild() {
        val s = switcher()
        s.onApplied(wifi())
        repeat(20) { i ->
            val decision = s.evaluate(listOf(wifi()), nowMillis = 1_000L + i)
            assertEquals(UnderlyingSwitchAction.KEEP_CURRENT, decision.action)
        }
    }

    @Test
    fun validatedWifiNeedsToStayStableBeforeDisplacingValidatedCellular() {
        val s = switcher(500L)
        val cell = cellular()
        s.onApplied(cell)

        val first = s.evaluate(listOf(cell, wifi()), nowMillis = 1_000L)
        assertEquals(UnderlyingSwitchAction.HOLD_FOR_STABILITY, first.action)
        assertEquals(100L, first.candidate?.handle)

        // A second identical callback must not restart the stability clock.
        val stillWaiting = s.evaluate(listOf(cell, wifi()), nowMillis = 1_400L)
        assertEquals(UnderlyingSwitchAction.HOLD_FOR_STABILITY, stillWaiting.action)
        assertEquals(1_000L, stillWaiting.pendingSinceMillis)

        val ready = s.evaluate(listOf(cell, wifi()), nowMillis = 1_500L)
        assertEquals(UnderlyingSwitchAction.APPLY, ready.action)
        assertEquals(100L, ready.candidate?.handle)
    }

    @Test
    fun unvalidatedWifiNeverDisplacesValidatedCellularNoMatterHowLongItStays() {
        val s = switcher(100L)
        val cell = cellular()
        s.onApplied(cell)
        val unvalidated = wifi(validated = false)

        for (now in listOf(1_000L, 2_000L, 10_000L)) {
            val decision = s.evaluate(listOf(cell, unvalidated), nowMillis = now)
            assertEquals(UnderlyingSwitchAction.KEEP_CURRENT, decision.action)
            assertEquals(50L, decision.candidate?.handle)
        }
        assertNull(s.evaluate(listOf(cell, unvalidated), nowMillis = 10_100L).pendingHandle)

        // Once Android validates it, the normal short stability window starts.
        val validated = wifi(validated = true)
        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            s.evaluate(listOf(cell, validated), nowMillis = 11_000L).action
        )
        assertEquals(
            UnderlyingSwitchAction.APPLY,
            s.evaluate(listOf(cell, validated), nowMillis = 11_500L).action
        )
    }

    @Test
    fun aCandidateThatDisappearsInsideTheStabilityWindowRestartsTheClockWhenItReturns() {
        val s = switcher(500L)
        val cell = cellular()
        s.onApplied(cell)

        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            s.evaluate(listOf(cell, wifi()), nowMillis = 1_000L).action
        )
        // The candidate flaps out. The current network stays and the pending clock is cleared.
        val afterFlap = s.evaluate(listOf(cell), nowMillis = 1_200L)
        assertEquals(UnderlyingSwitchAction.KEEP_CURRENT, afterFlap.action)

        // It returns later: this is a new candidate observation, so it needs a fresh window.
        val returned = s.evaluate(listOf(cell, wifi()), nowMillis = 1_300L)
        assertEquals(UnderlyingSwitchAction.HOLD_FOR_STABILITY, returned.action)
        assertEquals(1_300L, returned.pendingSinceMillis)
        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            s.evaluate(listOf(cell, wifi()), nowMillis = 1_700L).action
        )
        assertEquals(
            UnderlyingSwitchAction.APPLY,
            s.evaluate(listOf(cell, wifi()), nowMillis = 1_800L).action
        )
    }

    @Test
    fun lostCurrentNetworkFailsOverImmediatelyWithoutWaitingForStability() {
        val s = switcher(5_000L)
        s.onApplied(wifi())
        // The Wi-Fi is gone; only cellular remains. It was never observed before, yet must apply now.
        val decision = s.evaluate(listOf(cellular()), nowMillis = 1_000L)
        assertEquals(UnderlyingSwitchAction.APPLY, decision.action)
        assertEquals(50L, decision.candidate?.handle)
        assertEquals(UnderlyingNetworkReason.CURRENT_NO_LONGER_USABLE, decision.reason)
    }

    @Test
    fun lostNetworkClearsAppliedSoTheSameHandleMustBeReappliedWhenItReturns() {
        val s = switcher(5_000L)
        s.onApplied(wifi())
        s.onAppliedCleared()

        val decision = s.evaluate(listOf(wifi()), nowMillis = 2_000L)
        assertEquals(UnderlyingSwitchAction.APPLY, decision.action)
        assertEquals(100L, decision.candidate?.handle)
    }

    @Test
    fun currentThatLosesValidationIsReplacedByValidatedCandidateImmediately() {
        val s = switcher(5_000L)
        s.onApplied(cellular())
        val cellUnvalidated = cellular(validated = false)
        val decision = s.evaluate(listOf(cellUnvalidated, wifi(validated = true)), nowMillis = 1_000L)
        assertEquals(UnderlyingSwitchAction.APPLY, decision.action)
        assertEquals(100L, decision.candidate?.handle)
    }

    @Test
    fun preferredSystemDefaultStillMustBeValidatedAndStable() {
        val s = switcher(500L)
        val cell = cellular()
        s.onApplied(cell)

        val unvalidatedPreferred = wifi(validated = false)
        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_VALIDATION,
            s.evaluate(listOf(cell, unvalidatedPreferred), nowMillis = 1_000L, preferred = unvalidatedPreferred).action
        )

        val validatedPreferred = wifi(handle = 200L, validated = true)
        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            s.evaluate(listOf(cell, validatedPreferred), nowMillis = 1_100L, preferred = validatedPreferred).action
        )
        assertEquals(
            UnderlyingSwitchAction.APPLY,
            s.evaluate(listOf(cell, validatedPreferred), nowMillis = 1_600L, preferred = validatedPreferred).action
        )
    }

    @Test
    fun candidateBlockedAfterFailedVerificationCannotDisplaceALiveCurrentButWinsIfCurrentDies() {
        val s = switcher(100L)
        val cell = cellular()
        val wifiCandidate = wifi()
        s.onApplied(cell)
        s.block(wifiCandidate.handle, untilMillis = 10_000L)

        // Blocked while cellular is alive, even after the stability window.
        assertEquals(
            UnderlyingSwitchAction.KEEP_CURRENT,
            s.evaluate(listOf(cell, wifiCandidate), nowMillis = 5_000L).action
        )
        // Once cellular is gone, the block must not leave the tunnel with no upstream.
        val decision = s.evaluate(listOf(wifiCandidate), nowMillis = 5_100L)
        assertEquals(UnderlyingSwitchAction.APPLY, decision.action)
        assertEquals(100L, decision.candidate?.handle)
    }

    @Test
    fun blockExpiresAndCandidateCanBeRetriedAfterBackoff() {
        val s = switcher(100L)
        val cell = cellular()
        s.onApplied(cell)
        s.block(100L, untilMillis = 10_000L)

        assertEquals(
            UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            s.evaluate(listOf(cell, wifi()), nowMillis = 10_000L).action
        )
        assertEquals(
            UnderlyingSwitchAction.APPLY,
            s.evaluate(listOf(cell, wifi()), nowMillis = 10_100L).action
        )
    }

    @Test
    fun applyingNewNetworkClearsPendingAndUnblocksIt() {
        val s = switcher(500L)
        val cell = cellular()
        s.onApplied(cell)
        s.block(100L, untilMillis = 50_000L)
        s.onApplied(wifi())
        assertEquals(100L, s.applied?.handle)
        // Same network no longer requires work; its block was cleared on acceptance.
        assertEquals(
            UnderlyingSwitchAction.KEEP_CURRENT,
            s.evaluate(listOf(cell, wifi()), nowMillis = 1_000L).action
        )
    }

    @Test
    fun stabilityClockIsDrivenByTheClockNotByEventCount() {
        val s = switcher(500L)
        val cell = cellular()
        s.onApplied(cell)
        // Many callbacks in a single millisecond must not pretend stability time has passed.
        repeat(100) {
            assertEquals(
                UnderlyingSwitchAction.HOLD_FOR_STABILITY,
                s.evaluate(listOf(cell, wifi()), nowMillis = 1_000L).action
            )
        }
        assertTrue(s.evaluate(listOf(cell, wifi()), nowMillis = 1_499L).action == UnderlyingSwitchAction.HOLD_FOR_STABILITY)
        assertTrue(s.evaluate(listOf(cell, wifi()), nowMillis = 1_500L).action == UnderlyingSwitchAction.APPLY)
    }
}
