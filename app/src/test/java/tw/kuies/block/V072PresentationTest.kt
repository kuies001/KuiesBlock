package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.data.DnsHealthSummary
import tw.kuies.block.data.DnsHourHealth
import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.EndpointDiagnostic
import tw.kuies.block.dns.NetworkDiagnostic
import tw.kuies.block.dns.NetworkKind
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.dns.RuleEffectDiagnostic
import tw.kuies.block.dns.SelfDiagnosticReport
import tw.kuies.block.dns.TlsDiagnostic
import tw.kuies.block.doh.DohFailure
import tw.kuies.block.filter.FilterPauseState
import tw.kuies.block.filter.FilterPauseController
import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.filter.RuleHitResetReason
import tw.kuies.block.filter.RuleHitSourceCount
import tw.kuies.block.filter.RuleHitStatsData
import tw.kuies.block.ui.DnsHealthPresentation
import tw.kuies.block.ui.FilterPausePresentation
import tw.kuies.block.ui.FilterPauseUnavailableReason
import tw.kuies.block.ui.RuleStatsPresentation
import tw.kuies.block.ui.SelfDiagnosticPresentation

class V072PresentationTest {

    private fun summary(
        hasData: Boolean = true,
        success: Int = 3,
        failure: Int = 1,
        latency: Long? = 250L,
        switches: Int = 0,
        localBlock: Int = 2,
        probes: Int = 1,
        rate: Int? = 75
    ) = DnsHealthSummary(
        generatedAtMillis = 1L,
        hasData = hasData,
        queries = 10,
        upstreamSuccess = success,
        upstreamFailure = failure,
        nxdomain = 1,
        localBlock = localBlock,
        localAllow = 0,
        transientSwitchFailures = 0,
        probes = probes,
        fallbackSwitches = switches,
        averageLatencyMillis = latency,
        successRatePercent = rate,
        hours = List(24) { DnsHourHealth.NO_DATA }
    )

    @Test
    fun noSampleIsAlwaysNoDataInsteadOfZero() {
        val empty = DnsHealthSummary.empty(0L)
        assertEquals("尚無資料", DnsHealthPresentation.successRateText(empty))
        assertEquals("尚無資料", DnsHealthPresentation.latencyText(empty))
        assertEquals("尚無資料", DnsHealthPresentation.fallbackSwitchText(empty))
        assertEquals("尚無資料", DnsHealthPresentation.localBlockText(empty))
        assertEquals("尚無資料", DnsHealthPresentation.queryText(empty))
        assertEquals("尚無資料", DnsHealthPresentation.probeText(empty))
        assertFalse(DnsHealthPresentation.hasAnyData(empty))
    }

    @Test
    fun aRealZeroSwitchCountWithDataIsShownAsZeroNotAsMissing() {
        val data = summary(switches = 0)
        assertEquals("0 次", DnsHealthPresentation.fallbackSwitchText(data))
        assertEquals("75%", DnsHealthPresentation.successRateText(data))
        assertEquals("上游成功 3 次／共 4 次", DnsHealthPresentation.successRateDetail(data))
        assertTrue(DnsHealthPresentation.latencyText(data).contains("250 毫秒"))
    }

    @Test
    fun theDenominatorNoteStatesWhatIsExcluded() {
        val note = DnsHealthPresentation.denominatorNote()
        assertTrue(note.contains("上游成功＋上游失敗"))
        assertTrue(note.contains("NXDOMAIN"))
        assertTrue(note.contains("本機規則攔截"))
        assertTrue(note.contains("暫時性切換失敗"))
        assertTrue(note.contains("測試探測"))
    }

    @Test
    fun scopeNoteAlwaysStatesLocalAggregatesAndAddsStrictPrivateDnsLimit() {
        val off = DnsHealthPresentation.scopeNote(PrivateDnsMode.OFF)
        assertTrue(off.contains("24 個小時桶"))
        assertTrue(off.contains("23–24 小時"))
        assertTrue(off.contains("不記錄查詢網域"))
        assertTrue(off.contains("不會外送 telemetry"))
        assertFalse(off.contains("指定主機名稱"))

        val strict = DnsHealthPresentation.scopeNote(PrivateDnsMode.HOSTNAME)
        assertTrue(strict.contains("指定主機名稱"))
        assertTrue(strict.contains("繞過本機"))
        assertTrue(strict.contains("系統流量不會出現在統計中"))
    }

