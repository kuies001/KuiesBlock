package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.data.DnsHealthSummary
import tw.kuies.block.data.DnsHourHealth
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.filter.FilterPauseState
import tw.kuies.block.filter.FilterPauseController
import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.filter.RuleHitResetReason
import tw.kuies.block.filter.RuleHitSourceCount
import tw.kuies.block.filter.RuleHitStatsData
import tw.kuies.block.ui.DnsHealthPresentation
import tw.kuies.block.ui.FilterPausePresentation
import tw.kuies.block.ui.RuleStatsPresentation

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
        assertTrue(FilterPausePresentation.idleBody().contains("到期會自動恢復"))
        val scope = FilterPausePresentation.pausedScopeNote()
        assertTrue(scope.contains("只有 KuiesBlock 的本機過濾規則"))
        assertTrue(scope.contains("VPN 仍運作"))
        assertTrue(scope.contains("AdGuard Home"))
        assertTrue(scope.contains("系統私人 DNS"))
        assertTrue(scope.contains("strict"))
        assertTrue(scope.contains("不受此控制"))
        assertFalse(scope.contains("保證"))
        val paused = FilterPauseState.Paused(59_000L)
        assertTrue(FilterPausePresentation.statusLine(paused, canPause = true).contains("0:59"))
        assertTrue(FilterPausePresentation.statusLine(FilterPauseState.Off, canPause = false)
            .contains("未生效"))
        assertTrue(FilterPausePresentation.unavailableNote().contains("沒有生效中的本機規則"))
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
            .contains("不經過本機"))
        assertTrue(RuleStatsPresentation.activationNote(LocalFilterState.PAUSED_BY_USER, 61_000L)
            .contains("1:01"))
        assertTrue(RuleStatsPresentation.disabledWhenNotRunning().contains("防護未啟用"))
        assertEquals(
            "過濾清單內容已更新，統計重新累計",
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
        assertEquals("尚無命中", RuleStatsPresentation.sourceHitLine(RuleHitSourceCount("a", "A")))
        assertTrue(
            RuleStatsPresentation.sourceHitLine(RuleHitSourceCount("a", "A", attributed = 2, coMatched = 1))
                .contains("歸屬 2 次 · 共同命中 1 次")
        )
        assertTrue(RuleStatsPresentation.manualRulesLine(RuleHitStatsData()).contains("0 次"))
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
