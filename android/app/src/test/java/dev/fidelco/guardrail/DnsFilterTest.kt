package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.DnsAction
import dev.fidelco.guardrail.core.DnsFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsFilterTest {

    private fun buildIpv4DnsQuery(domain: String, txId: Int = 0x1234, dstPort: Int = 53): ByteArray {
        val labels = domain.split(".")
        val qname = ArrayList<Byte>()
        for (l in labels) {
            qname.add(l.length.toByte())
            l.toByteArray().forEach { qname.add(it) }
        }
        qname.add(0)
        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val total = 20 + udpLen
        val pkt = ByteArray(total)
        // IPv4 header
        pkt[0] = 0x45
        pkt[2] = ((total ushr 8) and 0xFF).toByte()
        pkt[3] = (total and 0xFF).toByte()
        pkt[9] = DnsFilter.PROTO_UDP.toByte()
        pkt[12] = 10; pkt[13] = 1; pkt[14] = 10; pkt[15] = 1
        pkt[16] = 8; pkt[17] = 8; pkt[18] = 8; pkt[19] = 8
        // UDP header
        pkt[20] = 0xC0.toByte(); pkt[21] = 0x01
        pkt[22] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[23] = (dstPort and 0xFF).toByte()
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()
        // DNS header
        pkt[28] = ((txId ushr 8) and 0xFF).toByte()
        pkt[29] = (txId and 0xFF).toByte()
        pkt[33] = 1 // QDCOUNT = 1
        var p = 40
        for (b in qname) pkt[p++] = b
        pkt[p++] = 0; pkt[p++] = 1 // QTYPE A
        pkt[p++] = 0; pkt[p] = 1 // QCLASS IN
        return pkt
    }

    @Test
    fun blocksMatchingDomainWithNxdomain() {
        val pkt = buildIpv4DnsQuery("m.youtube.com")
        val action = DnsFilter.inspect(pkt, pkt.size, filterActive = true, blockedDomains = setOf("youtube.com"))
        assertTrue(action is DnsAction.Reply)
        val reply = (action as DnsAction.Reply).packet
        assertEquals(0x83.toByte(), reply[28 + 3]) // RCODE = NXDOMAIN
        assertEquals("m.youtube.com", action.domain)
    }

    @Test
    fun forwardsWhenFilterInactiveOrDomainAllowed() {
        val pkt = buildIpv4DnsQuery("wikipedia.org")
        val allowed = DnsFilter.inspect(pkt, pkt.size, filterActive = true, blockedDomains = setOf("youtube.com"))
        assertTrue(allowed is DnsAction.Forward)
        val unblocked = DnsFilter.inspect(buildIpv4DnsQuery("youtube.com"), buildIpv4DnsQuery("youtube.com").size, filterActive = false, blockedDomains = setOf("youtube.com"))
        assertTrue(unblocked is DnsAction.Forward)
    }

    @Test
    fun dropsNonDnsPortsAndProducesServfail() {
        val dot = buildIpv4DnsQuery("youtube.com", dstPort = 853)
        assertEquals(DnsAction.Drop, DnsFilter.inspect(dot, dot.size, filterActive = true, blockedDomains = setOf("youtube.com")))

        val dns = buildIpv4DnsQuery("wikipedia.org")
        val q = DnsFilter.readQuestion(dns, 20, dns.size)
        assertNotNull(q)
        val sf = DnsFilter.servfailReply(dns, 20, 4, q!!)
        assertEquals(0x82.toByte(), sf[28 + 3]) // RCODE = SERVFAIL
    }

    @Test
    fun txIdMatchingPreventsCrossTalk() {
        val q = byteArrayOf(0x12, 0x34, 0x01, 0x00)
        val good = byteArrayOf(0x12, 0x34, 0x81.toByte(), 0x80.toByte())
        val stale = byteArrayOf(0x12, 0x35, 0x81.toByte(), 0x80.toByte())
        assertTrue(DnsFilter.txIdMatches(q, good))
        assertFalse(DnsFilter.txIdMatches(q, stale))
    }
}
