package tw.kuies.block.ui

import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.EndpointDiagnostic
import tw.kuies.block.dns.NetworkDiagnostic
import tw.kuies.block.dns.NetworkKind
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.dns.RuleEffectDiagnostic
import tw.kuies.block.dns.TlsDiagnostic
import tw.kuies.block.doh.DohFailure

/** The optional self-diagnostic's wording and state mapping. */
object SelfDiagnosticPresentation {

    fun networkLabel(kind: NetworkKind): String = when (kind) {
        NetworkKind.LOCAL_LAN -> "Wi-Fi／區域網路"
        NetworkKind.CELLULAR -> "行動網路"
        NetworkKind.OTHER -> "其他網路"
        NetworkKind.NONE -> "無可用網路"
    }

    fun networkStateLabel(state: DiagnosticState): String = when (state) {
        DiagnosticState.OK -> "可用"
        DiagnosticState.DEGRADED -> "可用但尚未驗證"
        DiagnosticState.FAILED -> "不可用"
        else -> "未測"
    }

    fun networkDetail(diagnostic: NetworkDiagnostic): String = when (diagnostic.state) {
        DiagnosticState.OK -> "已找到可用的非 VPN 網路，且通過系統驗證。"
        DiagnosticState.DEGRADED -> "已找到網路，但尚未通過系統驗證，對外連線可能失敗。"
        DiagnosticState.FAILED -> "找不到可用的非 VPN 網路，無法測試端點；此結果不代表 DNS 設定損壞。"
        else -> "尚未取得網路狀態。"
    }

    fun endpointLabel(state: DiagnosticState): String = when (state) {
        DiagnosticState.NOT_TESTED -> "未測"
        DiagnosticState.OK -> "解析正常"
        DiagnosticState.DEGRADED -> "已連線但回應異常"
        DiagnosticState.FAILED -> "解析失敗"
        DiagnosticState.DISABLED -> "已關閉（未測試）"
        DiagnosticState.UNKNOWN -> "未能測試"
    }

    fun endpointDetail(item: EndpointDiagnostic): String = when (item.state) {
        DiagnosticState.OK -> buildString {
            append("以固定公開測試網域取得正常回應")
            item.rcode?.let { append("（${rcodeLabel(it)}）") }
            latencySuffix(item.latencyMillis)?.let { append("，$it") }
        }
        DiagnosticState.DEGRADED -> buildString {
            append("端點回應 ${rcodeLabel(item.rcode)}，請稍後再試或檢查上游服務")
            latencySuffix(item.latencyMillis)?.let { append("，$it") }
        }
        DiagnosticState.FAILED -> buildString {
            append(failureLabel(item.failure))
            latencySuffix(item.latencyMillis)?.let { append("，$it") }
        }
        DiagnosticState.DISABLED -> "DNS 自動備援已關閉，這次不測試備援端點。"
        DiagnosticState.UNKNOWN -> "未取得結果（無可用網路或端點設定無效）。"
        DiagnosticState.NOT_TESTED -> "尚未測試。"
    }

    private fun latencySuffix(latencyMillis: Long?): String? =
        latencyMillis?.takeIf { it >= 0L }?.let { "耗時 ${DnsHealthPresentation.formatMillis(it)}" }

    fun failureLabel(failure: DohFailure?): String = when (failure) {
        null -> "無法連線"
        DohFailure.PROTOCOL_NOT_DOH -> "傳輸協定不是 DoH"
        DohFailure.INVALID_ENDPOINT -> "端點設定無效"
        DohFailure.CONNECT_FAILED -> "無法連線（含名稱解析或連線被拒）"
        DohFailure.TLS_FAILED -> "TLS 憑證或交握驗證失敗"
        DohFailure.TIMEOUT -> "連線或回應逾時"
        DohFailure.HTTP_STATUS -> "伺服器回應非 200"
        DohFailure.CONTENT_TYPE -> "回應格式不是 DNS 訊息"
        DohFailure.EMPTY_BODY -> "回應為空"
        DohFailure.TOO_LARGE -> "回應過大"
        DohFailure.MALFORMED_RESPONSE -> "DNS 回應格式錯誤"
        DohFailure.TRANSACTION_ID_MISMATCH -> "DNS 交易編號不符"
        DohFailure.IO -> "網路讀寫失敗"
    }

