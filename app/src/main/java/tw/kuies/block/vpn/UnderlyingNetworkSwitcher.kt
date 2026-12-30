package tw.kuies.block.vpn

/** What the service should do after every known non-VPN network has been evaluated. */
enum class UnderlyingSwitchAction {
    /** No usable non-VPN network exists; keep waiting for events. */
    NO_CANDIDATE,

    /** Keep the network already declared. */
    KEEP_CURRENT,

    /** A higher-ranked candidate exists but is not validated yet; do not move to it. */
    HOLD_FOR_VALIDATION,

    /** A validated higher-ranked candidate appeared; wait until it stays stable. */
    HOLD_FOR_STABILITY,

    /** Declare and use [UnderlyingSwitchDecision.candidate] now. */
    APPLY
}

data class UnderlyingSwitchDecision(
    val candidate: UnderlyingCandidate?,
    val action: UnderlyingSwitchAction,
    val reason: UnderlyingNetworkReason,
    val pendingHandle: Long? = null,
    val pendingSinceMillis: Long? = null
)

/**
 * Decides when the tunnel may move to another underlying network.
 *
 * [UnderlyingNetworkPolicy] answers which network is best *right now*. That is not enough on a
 * real handover: Wi-Fi and cellular emit bursts of capability and link-property callbacks, and a
 * newly validated candidate can disappear or lose validation again within a few hundred
 * milliseconds. Moving `setUnderlyingNetworks` on every such callback makes the VPN's own private
 * DNS validation repeat during the handover, which is exactly the window where Android can report
 * that Private DNS is unreachable.
 *
 * This switcher adds the two missing rules:
 *  * Only a validated candidate may displace a network that is still usable. An unvalidated
 *    network is captured, but never declared as the upstream while the current one is alive.
 *  * A validated candidate that would displace a still-validated current network must remain the
 *    winner for [stabilityMillis]. A lost current network is different: failover is immediate,
 *    because continuing to declare a dead network is not safe.
 *
 * It is a pure class with a caller-supplied clock, so duplicate callbacks, flaps and stale events
 * are deterministic in unit tests.
 */
class UnderlyingNetworkSwitcher(
    val stabilityMillis: Long = DEFAULT_STABILITY_MILLIS
) {
    var applied: UnderlyingCandidate? = null
        private set

    private var pendingHandle: Long? = null
    private var pendingSinceMillis: Long? = null

    /** Candidates whose transport failed verification; they may not displace a live current. */
    private val blockedUntil = HashMap<Long, Long>()

    fun reset() {
        applied = null
        clearPending()
        blockedUntil.clear()
    }

    /** Records the network that is actually declared on the tunnel (or null when cleared). */
    fun onApplied(candidate: UnderlyingCandidate?) {
        applied = candidate
        clearPending()
        if (candidate != null) blockedUntil.remove(candidate.handle)
    }

    fun onAppliedCleared() {
        applied = null
        clearPending()
    }

    fun block(handle: Long, untilMillis: Long) {
        val existing = blockedUntil[handle] ?: Long.MIN_VALUE
        if (untilMillis > existing) blockedUntil[handle] = untilMillis
    }

    fun evaluate(
        candidates: List<UnderlyingCandidate>,
        nowMillis: Long,
        preferred: UnderlyingCandidate? = null
    ): UnderlyingSwitchDecision {
        blockedUntil.entries.removeAll { it.value <= nowMillis }
        if (candidates.isEmpty()) {
            clearPending()
            return UnderlyingSwitchDecision(
                candidate = null,
                action = UnderlyingSwitchAction.NO_CANDIDATE,
                reason = UnderlyingNetworkReason.NO_USABLE_NETWORK
            )
        }

        val current = applied
        val currentPresent = current?.let { c -> candidates.firstOrNull { it.handle == c.handle } }
        if (currentPresent == null) {
            // Nothing declared, or the declared network is no longer usable. Fail over at once:
            // keeping a dead declaration would break the upstream and the system's validation.
            clearPending()
            val decision = UnderlyingNetworkPolicy.decide(
                candidates = candidates,
                current = current,
                systemDefault = preferred
            )
            val selected = decision.candidate ?: return UnderlyingSwitchDecision(
                candidate = null,
                action = UnderlyingSwitchAction.NO_CANDIDATE,
                reason = UnderlyingNetworkReason.NO_USABLE_NETWORK
            )
            return UnderlyingSwitchDecision(selected, UnderlyingSwitchAction.APPLY, decision.reason)
        }

        val usable = candidates.filter {
            it.handle == currentPresent.handle || !isBlocked(it.handle, nowMillis)
        }
        val decision = UnderlyingNetworkPolicy.decide(
            candidates = usable,
            current = currentPresent,
            systemDefault = preferred
        )
        val best = decision.candidate ?: return UnderlyingSwitchDecision(
            candidate = currentPresent,
            action = UnderlyingSwitchAction.KEEP_CURRENT,
            reason = UnderlyingNetworkReason.NO_USABLE_NETWORK
        )
        if (best.handle == currentPresent.handle) {
            clearPending()
            return UnderlyingSwitchDecision(currentPresent, UnderlyingSwitchAction.KEEP_CURRENT, decision.reason)
        }
        if (!best.validated) {
            // A network that has not passed Android's validation is not a safe replacement while
            // the current one still works. Waiting here avoids declaring a dead/unvalidated
            // upstream just because its callback arrived last.
            clearPending()
            return UnderlyingSwitchDecision(
                candidate = currentPresent,
                action = UnderlyingSwitchAction.HOLD_FOR_VALIDATION,
                reason = decision.reason
            )
        }
        if (!currentPresent.validated) {
            // The current network lost validation; a validated replacement is immediately better.
            clearPending()
            return UnderlyingSwitchDecision(best, UnderlyingSwitchAction.APPLY, decision.reason)
        }
        if (pendingHandle == best.handle && pendingSinceMillis != null) {
            val since = pendingSinceMillis ?: nowMillis
            if (nowMillis - since >= stabilityMillis) {
                clearPending()
                return UnderlyingSwitchDecision(best, UnderlyingSwitchAction.APPLY, decision.reason)
            }
            return UnderlyingSwitchDecision(
                candidate = best,
                action = UnderlyingSwitchAction.HOLD_FOR_STABILITY,
                reason = decision.reason,
                pendingHandle = best.handle,
                pendingSinceMillis = since
            )
        }
        pendingHandle = best.handle
        pendingSinceMillis = nowMillis
        return UnderlyingSwitchDecision(
            candidate = best,
            action = UnderlyingSwitchAction.HOLD_FOR_STABILITY,
            reason = decision.reason,
            pendingHandle = best.handle,
            pendingSinceMillis = nowMillis
        )
    }

    private fun isBlocked(handle: Long, nowMillis: Long): Boolean =
        (blockedUntil[handle] ?: Long.MIN_VALUE) > nowMillis

    private fun clearPending() {
        pendingHandle = null
        pendingSinceMillis = null
    }

    companion object {
        /** Long enough to swallow a handover burst, short enough to feel like normal failover. */
        const val DEFAULT_STABILITY_MILLIS = 500L
    }
}
