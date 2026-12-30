package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.data.DnsHealthLedger
import tw.kuies.block.data.DnsHourHealth

class DnsHealthLedgerTest {

    private val hour = DnsHealthLedger.HOUR_MILLIS
    private val start = 400 * hour + 15 * 60_000L // middle of an hour, far from zero

    @Test
    fun anEmptyLedgerReportsNoDataInsteadOfZeroPercent() {
        val summary = DnsHealthLedger.EMPTY.summary(start)
        assertFalse(summary.hasData)
        assertNull(summary.successRatePercent)
        assertNull(summary.averageLatencyMillis)
        assertFalse(summary.hasUpstreamSamples)
        assertEquals(24, summary.hours.size)
        assertTrue(summary.hours.all { it == DnsHourHealth.NO_DATA })
    }

    @Test
    fun successRateUsesOnlyUpstreamExchangesAndCountsNxdomainAsSuccess() {
        var ledger = DnsHealthLedger.EMPTY
        ledger = ledger.recordQuery(start).recordQuery(start).recordQuery(start)
            .recordQuery(start).recordQuery(start).recordQuery(start)
        ledger = ledger.recordUpstreamSuccess(start, latencyMillis = 100, nxdomain = false)
        ledger = ledger.recordUpstreamSuccess(start, latencyMillis = 200, nxdomain = true)
        ledger = ledger.recordUpstreamSuccess(start, latencyMillis = 300, nxdomain = false)
        ledger = ledger.recordUpstreamFailure(start, latencyMillis = 400)
        ledger = ledger.recordLocalBlock(start)
        ledger = ledger.recordLocalAllow(start)
        ledger = ledger.recordTransientSwitchFailure(start)
        ledger = ledger.recordProbe(start)

        val summary = ledger.summary(start)
        // 3 successes / (3 + 1 upstream failures) = 75%. Local block, local allow, transient switch
        // failure and probes never enter the denominator.
        assertEquals(75, summary.successRatePercent)
        assertEquals(4, summary.upstreamSamples)
        assertEquals(3, summary.upstreamSuccess)
        assertEquals(1, summary.upstreamFailure)
        assertEquals(1, summary.nxdomain)
        assertEquals(1, summary.localBlock)
        assertEquals(1, summary.localAllow)
        assertEquals(1, summary.transientSwitchFailures)
        assertEquals(1, summary.probes)
        // Average latency across the four exchange samples: (100+200+300+400)/4 = 250.
        assertEquals(250L, summary.averageLatencyMillis)
        assertEquals(DnsHourHealth.PARTIAL, summary.hours.last())
    }

    @Test
    fun aFailureWithoutALatencySampleDoesNotDiluteTheAverage() {
        var ledger = DnsHealthLedger.EMPTY
        ledger = ledger.recordUpstreamSuccess(start, latencyMillis = 120, nxdomain = false)
        ledger = ledger.recordUpstreamFailure(start, latencyMillis = null)
        val summary = ledger.summary(start)
        assertEquals(120L, summary.averageLatencyMillis)
        assertEquals(50, summary.successRatePercent)
    }

    @Test
    fun anHourWithOnlyLocalActivityIsNotMeasuredUpstream() {
        val ledger = DnsHealthLedger.EMPTY.recordLocalBlock(start)
        val summary = ledger.summary(start)
        assertTrue(summary.hasData)
        assertNull(summary.successRatePercent)
        assertEquals(DnsHourHealth.NOT_MEASURED, summary.hours.last())
        assertEquals(0, summary.fallbackSwitches)
    }

    @Test
    fun onlyUpstreamFailureIsDrawnAsFailedAndMixedAsPartial() {
        val failed = DnsHealthLedger.EMPTY.recordUpstreamFailure(start, 10).summary(start)
        assertEquals(DnsHourHealth.FAILED, failed.hours.last())
        assertEquals(0, failed.successRatePercent)

        val mixed = DnsHealthLedger.EMPTY
            .recordUpstreamSuccess(start, 10, nxdomain = false)
            .recordUpstreamFailure(start, 10)
            .summary(start)
        assertEquals(DnsHourHealth.PARTIAL, mixed.hours.last())
    }

