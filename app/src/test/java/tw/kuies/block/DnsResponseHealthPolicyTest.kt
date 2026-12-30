package tw.kuies.block

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.kuies.block.dns.DnsResponseHealth
import tw.kuies.block.dns.DnsResponseHealthPolicy
import tw.kuies.block.dns.message.DnsRcode

class DnsResponseHealthPolicyTest {

    @Test
    fun onlyNoerrorAndNxdomainCountAsSuccessfulResolutions() {
        assertEquals(DnsResponseHealth.OK, DnsResponseHealthPolicy.classify(DnsRcode.NOERROR))
        assertEquals(DnsResponseHealth.NXDOMAIN, DnsResponseHealthPolicy.classify(DnsRcode.NXDOMAIN))
        assertEquals(DnsResponseHealth.UPSTREAM_ERROR, DnsResponseHealthPolicy.classify(DnsRcode.SERVFAIL))
        assertEquals(DnsResponseHealth.UPSTREAM_ERROR, DnsResponseHealthPolicy.classify(DnsRcode.REFUSED))
        assertEquals(DnsResponseHealth.UPSTREAM_ERROR, DnsResponseHealthPolicy.classify(DnsRcode.FORMERR))
        assertEquals(DnsResponseHealth.UPSTREAM_ERROR, DnsResponseHealthPolicy.classify(DnsRcode.OTHER))
        assertEquals(DnsResponseHealth.UNPARSEABLE, DnsResponseHealthPolicy.classify(null))
    }
}