    @Test
    fun hourStatesHaveDistinctWordingAndAccessibleSummary() {
        assertEquals("無資料", DnsHealthPresentation.hourLabel(DnsHourHealth.NO_DATA))
        assertEquals("正常", DnsHealthPresentation.hourLabel(DnsHourHealth.OK))
        assertEquals("部分失敗", DnsHealthPresentation.hourLabel(DnsHourHealth.PARTIAL))
        assertEquals("上游失敗", DnsHealthPresentation.hourLabel(DnsHourHealth.FAILED))
        assertEquals("未測上游（僅本機活動）", DnsHealthPresentation.hourLabel(DnsHourHealth.NOT_MEASURED))
        val aria = DnsHealthPresentation.historyAriaLabel(
            List(24) { if (it < 2) DnsHourHealth.OK else DnsHourHealth.NO_DATA }
        )
        assertTrue(aria.contains("正常 2 小時"))
        assertTrue(aria.contains("無資料 22 小時"))
    }

    @Test
    fun durationFormattingIsHonest() {
        assertEquals("尚無資料", DnsHealthPresentation.formatMillis(-1))
        assertEquals("少於 1 毫秒", DnsHealthPresentation.formatMillis(0))
        assertEquals("250 毫秒", DnsHealthPresentation.formatMillis(250))
        assertEquals("1.5 秒", DnsHealthPresentation.formatMillis(1500))
    }

    @Test
    fun pauseCountdownAndScopeCopyAreExplicit() {
        assertEquals("5:00", FilterPausePresentation.remainingText(300_000L))
        assertEquals("4:59", FilterPausePresentation.remainingText(299_000L))
        assertEquals("0:01", FilterPausePresentation.remainingText(1L))
        assertEquals("0:00", FilterPausePresentation.remainingText(0L))
        assertTrue(FilterPausePresentation.idleBody().contains("5 分鐘"))
        assertTrue(FilterPausePresentation.idleBody().contains("自動恢復"))
        assertFalse(FilterPausePresentation.idleBody().contains("所有規則"))
        val scope = FilterPausePresentation.pausedScopeNote()
        assertEquals("僅本機規則；上游過濾不受影響。", scope)
        assertEquals(scope, FilterPausePresentation.idleScopeNote())
        val paused = FilterPauseState.Paused(59_000L)
        assertTrue(FilterPausePresentation.pauseActionLabel().contains("5 分鐘"))
        assertTrue(FilterPausePresentation.statusLine(paused, canPause = true).contains("0:59"))
        assertTrue(FilterPausePresentation.statusLine(FilterPauseState.Off, canPause = false)
            .contains("未生效"))
        assertEquals("目前無本機規則可暫停", FilterPausePresentation.unavailableNote())
        assertEquals("請先啟用防護", FilterPausePresentation.unavailableReasonText(
            FilterPauseUnavailableReason.PROTECTION_INACTIVE
        ))
        assertEquals("私人 DNS 接管，無法暫停本機過濾", FilterPausePresentation.unavailableReasonText(
            FilterPauseUnavailableReason.PRIVATE_DNS_STRICT
        ))
        assertEquals("目前無本機規則可暫停", FilterPausePresentation.unavailableReasonText(
            FilterPauseUnavailableReason.NO_RULES
        ))
    }

    @Test
    fun pauseAvailabilityDistinguishesStrictNoRulesAndStoppedService() {
        assertEquals(
            FilterPauseUnavailableReason.NONE,
            FilterPausePresentation.unavailableReason(true, PrivateDnsMode.OFF, 10)
        )
        assertEquals(
            FilterPauseUnavailableReason.NONE,
            FilterPausePresentation.unavailableReason(true, PrivateDnsMode.OPPORTUNISTIC, 10)
        )
        assertEquals(
            FilterPauseUnavailableReason.PRIVATE_DNS_STRICT,
            FilterPausePresentation.unavailableReason(true, PrivateDnsMode.HOSTNAME, 10)
        )
        assertEquals(
            FilterPauseUnavailableReason.NO_RULES,
            FilterPausePresentation.unavailableReason(true, PrivateDnsMode.OFF, 0)
        )
        assertEquals(
            FilterPauseUnavailableReason.PROTECTION_INACTIVE,
            FilterPausePresentation.unavailableReason(false, PrivateDnsMode.HOSTNAME, 0)
        )
        assertTrue(FilterPausePresentation.canPause(FilterPauseUnavailableReason.NONE))
        assertFalse(FilterPausePresentation.canPause(FilterPauseUnavailableReason.PROTECTION_INACTIVE))
        assertFalse(FilterPausePresentation.canPause(FilterPauseUnavailableReason.PRIVATE_DNS_STRICT))
        assertFalse(FilterPausePresentation.canPause(FilterPauseUnavailableReason.NO_RULES))
    }

