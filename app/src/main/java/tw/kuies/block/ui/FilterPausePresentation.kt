package tw.kuies.block.ui

import tw.kuies.block.filter.FilterPauseState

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
        is FilterPauseState.Paused -> "剩餘 ${remainingText(state.remainingMillis)}，到期後會自動恢復原本強度與所有規則。"
        FilterPauseState.Off -> ""
    }

    fun idleBody(): String =
        "遇到誤擋時，可暫時暫停 KuiesBlock 本機過濾 ${DURATION_MINUTES} 分鐘；到期會自動恢復原本強度與所有規則。"

    fun pausedScopeNote(): String =
        "暫停範圍只有 KuiesBlock 的本機過濾規則：VPN 仍運作，查詢仍走原本的加密上游；" +
            "上游 AdGuard Home 過濾與系統私人 DNS（含 strict 模式）不受此控制，網站是否可用仍取決於它們。"

    fun idleScopeNote(): String =
        "只暫停本機過濾，不會停用 VPN 或私人 DNS；上游 AdGuard Home 過濾仍會生效。"

    fun unavailableNote(): String = "目前沒有生效中的本機規則可暫停。"

    fun pauseActionLabel(): String = "暫停本機過濾 ${DURATION_MINUTES} 分鐘"

    fun resumeActionLabel(): String = "立即恢復"

    fun statusLine(state: FilterPauseState, canPause: Boolean): String = when {
        state is FilterPauseState.Paused -> "本機過濾已暫停，剩餘 ${remainingText(state.remainingMillis)}"
        canPause -> "需要時可暫時暫停本機過濾"
        else -> "本機過濾目前未生效"
    }
}
