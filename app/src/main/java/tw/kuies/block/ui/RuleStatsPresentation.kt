package tw.kuies.block.ui

import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.filter.RuleHitResetReason
import tw.kuies.block.filter.RuleHitSourceCount
import tw.kuies.block.filter.RuleHitStatsData

/** Wording for list-level local rule-hit statistics. */
object RuleStatsPresentation {

    fun resetReasonLabel(reason: RuleHitResetReason): String = when (reason) {
        RuleHitResetReason.NONE -> ""
        RuleHitResetReason.FIRST_SNAPSHOT -> "首次開始累計"
        RuleHitResetReason.RULES_UPDATED -> "過濾清單內容已更新，統計重新累計"
        RuleHitResetReason.RULES_REMOVED -> "部分過濾清單已移除，統計重新累計"
        RuleHitResetReason.RULES_ADDED -> "已新增過濾清單，統計重新累計"
        RuleHitResetReason.MODE_SWITCHED -> "攔截強度或模式已切換，統計重新累計"
        RuleHitResetReason.SOURCE_CHANGED -> "過濾來源已變更，統計重新累計"
        RuleHitResetReason.RETENTION_EXPIRED -> "統計已超過 30 天保留期限，重新累計"
    }

    fun periodLine(reason: RuleHitResetReason, formattedStart: String): String = buildString {
        append("本期自 $formattedStart 起累計")
        val label = resetReasonLabel(reason)
        if (label.isNotEmpty()) append("（$label）")
    }

    fun totalBlocksText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.totalBlocks}"

    fun overlapBlocksText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.overlapBlocks}"

    fun localAllowText(data: RuleHitStatsData): String =
        if (!data.hasData) "尚無資料" else "${data.localAllowHits}"

    fun sourceHitLine(source: RuleHitSourceCount): String = when {
        source.attributed == 0 && source.coMatched == 0 -> "尚無命中"
        else -> "歸屬 ${source.attributed} 次 · 共同命中 ${source.coMatched} 次"
    }

    fun manualRulesLine(data: RuleHitStatsData): String =
        if (data.manualAttributedBlocks > 0) {
            "本機手動規則：${data.manualAttributedBlocks} 次（經歸因）"
        } else {
            "本機手動規則：0 次（目前版本不發布手動規則）"
        }

    fun noSourcesText(): String = "目前沒有可歸因的過濾清單；請先在設定選擇並下載清單。"

    fun attributionNote(): String =
        "同一個本機封鎖事件只計一次：重疊時歸屬於發布順序中第一個匹配的清單，" +
            "其他同時匹配的清單列為「共同命中」，不重複計入總封鎖。"

    fun scopeNote(): String =
        "只保存清單層級彙總與安全顯示名稱，不記錄查詢網域、個別規則命中或瀏覽紀錄。" +
            "上游 AdGuard Home 的封鎖與正常 NXDOMAIN 無法由本機區分，因此不列入本機命中統計。"

    fun activationNote(state: LocalFilterState, pauseRemainingMillis: Long?): String = when (state) {
        LocalFilterState.ACTIVE -> "本機規則目前生效中；以下只累計實際被本機規則處理的查詢。"
        LocalFilterState.PAUSED_PRIVATE_DNS ->
            "系統私人 DNS 為指定主機名稱：查詢可能不經過本機，本機命中不會增加；以下為先前可觀測期間的累計。"
        LocalFilterState.PAUSED_BY_USER -> buildString {
            append("本機過濾暫時暫停中")
            pauseRemainingMillis?.let { append("（剩餘 ${FilterPausePresentation.remainingText(it)}）") }
            append("；暫停期間不會計入本機命中。")
        }
        LocalFilterState.NO_RULES -> "目前沒有可用規則，不會有本機命中。"
    }

    fun disabledWhenNotRunning(): String = "防護未啟用：本機規則尚未處理任何查詢。"
}
