package tw.kuies.block.data

import kotlin.math.roundToInt

/**
 * Fixed-width hourly bucket of DNS health aggregates.
 *
 * Privacy: only counters live here. No domain, no address, no query content and no identifier is
 * ever passed to or stored by this type. The bucket is a UTC epoch hour, so local midnight, daylight
 * saving and time-zone changes can never split or merge a bucket incorrectly; the UI turns the
 * epoch hour into a local label only when it draws it.
 */
data class DnsHealthBucket(
    val epochHour: Long,
    val queries: Int = 0,
    val upstreamSuccess: Int = 0,
    val upstreamFailure: Int = 0,
    /** Subset of [upstreamSuccess]: a valid NXDOMAIN answer, not a failure. */
    val nxdomain: Int = 0,
    /** Local rules answered without contacting upstream; never an upstream fault. */
    val localBlock: Int = 0,
    /** Local allow rule matched; the query still went upstream. */
    val localAllow: Int = 0,
    /** Handover-window or stale-transport failures excluded from the upstream denominator. */
    val transientSwitchFailures: Int = 0,
    /** Startup, switch, fallback and self-diagnostic probes; never user queries. */
    val probes: Int = 0,
    /** Real PRIMARY<->BACKUP transitions in this hour. */
    val fallbackSwitches: Int = 0,
    val latencySumMillis: Long = 0L,
    val latencySamples: Int = 0
) {
    val isEmpty: Boolean
        get() = queries == 0 && upstreamSuccess == 0 && upstreamFailure == 0 &&
            localBlock == 0 && localAllow == 0 && transientSwitchFailures == 0 &&
            probes == 0 && fallbackSwitches == 0 && latencySamples == 0
}

/** How the app may describe one hour of history. A missing hour is never drawn as healthy. */
enum class DnsHourHealth { NO_DATA, NOT_MEASURED, OK, PARTIAL, FAILED }

/**
 * Read model of the last 24 fixed hourly buckets (oldest to newest), computed from the ledger.
 *
 * Every ratio carries its own denominator: when there is no upstream sample,
 * [successRatePercent] and [averageLatencyMillis] are null so the UI can say 「尚無資料」 instead of
 * inventing 0 %.
 */
data class DnsHealthSummary(
    val generatedAtMillis: Long,
    val hasData: Boolean,
    val queries: Int,
    val upstreamSuccess: Int,
    val upstreamFailure: Int,
    val nxdomain: Int,
    val localBlock: Int,
    val localAllow: Int,
    val transientSwitchFailures: Int,
    val probes: Int,
    val fallbackSwitches: Int,
    val averageLatencyMillis: Long?,
    val successRatePercent: Int?,
    val hours: List<DnsHourHealth>
) {
    val upstreamSamples: Int get() = upstreamSuccess + upstreamFailure
    val hasUpstreamSamples: Boolean get() = upstreamSamples > 0
    val coveredHours: Int get() = hours.count { it != DnsHourHealth.NO_DATA }

    companion object {
        fun empty(nowMillis: Long): DnsHealthSummary = DnsHealthSummary(
            generatedAtMillis = nowMillis,
            hasData = false,
            queries = 0,
            upstreamSuccess = 0,
            upstreamFailure = 0,
            nxdomain = 0,
            localBlock = 0,
            localAllow = 0,
            transientSwitchFailures = 0,
            probes = 0,
            fallbackSwitches = 0,
            averageLatencyMillis = null,
            successRatePercent = null,
            hours = List(DnsHealthLedger.HOURS_IN_WINDOW) { DnsHourHealth.NO_DATA }
        )
    }
}

/**
 * Bounded, immutable ledger of at most 24 hourly buckets.
 *
 * A ring indexed by `epochHour mod 24` is used on purpose: a wall-clock jump backwards or forwards
 * can replace at most the slot it lands on, never wipe the other 23 slots, and every bucket stays
 * tied to the hour it actually describes. The window shown to the user is always the 24 hourly
 * slots ending at the current epoch hour, so stale buckets outside the window are excluded rather
 * than mislabelled as "today".
 */
