package tw.kuies.block.dns

import tw.kuies.block.dns.message.DnsMessageReader
import tw.kuies.block.dns.message.DnsRcode
import tw.kuies.block.dns.message.DnsResponseOutcome
import tw.kuies.block.doh.DohFailure
import tw.kuies.block.doh.DohResult
import tw.kuies.block.filter.LocalFilterState

/** One item's honest state. Anything not actually measured stays NOT_TESTED or UNKNOWN. */
enum class DiagnosticState { NOT_TESTED, OK, DEGRADED, FAILED, DISABLED, UNKNOWN }

/** Coarse network class; no interface name, address or SSID is ever carried. */
enum class NetworkKind { LOCAL_LAN, CELLULAR, OTHER, NONE }

data class NetworkDiagnostic(
    val kind: NetworkKind,
    val validated: Boolean?,
    val state: DiagnosticState
)

/**
 * Result for one configured DoH endpoint. [failure], [rcode] and [latencyMillis] are categories and
 * timings only — never an address or a response body.
 */
data class EndpointDiagnostic(
    val state: DiagnosticState,
    val failure: DohFailure? = null,
    val rcode: DnsRcode? = null,
    val latencyMillis: Long? = null
)

/** TLS conclusion derived only from the endpoints that were really tested. */
data class TlsDiagnostic(
    val state: DiagnosticState,
    val failure: DohFailure? = null
)

/** Result of resolving the fixed public test domain through Android's system resolver. */
data class SystemResolverDiagnostic(
    val state: DiagnosticState,
    val addressCount: Int? = null,
    val elapsedMillis: Long? = null
)

data class RuleEffectDiagnostic(
    val state: LocalFilterState,
    val usableRuleCount: Int
)

/**
 * One self-diagnostic pass. It reuses the configured endpoints and the fixed public test domain
 * [SelfDiagnosticPolicy.PROBE_DOMAIN]; nothing about the user's own queries, DNS settings, Private
 * DNS mode or backup state is modified by producing this report.
 */
data class SelfDiagnosticReport(
    val checkedAtMillis: Long,
    val network: NetworkDiagnostic,
    val primary: EndpointDiagnostic,
    val backup: EndpointDiagnostic,
    val tls: TlsDiagnostic,
    val rules: RuleEffectDiagnostic,
    val privateDnsMode: PrivateDnsMode,
    val systemResolver: SystemResolverDiagnostic =
        SystemResolverDiagnostic(DiagnosticState.NOT_TESTED)
)

object SelfDiagnosticPolicy {

    /** A fixed public domain used only for diagnostic probes. */
    const val PROBE_DOMAIN = "example.com"

    /**
     * Turns one DoH exchange outcome into an endpoint result.
     *
     * A valid response with NOERROR or NXDOMAIN proves the endpoint works (NXDOMAIN is a normal
     * answer, not a fault). Any other rcode is reported as DEGRADED, and a transport failure keeps
     * its classified [DohFailure].
     */
    fun endpointFromResult(result: DohResult?, latencyMillis: Long?): EndpointDiagnostic = when (result) {
        null -> EndpointDiagnostic(DiagnosticState.FAILED, latencyMillis = latencyMillis)
        is DohResult.Success -> when (
            val parsed = DnsMessageReader.readResponse(result.responseBytes, result.responseBytes.size)
        ) {
            is DnsResponseOutcome.Ok -> {
                val rcode = parsed.response.rcode
                val state = when (rcode) {
                    DnsRcode.NOERROR, DnsRcode.NXDOMAIN -> DiagnosticState.OK
                    else -> DiagnosticState.DEGRADED
                }
                EndpointDiagnostic(state, rcode = rcode, latencyMillis = latencyMillis)
            }
            is DnsResponseOutcome.Invalid -> EndpointDiagnostic(
                DiagnosticState.FAILED,
                failure = DohFailure.MALFORMED_RESPONSE,
                latencyMillis = latencyMillis
            )
        }
        is DohResult.Failure -> EndpointDiagnostic(
            DiagnosticState.FAILED,
            failure = result.failure,
            latencyMillis = latencyMillis
        )
    }

    /**
     * TLS is OK only when a tested HTTPS endpoint completed a verified TLS exchange; it FAILED only
     * when a tested endpoint reported a TLS failure; otherwise it stays UNKNOWN (connection never
     * reached TLS) or NOT_TESTED.
     */
    fun tls(primary: EndpointDiagnostic, backup: EndpointDiagnostic): TlsDiagnostic {
        val tested = listOf(primary, backup).filter { item ->
            item.state != DiagnosticState.DISABLED &&
                item.state != DiagnosticState.NOT_TESTED &&
                item.state != DiagnosticState.UNKNOWN
        }
        if (tested.any { it.state == DiagnosticState.OK || it.state == DiagnosticState.DEGRADED }) {
            return TlsDiagnostic(DiagnosticState.OK)
        }
        val tlsFailure = tested.firstOrNull { it.failure == DohFailure.TLS_FAILED }
        if (tlsFailure != null) {
            return TlsDiagnostic(DiagnosticState.FAILED, DohFailure.TLS_FAILED)
        }
        if (tested.any { it.state == DiagnosticState.FAILED }) {
            return TlsDiagnostic(DiagnosticState.UNKNOWN)
        }
        return TlsDiagnostic(DiagnosticState.NOT_TESTED)
    }
}
