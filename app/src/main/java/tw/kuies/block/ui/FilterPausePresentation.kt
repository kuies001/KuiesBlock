package tw.kuies.block.ui

import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.filter.FilterPauseState

/** Why the bounded local-filter pause cannot run right now; [NONE] means it is available. */
enum class FilterPauseUnavailableReason {
    NONE,
    PROTECTION_INACTIVE,
    PRIVATE_DNS_STRICT,
    NO_RULES
}

/** Wording for the bounded "quick unblock" pause of local filtering. */
object FilterPausePresentation {

    const val DURATION_MINUTES = 5

    fun isPaused(state: FilterPauseState): Boolean = state is FilterPauseState.Paused

    fun remainingText(remainingMillis: Long): String {
        val totalSeconds = (remainingMillis.coerceAtLeast(0L) + 999L) / 1000L
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
    }

    fun pauseHeadline(): String = "本機過濾已暫時暫停"

    fun remainingLine(state: FilterPauseState): String = when (state) {
        is FilterPauseState.Paused -> pausedLine(state)
        FilterPauseState.Off -> ""
    }

    fun pausedLine(state: FilterPauseState): String =
        "已暫停 · 剩餘 ${remainingText((state as FilterPauseState.Paused).remainingMillis)}，到期自動恢復"

    /** One short line: what the control does and that it reverses itself. */
    fun idleBody(): String = "試試暫停本機過濾；${DURATION_MINUTES} 分鐘後自動恢復。"

    /** The scope stays one short line and never promises anything about the upstream resolver. */
    fun pausedScopeNote(): String = "僅本機規則；上游過濾不受影響。"

    fun idleScopeNote(): String = pausedScopeNote()

    fun unavailableNote(): String = "目前無本機規則可暫停"

    fun unavailableReasonText(reason: FilterPauseUnavailableReason): String = when (reason) {
        FilterPauseUnavailableReason.NONE -> ""
        FilterPauseUnavailableReason.PROTECTION_INACTIVE -> "請先啟用防護"
        FilterPauseUnavailableReason.PRIVATE_DNS_STRICT -> "私人 DNS 接管，無法暫停本機過濾"
        FilterPauseUnavailableReason.NO_RULES -> "目前無本機規則可暫停"
    }

    /**
     * The pause is offered only when it would really change the packet path. Strict Private DNS
     * bypasses the tunnel, no stored rules means nothing to pause, and a stopped service has no
     * local filtering at all — each keeps the same visible, disabled control with its own reason.
     */
    fun unavailableReason(
        protectionActive: Boolean,
        privateDnsMode: PrivateDnsMode,
        usableRuleCount: Int
    ): FilterPauseUnavailableReason = when {
        !protectionActive -> FilterPauseUnavailableReason.PROTECTION_INACTIVE
        privateDnsMode == PrivateDnsMode.HOSTNAME -> FilterPauseUnavailableReason.PRIVATE_DNS_STRICT
        usableRuleCount <= 0 -> FilterPauseUnavailableReason.NO_RULES
        else -> FilterPauseUnavailableReason.NONE
    }

    fun canPause(reason: FilterPauseUnavailableReason): Boolean =
        reason == FilterPauseUnavailableReason.NONE

    fun pauseActionLabel(): String = "暫停本機過濾 ${DURATION_MINUTES} 分鐘"

    fun resumeActionLabel(): String = "立即恢復"

    fun statusLine(state: FilterPauseState, canPause: Boolean): String = when {
        state is FilterPauseState.Paused -> "本機過濾已暫停，剩餘 ${remainingText(state.remainingMillis)}"
        canPause -> "需要時可暫時暫停本機過濾"
        else -> "本機過濾目前未生效"
    }
}
