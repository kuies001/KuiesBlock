package tw.kuies.block.ui

import tw.kuies.block.dns.SelfDiagnosticReport

/** UI state of the manual self-diagnostic. Idle is genuinely "not run", never a fake result. */
sealed interface SelfDiagnosticUiState {
    data object Idle : SelfDiagnosticUiState
    data object Running : SelfDiagnosticUiState
    data class Done(val report: SelfDiagnosticReport) : SelfDiagnosticUiState
}
