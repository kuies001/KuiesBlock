package tw.kuies.block.vpn

/**
 * Bounded window for re-establishing a working DoH path after the network the tunnel was riding
 * on disappeared or a newly selected network could not be verified yet.
 *
 * While the window is active the service reports a reconnect state and does not count query
 * failures as upstream failures: a handover can take several seconds on a real device. The window
 * never extends, so a real outage still ends in the existing fail-open error once the budget is
 * spent. Pure and caller-clocked so the boundary is unit testable.
 */
class ReconnectWindow(val budgetMillis: Long = RECONNECT_BUDGET_MILLIS) {

    var startedAtMillis: Long? = null
        private set

    val isActive: Boolean get() = startedAtMillis != null

    /** Starts the window once and keeps the original deadline on repeated calls. */
    fun start(nowMillis: Long): Boolean {
        if (startedAtMillis != null) return false
        startedAtMillis = nowMillis
        return true
    }

    fun isExpired(nowMillis: Long): Boolean {
        val started = startedAtMillis ?: return false
        return nowMillis - started >= budgetMillis
    }

    fun remainingMillis(nowMillis: Long): Long {
        val started = startedAtMillis ?: return 0L
        return (started + budgetMillis - nowMillis).coerceAtLeast(0L)
    }

    fun clear() {
        startedAtMillis = null
    }

    companion object {
        /** Long enough for a Wi-Fi/5G handover and DoT validation, short enough to surface a real outage. */
        const val RECONNECT_BUDGET_MILLIS = 10_000L

        /** Interval between real DoH probes while reconnecting. */
        const val PROBE_RETRY_MILLIS = 500L
    }
}
