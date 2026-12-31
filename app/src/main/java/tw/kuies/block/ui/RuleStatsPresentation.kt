package tw.kuies.block.ui

import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.filter.RuleHitResetReason
import tw.kuies.block.filter.RuleHitSourceCount
import tw.kuies.block.filter.RuleHitStatsData

/** Wording for list-level local rule-hit statistics. */
object RuleStatsPresentation {

    fun resetReasonLabel(reason: RuleHitResetReason): String = when (reason) {
        RuleHitResetReason.NONE -> ""
        RuleHitResetReason.FIRST_SNAPSHOT -> "首次累計"
        RuleHitResetReason.RULES_UPDATED -> "清單已更新，重新累計"
        RuleHitResetReason.RULES_REMOVED -> "清單已移除，重新累計"
        RuleHitResetReason.RULES_ADDED -> "清單已新增，重新累計"
        RuleHitResetReason.MODE_SWITCHED -> "模式已切換，重新累計"
        RuleHitResetReason.SOURCE_CHANGED -> "來源已變更，重新累計"
        RuleHitResetReason.RETENTION_EXPIRED -> "超過 30 天，重新累計"
    }

    fun periodLine(reason: RuleHitResetReason, formattedStart: String): String = buildString {
        append("本期自 $formattedStart 起")
        val label = resetReasonLabel(reason)
        if (label.isNotEmpty()) append(" · $label")
    }

    fun totalBlocksText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.totalBlocks}"

    fun overlapBlocksText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.overlapBlocks}"

    fun localAllowText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.localAllowHits}"

    /** Compact per-list line; a real zero is shown as a dash instead of an invented count. */
    fun sourceHitLine(source: RuleHitSourceCount): String = when {
        source.attributed == 0 && source.coMatched == 0 -> "—"
        source.attributed > 0 && source.coMatched == 0 -> "命中 ${source.attributed}"
        source.attributed == 0 -> "共同 ${source.coMatched}"
        else -> "命中 ${source.attributed} · 共同 ${source.coMatched}"
    }

    /** Empty unless a real manual-rule hit exists, so the block can be omitted entirely. */
    fun manualRulesLine(data: RuleHitStatsData): String =
        if (data.manualAttributedBlocks > 0) "命中 ${data.manualAttributedBlocks}" else ""

    fun noSourcesText(): String = "尚未選擇過濾清單"

    fun attributionNote(): String =
        "同一個本機封鎖事件只計一次：重疊時歸屬於發布順序第一個匹配的清單，" +
            "其餘列為共同命中，不重複計入總封鎖。"

    fun scopeNote(): String =
        "只保存清單層級彙總與安全顯示名稱，不記錄查詢網域或瀏覽紀錄；" +
            "上游 AdGuard Home 的封鎖與正常 NXDOMAIN 無法由本機區分，因此不計入。"

    /** One short sentence for the status strip. */
    fun activationNote(state: LocalFilterState, pauseRemainingMillis: Long?): String = when (state) {
        LocalFilterState.ACTIVE -> "本機過濾運行中"
        LocalFilterState.PAUSED_PRIVATE_DNS -> "私人 DNS 可能繞過本機"
        LocalFilterState.PAUSED_BY_USER -> buildString {
            append("已暫停")
            pauseRemainingMillis?.let { append(" · 剩餘 ${FilterPausePresentation.remainingText(it)}") }
        }
        LocalFilterState.NO_RULES -> "尚無可用規則"
    }

    fun disabledWhenNotRunning(): String = "防護未啟用"

    fun statusLine(
        protectionActive: Boolean,
        state: LocalFilterState,
        pauseRemainingMillis: Long?
    ): String = if (!protectionActive) disabledWhenNotRunning() else activationNote(state, pauseRemainingMillis)
}