class DnsHealthLedger(val buckets: List<DnsHealthBucket> = emptyList()) {

    fun recordQuery(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(queries = increment(it.queries)) }

    fun recordUpstreamSuccess(
        nowMillis: Long,
        latencyMillis: Long,
        nxdomain: Boolean
    ): DnsHealthLedger = mutate(nowMillis) { bucket ->
        bucket.copy(
            upstreamSuccess = increment(bucket.upstreamSuccess),
            nxdomain = if (nxdomain) increment(bucket.nxdomain) else bucket.nxdomain,
            latencySumMillis = addLatency(bucket.latencySumMillis, latencyMillis),
            latencySamples = increment(bucket.latencySamples)
        )
    }

    fun recordUpstreamFailure(nowMillis: Long, latencyMillis: Long?): DnsHealthLedger =
        mutate(nowMillis) { bucket ->
            val hasLatency = latencyMillis != null && latencyMillis >= 0L
            bucket.copy(
                upstreamFailure = increment(bucket.upstreamFailure),
                latencySumMillis = if (hasLatency) {
                    addLatency(bucket.latencySumMillis, latencyMillis!!)
                } else {
                    bucket.latencySumMillis
                },
                latencySamples = if (hasLatency) {
                    increment(bucket.latencySamples)
                } else {
                    bucket.latencySamples
                }
            )
        }

    fun recordLocalBlock(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(localBlock = increment(it.localBlock)) }

    fun recordLocalAllow(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(localAllow = increment(it.localAllow)) }

    fun recordTransientSwitchFailure(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(transientSwitchFailures = increment(it.transientSwitchFailures)) }

    fun recordProbe(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(probes = increment(it.probes)) }

    fun recordFallbackSwitch(nowMillis: Long): DnsHealthLedger =
        mutate(nowMillis) { it.copy(fallbackSwitches = increment(it.fallbackSwitches)) }

    fun summary(nowMillis: Long): DnsHealthSummary {
        val currentHour = Math.floorDiv(nowMillis, HOUR_MILLIS)
        val startHour = currentHour - (HOURS_IN_WINDOW - 1)
        val byHour = buckets.associateBy { it.epochHour }
        val inWindow = byHour.values.filter { it.epochHour in startHour..currentHour }

        var queries = 0
        var success = 0
        var failure = 0
        var nxdomain = 0
        var localBlock = 0
        var localAllow = 0
        var transient = 0
        var probes = 0
        var switches = 0
        var latencySum = 0L
        var latencySamples = 0
        for (bucket in inWindow) {
            queries += bucket.queries
            success += bucket.upstreamSuccess
            failure += bucket.upstreamFailure
            nxdomain += bucket.nxdomain
            localBlock += bucket.localBlock
            localAllow += bucket.localAllow
            transient += bucket.transientSwitchFailures
            probes += bucket.probes
            switches += bucket.fallbackSwitches
            latencySum += bucket.latencySumMillis
            latencySamples += bucket.latencySamples
        }
        val samples = success + failure
        val hours = (0 until HOURS_IN_WINDOW).map { offset ->
            val bucket = byHour[startHour + offset]
            when {
                bucket == null || bucket.isEmpty -> DnsHourHealth.NO_DATA
                bucket.upstreamSuccess + bucket.upstreamFailure == 0 -> DnsHourHealth.NOT_MEASURED
                bucket.upstreamFailure == 0 && bucket.upstreamSuccess > 0 -> DnsHourHealth.OK
                bucket.upstreamSuccess > 0 -> DnsHourHealth.PARTIAL
                else -> DnsHourHealth.FAILED
            }
        }
        return DnsHealthSummary(
            generatedAtMillis = nowMillis,
            hasData = inWindow.any { !it.isEmpty },
            queries = queries,
            upstreamSuccess = success,
            upstreamFailure = failure,
            nxdomain = nxdomain,
            localBlock = localBlock,
            localAllow = localAllow,
            transientSwitchFailures = transient,
            probes = probes,
            fallbackSwitches = switches,
            averageLatencyMillis = if (latencySamples > 0) {
                (latencySum.toDouble() / latencySamples).roundToInt().toLong()
            } else {
                null
            },
            successRatePercent = if (samples > 0) {
                ((success.toDouble() * 100.0) / samples).roundToInt()
            } else {
                null
            },
            hours = hours
        )
    }

