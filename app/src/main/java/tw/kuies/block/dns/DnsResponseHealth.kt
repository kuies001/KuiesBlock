package tw.kuies.block.dns

import tw.kuies.block.dns.message.DnsRcode

/**
 * How a valid DNS response should be counted in the user-visible health statistics.
 *
 * A protocol-valid response proves the upstream path works (so the fallback machine still treats
 * it as a success), but only NOERROR and NXDOMAIN are a successful *resolution*; SERVFAIL, REFUSED
 * or any other rcode is an upstream error for the success-rate denominator.
 */
enum class DnsResponseHealth { OK, NXDOMAIN, UPSTREAM_ERROR, UNPARSEABLE }

object DnsResponseHealthPolicy {

    fun classify(rcode: DnsRcode?): DnsResponseHealth = when (rcode) {
        DnsRcode.NOERROR -> DnsResponseHealth.OK
        DnsRcode.NXDOMAIN -> DnsResponseHealth.NXDOMAIN
        null -> DnsResponseHealth.UNPARSEABLE
        else -> DnsResponseHealth.UPSTREAM_ERROR
    }
}
