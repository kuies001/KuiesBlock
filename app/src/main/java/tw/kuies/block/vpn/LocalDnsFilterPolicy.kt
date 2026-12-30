package tw.kuies.block.vpn

import tw.kuies.block.dns.message.DnsMessageWriter
import tw.kuies.block.dns.message.DnsRcode
import tw.kuies.block.dns.packet.DnsReplyPolicy
import tw.kuies.block.dns.packet.TunnelDnsQuery
import tw.kuies.block.filter.DomainName
import tw.kuies.block.filter.FilterDecision
import tw.kuies.block.filter.FilterSnapshot

/** The local-rule outcome for one intercepted query, including what it means for the counters. */
sealed interface LocalDnsDecision {
    /** A local block reply is ready; [domain] is the canonical name for aggregate attribution only. */
    data class Blocked(val reply: ByteArray, val domain: String) : LocalDnsDecision

    /** A local allow rule matched; the query still goes upstream. */
    data class Allowed(val domain: String) : LocalDnsDecision

    /** No rule matched (or the name is unusable); behaviour is the existing upstream path. */
    data object NotMatched : LocalDnsDecision

    /** No rules are published; nothing can be decided locally. */
    data object NoRules : LocalDnsDecision

    /** A block matched but the reply would not fit the UDP budget; the upstream path truncates. */
    data object CannotReply : LocalDnsDecision
}

/**
 * Applies the local rules to an intercepted query.
 *
 * Pure and socket-free: it either produces the DNS payload to send back or returns so the query
 * continues to the upstream DoH transport exactly as it did before this feature existed. That
 * split keeps the VPN service's packet handling unchanged and makes the decision fully unit testable.
 *
 * A blocked query is answered with **NXDOMAIN**, the same meaning AdGuard Home already gives to a
 * blocked name, so the client sees one consistent "does not exist" answer whichever layer blocked it.
 * The reply echoes the query's transaction ID and question verbatim, which is what every stub
 * resolver requires.
 */
object LocalDnsFilterPolicy {

    /**
     * The reply for a query the local rules block, or null when it must go upstream.
     *
     * [udpBudget] is the same budget upstream replies obey; when a block reply would not fit, null is
     * returned so the upstream path handles truncation rather than this policy inventing a packet
     * that the client cannot accept.
     */
    fun blockReply(query: TunnelDnsQuery, snapshot: FilterSnapshot, udpBudget: Int): ByteArray? =
        when (val outcome = evaluate(query, snapshot, udpBudget)) {
            is LocalDnsDecision.Blocked -> outcome.reply
            else -> null
        }

    /** Full outcome used by the service for honest per-category accounting. */
    fun evaluate(
        query: TunnelDnsQuery,
        snapshot: FilterSnapshot,
        udpBudget: Int
    ): LocalDnsDecision {
        if (snapshot.isEmpty) return LocalDnsDecision.NoRules
        val domain = DomainName.normalise(query.domain) ?: return LocalDnsDecision.NotMatched
        return when (snapshot.decide(domain)) {
            FilterDecision.ALLOW -> LocalDnsDecision.Allowed(domain)
            FilterDecision.UPSTREAM -> LocalDnsDecision.NotMatched
            FilterDecision.BLOCK -> {
                val reply = DnsMessageWriter.responseHeaderOnly(
                    queryBytes = query.queryBytes,
                    queryLength = query.queryLength,
                    rcode = DnsRcode.NXDOMAIN,
                    truncated = false
                )
                if (DnsReplyPolicy.fitsInUdp(reply.size, udpBudget)) {
                    LocalDnsDecision.Blocked(reply, domain)
                } else {
                    LocalDnsDecision.CannotReply
                }
            }
        }
    }
}