    /** Compact, bounded text encoding; never contains anything but the numbers above. */
    fun encode(): String = buckets.joinToString(SEPARATOR) { b ->
        listOf(
            b.epochHour, b.queries, b.upstreamSuccess, b.upstreamFailure, b.nxdomain,
            b.localBlock, b.localAllow, b.transientSwitchFailures, b.probes, b.fallbackSwitches,
            b.latencySumMillis, b.latencySamples
        ).joinToString(",")
    }

    private fun mutate(nowMillis: Long, transform: (DnsHealthBucket) -> DnsHealthBucket): DnsHealthLedger {
        val epochHour = Math.floorDiv(nowMillis, HOUR_MILLIS)
        val current = buckets.firstOrNull { it.epochHour == epochHour } ?: DnsHealthBucket(epochHour)
        val updated = transform(current)
        val slots = LinkedHashMap<Long, DnsHealthBucket>()
        for (bucket in buckets) slots[slotOf(bucket.epochHour)] = bucket
        slots[slotOf(epochHour)] = updated
        return DnsHealthLedger(slots.values.sortedBy { it.epochHour })
    }

    private fun addLatency(sum: Long, latencyMillis: Long): Long {
        if (latencyMillis < 0L) return sum
        val next = sum + latencyMillis
        return if (next < 0L) Long.MAX_VALUE else next
    }

    companion object {
        const val HOUR_MILLIS = 3_600_000L
        const val HOURS_IN_WINDOW = 24
        private const val SEPARATOR = ";"
        private const val MAX_ENCODED_LENGTH = 8_192

        val EMPTY = DnsHealthLedger()

        fun decode(encoded: String?): DnsHealthLedger {
            if (encoded.isNullOrBlank() || encoded.length > MAX_ENCODED_LENGTH) return EMPTY
            val parsed = ArrayList<DnsHealthBucket>()
            for (line in encoded.split(SEPARATOR)) {
                if (line.isBlank()) continue
                val fields = line.split(",")
                if (fields.size != 12) continue
                val values = fields.map { it.trim().toLongOrNull() ?: return@map null }
                if (values.any { it == null }) continue
                val v = values.map { it!! }
                if (v[1] < 0 || v[2] < 0 || v[3] < 0 || v[4] < 0 || v[5] < 0 || v[6] < 0 ||
                    v[7] < 0 || v[8] < 0 || v[9] < 0 || v[10] < 0 || v[11] < 0
                ) continue
                parsed += DnsHealthBucket(
                    epochHour = v[0],
                    queries = cap(v[1]),
                    upstreamSuccess = cap(v[2]),
                    upstreamFailure = cap(v[3]),
                    nxdomain = cap(v[4]),
                    localBlock = cap(v[5]),
                    localAllow = cap(v[6]),
                    transientSwitchFailures = cap(v[7]),
                    probes = cap(v[8]),
                    fallbackSwitches = cap(v[9]),
                    latencySumMillis = v[10],
                    latencySamples = cap(v[11])
                )
            }
            // Re-apply the ring bound so a hand-edited or stale file cannot grow the ledger.
            var ledger = EMPTY
            for (bucket in parsed.take(HOURS_IN_WINDOW * 2)) {
                ledger = ledger.mutate(bucket.epochHour * HOUR_MILLIS) { _ -> bucket }
            }
            return ledger
        }

        private fun slotOf(epochHour: Long): Long = Math.floorMod(epochHour, HOURS_IN_WINDOW.toLong())

        private fun increment(value: Int): Int = if (value == Int.MAX_VALUE) value else value + 1

        private fun cap(value: Long): Int = value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }
}
