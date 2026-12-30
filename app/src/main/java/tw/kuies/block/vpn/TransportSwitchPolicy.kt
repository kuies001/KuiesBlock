package tw.kuies.block.vpn

/** Pure decisions for the staged transport swap that follows a network change. */
object TransportSwitchPolicy {

    /** How long a new transport is given to prove itself before it is treated as failed. */
    const val VERIFY_TIMEOUT_MILLIS = 3_500L

    /** How long query failures after a switch are treated as handover transients. */
    const val FAILURE_GRACE_MILLIS = 4_000L

    /** A candidate whose proof failed is not retried as a "better" network for this long. */
    const val RETRY_BACKOFF_MILLIS = 10_000L

    /** Delay before re-running a probe whose result belonged to a replaced transport. */
    const val STALE_PROBE_RETRY_MILLIS = 250L

    enum class VerifyOutcome {
        ACCEPT_NEW,
        ROLLBACK_TO_PREVIOUS,
        KEEP_NEW_CLOSE_PREVIOUS,
        IGNORE_STALE
    }

    /**
     * Decides what to do with a verification result.
     *
     * A result is only valid when it belongs to the still-pending swap and to the transport
     * generation that is still current. Anything else is a late callback from a replaced
     * transport and must not touch the running tunnel.
     */
    fun verifyOutcome(
        resultGeneration: Long,
        pendingGeneration: Long?,
        expectedGeneration: Long,
        success: Boolean,
        previousUsable: Boolean
    ): VerifyOutcome {
        if (pendingGeneration == null ||
            resultGeneration != pendingGeneration ||
            resultGeneration != expectedGeneration
        ) {
            return VerifyOutcome.IGNORE_STALE
        }
        return when {
            success -> VerifyOutcome.ACCEPT_NEW
            previousUsable -> VerifyOutcome.ROLLBACK_TO_PREVIOUS
            else -> VerifyOutcome.KEEP_NEW_CLOSE_PREVIOUS
        }
    }
}

/**
 * Bounded window after a network switch in which a failing query is treated as a handover
 * transient instead of an upstream failure. Once it expires the normal fallback and fail-open
 * thresholds apply again, so a real outage is never hidden indefinitely.
 */
class SwitchFailureGrace(
    private val graceMillis: Long = TransportSwitchPolicy.FAILURE_GRACE_MILLIS
) {
    @Volatile
    private var untilMillis: Long = 0L

    @Synchronized
    fun open(nowMillis: Long) {
        val candidate = nowMillis + graceMillis
        if (candidate > untilMillis) untilMillis = candidate
    }

    @Synchronized
    fun close() {
        untilMillis = 0L
    }

    /** True when failures should be counted by the fallback state machine. */
    fun allowsFailureCounting(nowMillis: Long): Boolean = nowMillis >= untilMillis
}