    fun rcodeLabel(rcode: tw.kuies.block.dns.message.DnsRcode?): String = when (rcode) {
        null -> "未知"
        tw.kuies.block.dns.message.DnsRcode.NOERROR -> "NOERROR"
        tw.kuies.block.dns.message.DnsRcode.FORMERR -> "FORMERR"
        tw.kuies.block.dns.message.DnsRcode.SERVFAIL -> "SERVFAIL"
        tw.kuies.block.dns.message.DnsRcode.NXDOMAIN -> "NXDOMAIN（正常不存在）"
        tw.kuies.block.dns.message.DnsRcode.NOTIMP -> "NOTIMP"
        tw.kuies.block.dns.message.DnsRcode.REFUSED -> "REFUSED"
        tw.kuies.block.dns.message.DnsRcode.OTHER -> "其他錯誤碼"
    }

    fun tlsLabel(state: DiagnosticState): String = when (state) {
        DiagnosticState.OK -> "TLS 驗證正常"
        DiagnosticState.FAILED -> "TLS 驗證失敗"
        DiagnosticState.UNKNOWN -> "未能完成 TLS 驗證"
        DiagnosticState.NOT_TESTED -> "未測"
        DiagnosticState.DISABLED -> "未測試"
        DiagnosticState.DEGRADED -> "TLS 已完成但回應異常"
    }

    fun tlsDetail(tls: TlsDiagnostic): String = when (tls.state) {
        DiagnosticState.OK -> "至少一個已測端點完成憑證與主機名稱驗證的 HTTPS 連線；未略過憑證檢查。"
        DiagnosticState.FAILED -> "端點 TLS 憑證或交握驗證失敗；未略過憑證檢查。"
        DiagnosticState.UNKNOWN -> "端點尚未完成 TLS 連線，無法判定憑證狀態。"
        DiagnosticState.NOT_TESTED -> "尚未測試 TLS。"
        else -> "未知"
    }

    fun rulesLabel(state: tw.kuies.block.filter.LocalFilterState, ruleCount: Int): String = when (state) {
        tw.kuies.block.filter.LocalFilterState.ACTIVE -> "本機規則生效中（$ruleCount 條）"
        tw.kuies.block.filter.LocalFilterState.PAUSED_PRIVATE_DNS ->
            "本機規則未套用（私人 DNS 指定主機名稱）"
        tw.kuies.block.filter.LocalFilterState.PAUSED_BY_USER -> "本機規則已暫時暫停"
        tw.kuies.block.filter.LocalFilterState.NO_RULES -> "尚無可用本機規則"
    }

    fun rulesDetail(rules: RuleEffectDiagnostic): String = when (rules.state) {
        tw.kuies.block.filter.LocalFilterState.ACTIVE ->
            "目前已發布 ${rules.usableRuleCount} 條規則；這裡只確認設定狀態，不代表已對 Android 系統流量逐一驗證。"
        tw.kuies.block.filter.LocalFilterState.PAUSED_PRIVATE_DNS ->
            "系統私人 DNS 為指定主機名稱時，查詢可能由 Android 直接解析、不經過本機；本機規則無法確認生效，也無法得知系統流量。"
        tw.kuies.block.filter.LocalFilterState.PAUSED_BY_USER ->
            "目前處於暫時暫停期間，查詢直接送往上游；到期或按立即恢復後會回到原本規則。"
        tw.kuies.block.filter.LocalFilterState.NO_RULES ->
            "尚未下載或發布可用規則；請先更新過濾清單。"
    }

    fun limitationsNote(privateDnsMode: PrivateDnsMode): String = buildString {
        append("自我診斷只使用既有設定的主／備援端點與固定公開測試網域 example.com，")
        append("不會傳送你的查詢、不會變更 DNS 或私人 DNS 設定、不會重建 VPN 或改變備援狀態；")
        append("測試封包不列入查詢統計。結果僅代表 App 可觀測路徑，不等於 Android OS 的整體驗證。")
        if (privateDnsMode == PrivateDnsMode.HOSTNAME) {
            append("目前私人 DNS 為指定主機名稱：系統可能繞過本機解析，診斷無法驗證系統實際使用的路徑。")
        }
    }

    fun runningText(): String = "檢查中…（最多約 12 秒，可取消）"

    fun notRunText(): String = "尚未執行自我診斷。"
}
