package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.EndpointDiagnostic
import tw.kuies.block.dns.NetworkDiagnostic
import tw.kuies.block.dns.NetworkKind
import tw.kuies.block.dns.PrivateDnsMode
import tw.kuies.block.dns.RuleEffectDiagnostic
import tw.kuies.block.dns.SelfDiagnosticPolicy
import tw.kuies.block.dns.TlsDiagnostic
import tw.kuies.block.dns.message.DnsMessageWriter
import tw.kuies.block.dns.message.DnsRcode
import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.doh.DohFailure
import tw.kuies.block.doh.DohResult
import tw.kuies.block.ui.SelfDiagnosticPresentation

class SelfDiagnosticPolicyTest {

    private fun response(rcode: DnsRcode): ByteArray {
        val query = DnsMessageWriter.buildQuery(0x1234, "example.com", 1, 4096)
        return DnsMessageWriter.responseHeaderOnly(query, query.size, rcode, truncated = false)
    }

    @Test
    fun noerrorAndNxdomainAreNormalAnswersWhileOtherRcodesAreDegraded() {
        val noerror = SelfDiagnosticPolicy.endpointFromResult(
            DohResult.Success(response(DnsRcode.NOERROR)), 42L
        )
        assertEquals(DiagnosticState.OK, noerror.state)
        assertEquals(DnsRcode.NOERROR, noerror.rcode)
        assertEquals(42L, noerror.latencyMillis)

        val nxdomain = SelfDiagnosticPolicy.endpointFromResult(
            DohResult.Success(response(DnsRcode.NXDOMAIN)), 43L
        )
        assertEquals(DiagnosticState.OK, nxdomain.state)
        assertEquals(DnsRcode.NXDOMAIN, nxdomain.rcode)

        val servfail = SelfDiagnosticPolicy.endpointFromResult(
            DohResult.Success(response(DnsRcode.SERVFAIL)), 44L
        )
        assertEquals(DiagnosticState.DEGRADED, servfail.state)
        assertEquals(DnsRcode.SERVFAIL, servfail.rcode)
    }

    @Test
    fun transportFailuresAndMalformedBodiesKeepTheirClassifiedReason() {
        val tls = SelfDiagnosticPolicy.endpointFromResult(
            DohResult.Failure(DohFailure.TLS_FAILED), 50L
        )
        assertEquals(DiagnosticState.FAILED, tls.state)
        assertEquals(DohFailure.TLS_FAILED, tls.failure)

        val malformed = SelfDiagnosticPolicy.endpointFromResult(
            DohResult.Success(byteArrayOf(1, 2, 3)), 10L
        )
        assertEquals(DiagnosticState.FAILED, malformed.state)
        assertEquals(DohFailure.MALFORMED_RESPONSE, malformed.failure)

        val none = SelfDiagnosticPolicy.endpointFromResult(null, null)
        assertEquals(DiagnosticState.FAILED, none.state)
    }

    @Test
    fun tlsIsOnlyOkWhenAnEndpointReallyCompletedVerifiedHttps() {
        val ok = EndpointDiagnostic(DiagnosticState.OK)
        val tlsFailed = EndpointDiagnostic(DiagnosticState.FAILED, DohFailure.TLS_FAILED)
        val connectFailed = EndpointDiagnostic(DiagnosticState.FAILED, DohFailure.CONNECT_FAILED)
        val disabled = EndpointDiagnostic(DiagnosticState.DISABLED)
        val unknown = EndpointDiagnostic(DiagnosticState.UNKNOWN)

        assertEquals(DiagnosticState.OK, SelfDiagnosticPolicy.tls(ok, disabled).state)
        assertEquals(DiagnosticState.OK, SelfDiagnosticPolicy.tls(tlsFailed, ok).state)
        assertEquals(DiagnosticState.FAILED, SelfDiagnosticPolicy.tls(tlsFailed, disabled).state)
        assertEquals(DiagnosticState.UNKNOWN, SelfDiagnosticPolicy.tls(connectFailed, disabled).state)
        assertEquals(DiagnosticState.NOT_TESTED, SelfDiagnosticPolicy.tls(disabled, disabled).state)
        assertEquals(DiagnosticState.NOT_TESTED, SelfDiagnosticPolicy.tls(unknown, unknown).state)
    }

