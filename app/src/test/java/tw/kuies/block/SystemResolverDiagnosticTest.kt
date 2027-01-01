package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.kuies.block.dns.DiagnosticState
import tw.kuies.block.dns.SystemResolverDiagnostic
import tw.kuies.block.filter.LocalFilterState
import tw.kuies.block.ui.RuleStatsPresentation
import tw.kuies.block.ui.SelfDiagnosticPresentation

class SystemResolverDiagnosticTest {

    @Test
    fun systemResolverRowStatesAreDistinctAndNeverClaimUntestedIsOk() {
        assertEquals(
            "正常 · 2 個位址",
            SelfDiagnosticPresentation.shortSystemResolverStatus(
                SystemResolverDiagnostic(DiagnosticState.OK, addressCount = 2, elapsedMillis = 5)
            )
        )
        assertEquals(
            "異常 · 無法解析",
            SelfDiagnosticPresentation.shortSystemResolverStatus(
                SystemResolverDiagnostic(DiagnosticState.FAILED)
            )
        )
        assertEquals(
            "未測 · 無法判定",
            SelfDiagnosticPresentation.shortSystemResolverStatus(
                SystemResolverDiagnostic(DiagnosticState.UNKNOWN)
            )
        )
        assertEquals(
            "未測",
            SelfDiagnosticPresentation.shortSystemResolverStatus(
                SystemResolverDiagnostic(DiagnosticState.NOT_TESTED)
            )
        )
    }

    @Test
    fun systemResolverDetailSeparatesSystemPathFromAppDohAndDoesNotClaimEncryption() {
        val detail = SelfDiagnosticPresentation.systemResolverDetail(
            SystemResolverDiagnostic(DiagnosticState.OK, addressCount = 1)
        )
        assertTrue(detail.contains("example.com"))
        assertTrue(detail.contains("不代表 App DoH 端點"))
        assertTrue(detail.contains("不單獨證明私人 DNS 加密"))
        assertFalse(detail.contains("成功攔截"))
    }

    @Test
    fun strictPrivateDnsRuleStatsNoLongerUsesTentativeBypassWording() {
        val note = RuleStatsPresentation.activationNote(LocalFilterState.PAUSED_PRIVATE_DNS, null)
        assertEquals("私人 DNS 已接管本機", note)
        assertFalse(note.contains("可能"))
    }
}