    @Test
    fun theWindowIsTheLast24FixedHourlyBuckets() {
        val baseHour = 1_000L
        var ledger = DnsHealthLedger.EMPTY
        for (offset in 0 until 25) {
            val time = (baseHour + offset) * hour + 5_000L
            ledger = ledger.recordUpstreamSuccess(time, 50, nxdomain = false)
        }
        // 25 buckets written, the oldest one (24 hours before the newest) is outside the window.
        assertEquals(24, ledger.buckets.size)
        val newest = (baseHour + 24) * hour + 10_000L
        val summary = ledger.summary(newest)
        assertEquals(24, summary.upstreamSuccess)
        assertEquals(24, summary.hours.count { it == DnsHourHealth.OK })
        assertNull(ledger.buckets.firstOrNull { it.epochHour == baseHour })
        assertEquals(baseHour + 1, ledger.buckets.first().epochHour)
    }

    @Test
    fun aBackwardClockJumpReplacesOnlyItsRingSlotAndNeverWipesHistory() {
        var ledger = DnsHealthLedger.EMPTY
        for (offset in 0 until 24) {
            ledger = ledger.recordUpstreamSuccess((500L + offset) * hour, 20, nxdomain = false)
        }
        assertEquals(24, ledger.buckets.size)
        // Jump back to an hour that maps to an existing ring slot: 524 shares slot 20 with 500.
        val collided = 524L
        ledger = ledger.recordLocalBlock(collided * hour + 1_000L)
        // Only the one collided slot was replaced; the other 23 recent buckets survive.
        assertEquals(24, ledger.buckets.size)
        assertEquals(23, ledger.buckets.count { it.upstreamSuccess == 1 })
        assertEquals(1, ledger.buckets.count { it.localBlock == 1 })
        val summary = ledger.summary(524L * hour + 10_000L)
        assertEquals(23, summary.upstreamSuccess)
        assertEquals(1, summary.localBlock)
    }

    @Test
    fun fallbackSwitchesAreCounted() {
        val ledger = DnsHealthLedger.EMPTY
            .recordFallbackSwitch(start)
            .recordFallbackSwitch(start + 1_000L)
        val summary = ledger.summary(start)
        assertEquals(2, summary.fallbackSwitches)
        // No upstream exchange happened in this hour, so it is honestly NOT_MEASURED.
        assertEquals(DnsHourHealth.NOT_MEASURED, summary.hours.last())
    }

    @Test
    fun encodeAndDecodeRoundTripKeepsEveryAggregate() {
        var ledger = DnsHealthLedger.EMPTY
        ledger = ledger.recordQuery(start)
        ledger = ledger.recordUpstreamSuccess(start, 321, nxdomain = true)
        ledger = ledger.recordUpstreamFailure(start, 654)
        ledger = ledger.recordLocalBlock(start)
        ledger = ledger.recordLocalAllow(start)
        ledger = ledger.recordTransientSwitchFailure(start)
        ledger = ledger.recordProbe(start)
        ledger = ledger.recordFallbackSwitch(start)

        val decoded = DnsHealthLedger.decode(ledger.encode())
        assertEquals(ledger.buckets, decoded.buckets)
        assertEquals(ledger.summary(start), decoded.summary(start))
    }

    @Test
    fun decodeRejectsCorruptOrOversizedDataWithoutCrashing() {
        assertEquals(0, DnsHealthLedger.decode(null).buckets.size)
        assertEquals(0, DnsHealthLedger.decode("").buckets.size)
        assertEquals(0, DnsHealthLedger.decode("not-a-ledger").buckets.size)
        assertEquals(0, DnsHealthLedger.decode("1,2,3").buckets.size)
        assertEquals(0, DnsHealthLedger.decode("x".repeat(9_000)).buckets.size)
        // Negative counters are rejected rather than stored.
        assertEquals(0, DnsHealthLedger.decode("10,1,1,1,0,-5,0,0,0,0,0,0").buckets.size)
    }

    @Test
    fun encodedLedgerContainsOnlyNumbers() {
        val encoded = DnsHealthLedger.EMPTY
            .recordUpstreamSuccess(start, 10, nxdomain = false)
            .encode()
        assertNotNull(encoded)
        assertTrue(encoded.isNotEmpty())
        // Comma, digits and the record separator only.
        assertTrue(encoded.all { it.isDigit() || it == ',' || it == ';' || it == '-' })
        assertFalse(encoded.contains("example"))
    }
}