    @Test
    fun labelsNeverInventSuccessForUntestedItems() {
        assertEquals("未測", SelfDiagnosticPresentation.endpointLabel(DiagnosticState.NOT_TESTED))
        assertEquals("未能測試", SelfDiagnosticPresentation.endpointLabel(DiagnosticState.UNKNOWN))
        assertEquals("已關閉（未測試）", SelfDiagnosticPresentation.endpointLabel(DiagnosticState.DISABLED))
        assertEquals("無可用網路", SelfDiagnosticPresentation.networkLabel(NetworkKind.NONE))
        assertEquals("可用", SelfDiagnosticPresentation.networkStateLabel(DiagnosticState.OK))
        assertEquals("不可用", SelfDiagnosticPresentation.networkStateLabel(DiagnosticState.FAILED))
        assertEquals("TLS 驗證失敗", SelfDiagnosticPresentation.tlsLabel(DiagnosticState.FAILED))
        assertTrue(SelfDiagnosticPresentation.failureLabel(DohFailure.TIMEOUT).contains("逾時"))
        assertTrue(SelfDiagnosticPresentation.failureLabel(DohFailure.TLS_FAILED).contains("TLS"))
        assertEquals("尚未測試。", SelfDiagnosticPresentation.endpointDetail(EndpointDiagnostic(DiagnosticState.NOT_TESTED)))
    }

    @Test
    fun diagnosticCopyNamesThePublicProbeAndThePrivateDnsLimit() {
        val strict = SelfDiagnosticPresentation.limitationsNote(PrivateDnsMode.HOSTNAME)
        assertTrue(strict.contains("example.com"))
        assertTrue(strict.contains("不會傳送你的查詢"))
        assertTrue(strict.contains("不會變更 DNS"))
        assertTrue(strict.contains("不等於 Android OS"))
        assertTrue(strict.contains("指定主機名稱"))
        assertTrue(strict.contains("系統可能繞過本機"))

        val off = SelfDiagnosticPresentation.limitationsNote(PrivateDnsMode.OFF)
        assertFalse(off.contains("目前私人 DNS 為指定主機名稱"))
        assertTrue(SelfDiagnosticPresentation.runningText().contains("12"))
    }

    @Test
    fun ruleStateWordingDistinguishesActivePausedPrivateDnsPausedByUserAndNoRules() {
        val active = RuleEffectDiagnostic(LocalFilterState.ACTIVE, 1234)
        assertTrue(SelfDiagnosticPresentation.rulesLabel(active.state, active.usableRuleCount).contains("1234"))
        assertTrue(SelfDiagnosticPresentation.rulesDetail(active).contains("設定狀態"))

        val strict = RuleEffectDiagnostic(LocalFilterState.PAUSED_PRIVATE_DNS, 10)
        assertTrue(SelfDiagnosticPresentation.rulesDetail(strict).contains("不經過本機"))

        val paused = RuleEffectDiagnostic(LocalFilterState.PAUSED_BY_USER, 10)
        assertTrue(SelfDiagnosticPresentation.rulesDetail(paused).contains("暫時暫停"))

        val none = RuleEffectDiagnostic(LocalFilterState.NO_RULES, 0)
        assertTrue(SelfDiagnosticPresentation.rulesDetail(none).contains("尚未下載"))
    }

    @Test
    fun networkDetailsNeverClaimConnectivityWhenNoNetworkExists() {
        val none = NetworkDiagnostic(NetworkKind.NONE, null, DiagnosticState.FAILED)
        assertTrue(SelfDiagnosticPresentation.networkDetail(none).contains("找不到可用的非 VPN 網路"))
        val unvalidated = NetworkDiagnostic(NetworkKind.LOCAL_LAN, false, DiagnosticState.DEGRADED)
        assertTrue(SelfDiagnosticPresentation.networkDetail(unvalidated).contains("尚未通過系統驗證"))
        assertTrue(SelfDiagnosticPresentation.tlsDetail(TlsDiagnostic(DiagnosticState.UNKNOWN)).contains("尚未完成 TLS"))
    }
}
