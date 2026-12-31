package tw.kuies.block.ui

import java.util.Locale
import tw.kuies.block.data.DnsHealthSummary
import tw.kuies.block.data.DnsHourHealth
import tw.kuies.block.dns.PrivateDnsMode

/**
 * Wording for the DNS health summary and history.
 *
 * Honest-data rules enforced here:
 *  * A ratio or duration without a real sample is 「尚無資料」, never 0 % or 0 ms.
 *  * The success-rate denominator is stated beside the number: upstream DoH successes divided by
 *    upstream successes + failures. Local blocks, handover transients and test probes never enter
 *    that denominator.
 *  * History is described as "app-observable traffic only"; strict Private DNS may bypass the app
 *    and its traffic cannot be known here.
 */
object DnsHealthPresentation {

    fun successRateText(summary: DnsHealthSummary): String =
        summary.successRatePercent?.let { "$it%" } ?: "尚無資料"

    fun successRateDetail(summary: DnsHealthSummary): String =
        if (summary.hasUpstreamSamples) {
            "上游成功 ${summary.upstreamSuccess} 次／共 ${summary.upstreamSamples} 次"
        } else {
            "尚無上游取樣"
        }

    fun latencyText(summary: DnsHealthSummary): String =
        summary.averageLatencyMillis?.let(::formatMillis) ?: "尚無資料"

    fun latencyDetail(summary: DnsHealthSummary): String =
        if (summary.averageLatencyMillis != null) {
            "依 ${summary.upstreamSuccess + summary.upstreamFailure} 次上游往返計算"
        } else {
            "尚無上游取樣"
        }

    fun fallbackSwitchText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.fallbackSwitches} 次" else "尚無資料"

    fun localBlockText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.localBlock} 次" else "尚無資料"

    fun localAllowText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.localAllow} 次" else "尚無資料"

    fun queryText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.queries} 次" else "尚無資料"

    fun probeText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.probes} 次" else "尚無資料"

    fun nxdomainText(summary: DnsHealthSummary): String =
        if (summary.hasUpstreamSamples) "${summary.nxdomain} 次" else "尚無資料"

    fun transientText(summary: DnsHealthSummary): String =
        if (summary.hasData) "${summary.transientSwitchFailures} 次" else "尚無資料"

    fun hasAnyData(summary: DnsHealthSummary): Boolean = summary.hasData

    fun emptyHeadline(): String = "尚無資料"

    fun emptyBody(): String = "目前 24 小時內還沒有可顯示的 DNS 統計；開始使用防護後才會累計。"

    fun formatMillis(millis: Long): String = when {
        millis < 0L -> "尚無資料"
        millis < 1L -> "少於 1 毫秒"
        millis < 1_000L -> "$millis 毫秒"
        else -> String.format(Locale.US, "%.1f 秒", millis / 1000.0)
    }

    fun hourLabel(hour: DnsHourHealth): String = when (hour) {
        DnsHourHealth.NO_DATA -> "無資料"
        DnsHourHealth.NOT_MEASURED -> "未測上游（僅本機活動）"
        DnsHourHealth.OK -> "正常"
        DnsHourHealth.PARTIAL -> "部分失敗"
        DnsHourHealth.FAILED -> "上游失敗"
    }

    fun historyAriaLabel(hours: List<DnsHourHealth>): String {
        val ok = hours.count { it == DnsHourHealth.OK }
        val partial = hours.count { it == DnsHourHealth.PARTIAL }
        val failed = hours.count { it == DnsHourHealth.FAILED }
        val notMeasured = hours.count { it == DnsHourHealth.NOT_MEASURED }
        val noData = hours.count { it == DnsHourHealth.NO_DATA }
        return "最近 24 個小時桶（含目前小時）：正常 $ok 小時、部分失敗 $partial 小時、" +
            "上游失敗 $failed 小時、未測上游 $notMeasured 小時、無資料 $noData 小時"
    }

    fun denominatorNote(): String =
        "成功率 = 上游查詢成功 ÷（上游成功＋上游失敗）。正常 NXDOMAIN 視為成功；" +
            "本機規則攔截、暫時性切換失敗與測試探測不列入分母。"

    fun scopeNote(privateDnsMode: PrivateDnsMode): String = buildString {
        append("僅涵蓋 KuiesBlock 可觀測的查詢與上游往返；以每小時固定彙總，最多保留 24 個小時桶（含目前小時，約涵蓋最近 23–24 小時）。")
        if (privateDnsMode == PrivateDnsMode.HOSTNAME) {
            append("目前系統私人 DNS 為指定主機名稱：Android 可能直接解析而繞過本機，這些系統流量不會出現在統計中。")
        }
        append("本機只保存彙總數字，不記錄查詢網域、原始封包、IP、瀏覽歷史或識別資訊，也不會外送 telemetry。")
    }

    fun lastUpdatedText(summary: DnsHealthSummary, formattedClock: String): String =
        if (summary.generatedAtMillis <= 0L) "尚未更新" else "更新於 $formattedClock"

    /** One compact line of secondary counts; test probes stay separate from the query total. */
    fun detailLine(summary: DnsHealthSummary): String {
        if (!summary.hasData) return ""
        val parts = mutableListOf(
            "查詢 ${summary.queries}",
            "封鎖 ${summary.localBlock}",
            "放行 ${summary.localAllow}",
            "無此網域 " + if (summary.hasUpstreamSamples) "${summary.nxdomain}" else "—",
            "測試 ${summary.probes}"
        )
        if (summary.transientSwitchFailures > 0) {
            parts.add("暫時失敗 ${summary.transientSwitchFailures}")
        }
        return parts.joinToString(" · ")
    }
}