    @Test
    fun ruleStatsCopyExplainsDedupAttributionPrivacyAndUpstreamLimit() {
        assertTrue(RuleStatsPresentation.attributionNote().contains("只計一次"))
        assertTrue(RuleStatsPresentation.attributionNote().contains("共同命中"))
        val scope = RuleStatsPresentation.scopeNote()
        assertTrue(scope.contains("安全顯示名稱"))
        assertTrue(scope.contains("不記錄查詢網域"))
        assertTrue(scope.contains("上游 AdGuard Home"))
        assertTrue(scope.contains("無法由本機區分"))
        assertTrue(RuleStatsPresentation.activationNote(LocalFilterState.PAUSED_PRIVATE_DNS, null)
            .contains("私人 DNS"))
        assertTrue(RuleStatsPresentation.activationNote(LocalFilterState.PAUSED_BY_USER, 61_000L)
            .contains("1:01"))
        assertTrue(RuleStatsPresentation.disabledWhenNotRunning().contains("防護未啟用"))
        assertEquals("本機過濾運行中", RuleStatsPresentation.statusLine(true, LocalFilterState.ACTIVE, null))
        assertEquals("防護未啟用", RuleStatsPresentation.statusLine(false, LocalFilterState.ACTIVE, null))
        assertEquals(
            "清單已更新，重新累計",
            RuleStatsPresentation.resetReasonLabel(RuleHitResetReason.RULES_UPDATED)
        )
        assertTrue(RuleStatsPresentation.resetReasonLabel(RuleHitResetReason.RETENTION_EXPIRED)
            .contains("30 天"))
        assertEquals(
            "尚無資料",
            RuleStatsPresentation.totalBlocksText(RuleHitStatsData(periodStartMillis = 5L))
        )
        val oneBlock = RuleHitStatsData(periodStartMillis = 5L, totalBlocks = 1)
        assertEquals("1", RuleStatsPresentation.totalBlocksText(oneBlock))
        assertEquals("0", RuleStatsPresentation.overlapBlocksText(oneBlock))
        assertEquals("0", RuleStatsPresentation.localAllowText(oneBlock))
        assertEquals("尚無資料", RuleStatsPresentation.totalBlocksText(RuleHitStatsData()))
        assertEquals("—", RuleStatsPresentation.sourceHitLine(RuleHitSourceCount("a", "A")))
        assertTrue(
            RuleStatsPresentation.sourceHitLine(RuleHitSourceCount("a", "A", attributed = 2, coMatched = 1))
                .contains("命中 2 · 共同 1")
        )
        assertEquals("", RuleStatsPresentation.manualRulesLine(RuleHitStatsData()))
        assertEquals(
            "命中 4",
            RuleStatsPresentation.manualRulesLine(RuleHitStatsData(manualAttributedBlocks = 4))
        )
    }

