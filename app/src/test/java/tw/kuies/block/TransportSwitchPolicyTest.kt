package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.dns.DnsFallbackDecision
import tw.kuies.block.dns.DnsFallbackMachine
import tw.kuies.block.dns.DnsUpstreamRole
import tw.kuies.block.vpn.SwitchFailureGrace
import tw.kuies.block.vpn.TransportSwitchPolicy
import tw.kuies.block.vpn.TransportSwitchPolicy.VerifyOutcome

/**
 * Regression tests for the staged transport swap and the bounded failure-grace window.
 *
 * A result may only act on the swap it was started for and on the still-current transport
 * generation. A failed proof rolls back only while the previous network is usable; a lost
 * previous network is never kept in service. A real outage still reaches fail-open after the
 * grace window expires.
 */
class TransportSwitchPolicyTest {

    @Test
    fun matchingSuccessfulProofAcceptsTheNewTransport() {
        assertEquals(
            VerifyOutcome.ACCEPT_NEW,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = 7L,
                expectedGeneration = 7L,
                success = true,
                previousUsable = true
            )
        )
    }

    @Test
    fun failedProofRollsBackWhileThePreviousNetworkIsStillUsable() {
        assertEquals(
            VerifyOutcome.ROLLBACK_TO_PREVIOUS,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = 7L,
                expectedGeneration = 7L,
                success = false,
                previousUsable = true
            )
        )
    }

    @Test
    fun failedProofKeepsTheNewPathWhenThePreviousNetworkIsGone() {
        assertEquals(
            VerifyOutcome.KEEP_NEW_CLOSE_PREVIOUS,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = 7L,
                expectedGeneration = 7L,
                success = false,
                previousUsable = false
            )
        )
    }

    @Test
    fun aLateProofFromARetiredSwapIsIgnored() {
        // Swap 7 was superseded by swap 8; its late failure must not roll back swap 8.
        assertEquals(
            VerifyOutcome.IGNORE_STALE,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = 8L,
                expectedGeneration = 8L,
                success = false,
                previousUsable = true
            )
        )
    }

    @Test
    fun aLateProofFromAnOlderTransportGenerationIsIgnored() {
        assertEquals(
            VerifyOutcome.IGNORE_STALE,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = 7L,
                expectedGeneration = 8L,
                success = true,
                previousUsable = true
            )
        )
    }

    @Test
    fun aProofWithNoPendingSwapIsIgnored() {
        assertEquals(
            VerifyOutcome.IGNORE_STALE,
            TransportSwitchPolicy.verifyOutcome(
                resultGeneration = 7L,
                pendingGeneration = null,
                expectedGeneration = 7L,
                success = false,
                previousUsable = false
            )
        )
    }

    @Test
    fun timeoutIsHandledLikeAFailedProof() {
        // The timeout path calls verifyOutcome with success=false and the pending generation.
        assertEquals(
            VerifyOutcome.ROLLBACK_TO_PREVIOUS,
            TransportSwitchPolicy.verifyOutcome(3L, 3L, 3L, success = false, previousUsable = true)
        )
        assertEquals(
            VerifyOutcome.KEEP_NEW_CLOSE_PREVIOUS,
            TransportSwitchPolicy.verifyOutcome(3L, 3L, 3L, success = false, previousUsable = false)
        )
    }

    @Test
    fun failureGraceIgnoresOnlyBoundedHandoverTransients() {
        val grace = SwitchFailureGrace(graceMillis = 1_000L)
        assertTrue(grace.allowsFailureCounting(nowMillis = 100L))
        grace.open(nowMillis = 1_000L)
        assertFalse(grace.allowsFailureCounting(nowMillis = 1_000L))
        assertFalse(grace.allowsFailureCounting(nowMillis = 1_999L))
        assertTrue(grace.allowsFailureCounting(nowMillis = 2_000L))
    }

    @Test
    fun closingTheGraceWindowLetsRealFailuresCountImmediately() {
        val grace = SwitchFailureGrace(graceMillis = 5_000L)
        grace.open(nowMillis = 1_000L)
        assertFalse(grace.allowsFailureCounting(nowMillis = 1_500L))
        grace.close()
        assertTrue(grace.allowsFailureCounting(nowMillis = 1_600L))
    }

    @Test
    fun repeatedSwitchesNeverShortenAnOpenGraceWindow() {
        val grace = SwitchFailureGrace(graceMillis = 2_000L)
        grace.open(nowMillis = 1_000L)
        grace.open(nowMillis = 500L)
        assertFalse(grace.allowsFailureCounting(nowMillis = 2_900L))
        assertTrue(grace.allowsFailureCounting(nowMillis = 3_000L))
    }

    @Test
    fun realOutageStillFailsOpenAfterGraceAndRecoveryStillWorks() {
        val grace = SwitchFailureGrace(graceMillis = 1_000L)
        val machine = DnsFallbackMachine(initiallyEnabled = true)
        grace.open(nowMillis = 10_000L)

        // Handover transients inside the grace window never reach the machine.
        var now = 10_250L
        repeat(5) {
            if (grace.allowsFailureCounting(now)) {
                machine.onQueryFailure(DnsUpstreamRole.PRIMARY, now)
            }
            now += 100L
        }
        assertEquals(DnsFallbackDecision.NONE, machine.onQuerySuccess(DnsUpstreamRole.PRIMARY))

        // A real outage after the window reaches the normal thresholds.
        now = 11_100L
        assertTrue(grace.allowsFailureCounting(now))
        assertEquals(DnsFallbackDecision.NONE, machine.onQueryFailure(DnsUpstreamRole.PRIMARY, now))
        assertEquals(DnsFallbackDecision.NONE, machine.onQueryFailure(DnsUpstreamRole.PRIMARY, now + 100L))
        assertEquals(DnsFallbackDecision.TRY_BACKUP, machine.onQueryFailure(DnsUpstreamRole.PRIMARY, now + 200L))
        assertEquals(DnsFallbackDecision.SWITCHED_TO_BACKUP, machine.onBackupProbeSuccess(now + 300L))
        assertEquals(DnsFallbackDecision.SWITCHED_TO_PRIMARY, machine.onPrimaryProbeSuccess())
    }

    @Test
    fun aSwitchFailureWithGraceClosedCountsImmediately() {
        val grace = SwitchFailureGrace(graceMillis = 4_000L)
        // No switch window ever opened: the first failures count normally.
        assertTrue(grace.allowsFailureCounting(10_000L))
        val probe = DnsFallbackMachine(initiallyEnabled = true)
        assertEquals(DnsFallbackDecision.NONE, probe.onQueryFailure(DnsUpstreamRole.PRIMARY, 1L))
        assertEquals(DnsFallbackDecision.NONE, probe.onQueryFailure(DnsUpstreamRole.PRIMARY, 2L))
        assertEquals(DnsFallbackDecision.TRY_BACKUP, probe.onQueryFailure(DnsUpstreamRole.PRIMARY, 3L))
    }
}