    @Test
    fun compactDiagnosticAndHealthLinesStayShortAndTruthful() {
        assertEquals("尚未選擇過濾清單", RuleStatsPresentation.noSourcesText())
        assertTrue(DnsHealthPresentation.detailLine(summary()).contains("查詢 10"))
        assertTrue(DnsHealthPresentation.detailLine(summary()).contains("測試 1"))
        assertTrue(DnsHealthPresentation.detailLine(summary()).contains("無此網域 1"))
        assertFalse(DnsHealthPresentation.detailLine(summary()).contains("暫時失敗"))
        assertTrue(DnsHealthPresentation.detailLine(summary().copy(transientSwitchFailures = 2))
            .contains("暫時失敗 2"))
        assertEquals("", DnsHealthPresentation.detailLine(DnsHealthSummary.empty(0L)))

        assertEquals("正常 · Wi-Fi／區域網路", SelfDiagnosticPresentation.shortNetworkStatus(
            NetworkDiagnostic(NetworkKind.LOCAL_LAN, true, DiagnosticState.OK)
        ))
        assertEquals("異常 · 無網路", SelfDiagnosticPresentation.shortNetworkStatus(
            NetworkDiagnostic(NetworkKind.NONE, null, DiagnosticState.FAILED)
        ))
        assertEquals("正常 · 30 毫秒", SelfDiagnosticPresentation.shortEndpointStatus(
            EndpointDiagnostic(DiagnosticState.OK, latencyMillis = 30L)
        ))
        assertEquals("異常 · TLS 失敗", SelfDiagnosticPresentation.shortEndpointStatus(
            EndpointDiagnostic(DiagnosticState.FAILED, failure = DohFailure.TLS_FAILED)
        ))
        assertEquals("未測 · 已關閉", SelfDiagnosticPresentation.shortEndpointStatus(
            EndpointDiagnostic(DiagnosticState.DISABLED)
        ))
        assertEquals("正常", SelfDiagnosticPresentation.shortTlsStatus(TlsDiagnostic(DiagnosticState.OK)))
        assertEquals("異常 · 憑證失敗", SelfDiagnosticPresentation.shortTlsStatus(
            TlsDiagnostic(DiagnosticState.FAILED, failure = DohFailure.TLS_FAILED)
        ))
        assertEquals("未測", SelfDiagnosticPresentation.shortTlsStatus(
            TlsDiagnostic(DiagnosticState.UNKNOWN)
        ))
        assertEquals("正常 · 1234 條", SelfDiagnosticPresentation.shortRulesStatus(
            RuleEffectDiagnostic(LocalFilterState.ACTIVE, 1234)
        ))
        assertEquals("未生效 · 防護未啟用", SelfDiagnosticPresentation.shortRulesStatus(
            RuleEffectDiagnostic(LocalFilterState.ACTIVE, 1234),
            protectionActive = false
        ))
        assertEquals("可用 · 未驗證", SelfDiagnosticPresentation.shortNetworkStatus(
            NetworkDiagnostic(NetworkKind.LOCAL_LAN, false, DiagnosticState.DEGRADED)
        ))
        assertEquals("未套用 · 私人 DNS", SelfDiagnosticPresentation.shortRulesStatus(
            RuleEffectDiagnostic(LocalFilterState.PAUSED_PRIVATE_DNS, 10)
        ))
        assertEquals("已暫停", SelfDiagnosticPresentation.shortRulesStatus(
            RuleEffectDiagnostic(LocalFilterState.PAUSED_BY_USER, 10)
        ))
        val baseReport = SelfDiagnosticReport(
            checkedAtMillis = 1L,
            network = NetworkDiagnostic(NetworkKind.LOCAL_LAN, true, DiagnosticState.OK),
            primary = EndpointDiagnostic(DiagnosticState.OK, latencyMillis = 10L),
            backup = EndpointDiagnostic(DiagnosticState.OK, latencyMillis = 20L),
            tls = TlsDiagnostic(DiagnosticState.OK),
            rules = RuleEffectDiagnostic(LocalFilterState.ACTIVE, 3),
            privateDnsMode = PrivateDnsMode.OFF
        )
        assertEquals(null, SelfDiagnosticPresentation.warningLine(baseReport))
        assertEquals(
            "主 DNS 異常，目前由備援提供",
            SelfDiagnosticPresentation.warningLine(
                baseReport.copy(primary = EndpointDiagnostic(DiagnosticState.FAILED, failure = DohFailure.TLS_FAILED))
            )
        )
        assertEquals(
            "無可用網路，DNS 未測試",
            SelfDiagnosticPresentation.warningLine(
                baseReport.copy(network = NetworkDiagnostic(NetworkKind.NONE, null, DiagnosticState.FAILED))
            )
        )
        assertEquals(
            "防護未啟用，本機規則未運作",
            SelfDiagnosticPresentation.warningLine(baseReport, protectionActive = false)
        )
        val noUpstream = summary(success = 0, failure = 0, rate = null)
        assertTrue(DnsHealthPresentation.detailLine(noUpstream).contains("無此網域 —"))
        assertFalse(DnsHealthPresentation.detailLine(noUpstream).contains("無此網域 0"))
    }

    @Test
    fun pausedLocalFilterChangesTheEffectiveStateWordingAndNeverOverridesStrict() {
        val snapshot = tw.kuies.block.filter.FilterSnapshot.build(
            subscriptionBlock = tw.kuies.block.filter.DomainSet.ofNormalised(listOf("ads.example")),
            version = 1L
        )
        val status = tw.kuies.block.filter.FilterStatus.of(
            tw.kuies.block.filter.FilterSettings.DEFAULTS,
            snapshot
        )
        val active = tw.kuies.block.ui.FilterPresentation.stateLabel(
            status = status,
            privateDnsMode = PrivateDnsMode.OFF,
            protectionState = tw.kuies.block.core.ProtectionState.ACTIVE,
            isServiceRunning = true,
            pausedByUser = true
        )
        assertTrue(active.contains("暫時暫停"))

        val strict = tw.kuies.block.ui.FilterPresentation.stateLabel(
            status = status,
            privateDnsMode = PrivateDnsMode.HOSTNAME,
            protectionState = tw.kuies.block.core.ProtectionState.ACTIVE,
            isServiceRunning = true,
            pausedByUser = true
        )
        assertTrue(strict.contains("指定主機名稱"))
        assertFalse(strict.contains("暫時暫停"))
    }
}
