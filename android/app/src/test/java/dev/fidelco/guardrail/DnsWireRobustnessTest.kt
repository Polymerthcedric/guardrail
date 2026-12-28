package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.DnsAction
import dev.fidelco.guardrail.core.DnsFilter
import java.net.InetAddress
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsWireRobustnessTest {

    private fun encodeQname(domain: String): ByteArray {
        val out = ArrayList<Byte>()
        for (label in domain.split(".")) {
            out.add(label.length.toByte())
            for (b in label.toByteArray(Charsets.US_ASCII)) out.add(b)
        }
        out.add(0)
        return out.toByteArray()
    }

    private fun buildIpv4DnsQuery(
        domain: String,
        txId: Int = 0x1234,
        srcPort: Int = 0xC001,
        dstPort: Int = 53,
        srcIp: ByteArray = byteArrayOf(10, 1, 10, 1),
        dstIp: ByteArray = byteArrayOf(8, 8, 8, 8)
    ): ByteArray {
        val qname = encodeQname(domain)
        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val total = 20 + udpLen
        val pkt = ByteArray(total)
        pkt[0] = 0x45
        pkt[2] = ((total ushr 8) and 0xFF).toByte()
        pkt[3] = (total and 0xFF).toByte()
        pkt[8] = 64
        pkt[9] = DnsFilter.PROTO_UDP.toByte()
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        pkt[20] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[21] = (srcPort and 0xFF).toByte()
        pkt[22] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[23] = (dstPort and 0xFF).toByte()
        pkt[24] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[25] = (udpLen and 0xFF).toByte()
        pkt[28] = ((txId ushr 8) and 0xFF).toByte()
        pkt[29] = (txId and 0xFF).toByte()
        pkt[30] = 0x01 // RD=1, QR=0
        pkt[33] = 1 // QDCOUNT = 1
        System.arraycopy(qname, 0, pkt, 40, qname.size)
        val qtypePos = 40 + qname.size
        pkt[qtypePos + 1] = 1 // QTYPE A
        pkt[qtypePos + 3] = 1 // QCLASS IN
        val ipSum = DnsFilter.checksum(pkt, 20)
        pkt[10] = ((ipSum ushr 8) and 0xFF).toByte()
        pkt[11] = (ipSum and 0xFF).toByte()
        return pkt
    }

    private fun buildIpv6DnsQuery(
        domain: String,
        txId: Int = 0x2345,
        srcPort: Int = 0xB123,
        dstPort: Int = 53,
        nextHeader: Int = 17,
        extraPayload: ByteArray? = null
    ): ByteArray {
        val qname = encodeQname(domain)
        val dnsLen = 12 + qname.size + 4
        val udpLen = 8 + dnsLen
        val extra = extraPayload ?: ByteArray(0)
        val payloadLen = extra.size + udpLen
        val total = 40 + payloadLen
        val pkt = ByteArray(total)
        pkt[0] = 0x60
        pkt[4] = ((payloadLen ushr 8) and 0xFF).toByte()
        pkt[5] = (payloadLen and 0xFF).toByte()
        pkt[6] = nextHeader.toByte()
        pkt[7] = 64
        System.arraycopy(InetAddress.getByName("2001:db8::1").address, 0, pkt, 8, 16)
        System.arraycopy(InetAddress.getByName("2001:4860:4860::8888").address, 0, pkt, 24, 16)
        System.arraycopy(extra, 0, pkt, 40, extra.size)
        val u = 40 + extra.size
        pkt[u] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[u + 1] = (srcPort and 0xFF).toByte()
        pkt[u + 2] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[u + 3] = (dstPort and 0xFF).toByte()
        pkt[u + 4] = ((udpLen ushr 8) and 0xFF).toByte()
        pkt[u + 5] = (udpLen and 0xFF).toByte()
        pkt[u + 8] = ((txId ushr 8) and 0xFF).toByte()
        pkt[u + 9] = (txId and 0xFF).toByte()
        pkt[u + 10] = 0x01
        pkt[u + 13] = 1
        System.arraycopy(qname, 0, pkt, u + 20, qname.size)
        val qtypePos = u + 20 + qname.size
        pkt[qtypePos + 1] = 1
        pkt[qtypePos + 3] = 1
        computeAndSetUdpChecksum6(pkt, u, udpLen)
        return pkt
    }

    private fun computeAndSetUdpChecksum6(pkt: ByteArray, ipLen: Int, udpLen: Int) {
        pkt[ipLen + 6] = 0
        pkt[ipLen + 7] = 0
        var sum = 0L
        var i = 8
        while (i < 40) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += udpLen + DnsFilter.PROTO_UDP
        var j = ipLen
        val end = ipLen + udpLen
        while (j + 1 < end) {
            sum += ((pkt[j].toInt() and 0xFF) shl 8) or (pkt[j + 1].toInt() and 0xFF)
            j += 2
        }
        if (j < end) sum += (pkt[j].toInt() and 0xFF) shl 8
        var s = (sum and 0xFFFF) + (sum ushr 16)
        s = (s and 0xFFFF) + (s ushr 16)
        val inv = s.inv().toInt() and 0xFFFF
        val csum = if (inv == 0) 0xFFFF else inv
        pkt[ipLen + 6] = ((csum ushr 8) and 0xFF).toByte()
        pkt[ipLen + 7] = (csum and 0xFF).toByte()
    }

    private fun udpChecksumValid4(pkt: ByteArray, ipLen: Int, udpLen: Int): Boolean {
        var sum = 0L
        var i = 12
        while (i < 20) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += DnsFilter.PROTO_UDP + udpLen
        var j = ipLen
        val end = ipLen + udpLen
        while (j + 1 < end) {
            sum += ((pkt[j].toInt() and 0xFF) shl 8) or (pkt[j + 1].toInt() and 0xFF)
            j += 2
        }
        if (j < end) sum += (pkt[j].toInt() and 0xFF) shl 8
        var s = (sum and 0xFFFF) + (sum ushr 16)
        s = (s and 0xFFFF) + (s ushr 16)
        return s == 0xFFFFL
    }

    private fun udpChecksumValid6(pkt: ByteArray, ipLen: Int, udpLen: Int): Boolean {
        var sum = 0L
        var i = 8
        while (i < 40) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += udpLen + DnsFilter.PROTO_UDP
        var j = ipLen
        val end = ipLen + udpLen
        while (j + 1 < end) {
            sum += ((pkt[j].toInt() and 0xFF) shl 8) or (pkt[j + 1].toInt() and 0xFF)
            j += 2
        }
        if (j < end) sum += (pkt[j].toInt() and 0xFF) shl 8
        var s = (sum and 0xFFFF) + (sum ushr 16)
        s = (s and 0xFFFF) + (s ushr 16)
        return s == 0xFFFFL
    }

    @Test
    fun ipv4NxdomainAndServfailRepliesAreWellFormed() {
        val query = buildIpv4DnsQuery("sub.blocked.com", txId = 0xBEEF, srcPort = 0xD432)
        val action = DnsFilter.inspect(query, query.size, true, setOf("blocked.com"))
        assertTrue(action is DnsAction.Reply)
        val nx = (action as DnsAction.Reply).packet
        assertEquals("sub.blocked.com", action.domain)
        assertIpv4ReplyCommon(query, nx, 0x83.toByte(), 3)

        val q = DnsFilter.readQuestion(query, 20, query.size)!!
        val sf = DnsFilter.servfailReply(query, 20, 4, q)
        assertIpv4ReplyCommon(query, sf, 0x82.toByte(), 2)
    }

    private fun assertIpv4ReplyCommon(
        query: ByteArray,
        reply: ByteArray,
        expectedFlags2: Byte,
        expectedRcode: Int
    ) {
        assertTrue(reply.size >= 20 + 8 + 12)
        val ihl = (reply[0].toInt() and 0x0F) * 4
        assertEquals(20, ihl)
        assertEquals(4, (reply[0].toInt() ushr 4) and 0x0F)
        val total = ((reply[2].toInt() and 0xFF) shl 8) or (reply[3].toInt() and 0xFF)
        assertEquals(total, reply.size)
        assertEquals(DnsFilter.PROTO_UDP, reply[9].toInt() and 0xFF)
        assertEquals(0, DnsFilter.checksum(reply, ihl))
        assertTrue(reply[10] != 0.toByte() || reply[11] != 0.toByte())
        assertTrue((reply[8].toInt() and 0xFF) > 0)
        assertArrayEquals(query.copyOfRange(16, 20), reply.copyOfRange(12, 16))
        assertArrayEquals(query.copyOfRange(12, 16), reply.copyOfRange(16, 20))
        assertEquals(53, ((reply[20].toInt() and 0xFF) shl 8) or (reply[21].toInt() and 0xFF))
        assertEquals(
            (query[20].toInt() and 0xFF) shl 8 or (query[21].toInt() and 0xFF),
            (reply[22].toInt() and 0xFF) shl 8 or (reply[23].toInt() and 0xFF)
        )
        val udpLen = ((reply[24].toInt() and 0xFF) shl 8) or (reply[25].toInt() and 0xFF)
        assertEquals(reply.size - ihl, udpLen)
        assertTrue(udpChecksumValid4(reply, ihl, udpLen))

        val d = ihl + 8
        assertEquals(query[28], reply[d])
        assertEquals(query[29], reply[d + 1])
        assertEquals(0x81.toByte(), reply[d + 2])
        assertTrue((reply[d + 2].toInt() and 0x80) != 0)
        assertEquals(expectedFlags2, reply[d + 3])
        assertEquals(expectedRcode, reply[d + 3].toInt() and 0x0F)
        assertEquals(1, ((reply[d + 4].toInt() and 0xFF) shl 8) or (reply[d + 5].toInt() and 0xFF))
        val origQ = DnsFilter.readQuestion(query, 20, query.size)!!
        assertEquals(0, reply[d + 6].toInt() and 0xFF)
        assertEquals(0, reply[d + 7].toInt() and 0xFF)
        assertTrue(reply.size >= d + 12 + origQ.section.size)
        assertArrayEquals(origQ.section, reply.copyOfRange(d + 12, d + 12 + origQ.section.size))
    }

    @Test
    fun ipv6QueryParsesForwardsAndForwardReplySwapsAddressesWithValidChecksum() {
        val query = buildIpv6DnsQuery("example.org", txId = 0x4567, srcPort = 0xC0DE)
        val meta = DnsFilter.meta(query, query.size)
        assertNotNull(meta)
        assertEquals(6, meta!!.ver)
        assertEquals(40, meta.ipLen)
        assertEquals(DnsFilter.PROTO_UDP, meta.proto)

        val action = DnsFilter.inspect(query, query.size, true, setOf("youtube.com"))
        assertTrue(action is DnsAction.Forward)
        val fwd = action as DnsAction.Forward
        assertEquals(40, fwd.ipLen)
        assertEquals(6, fwd.ver)
        assertEquals("example.org", fwd.domain)
        assertArrayEquals(
            query.copyOfRange(48, query.size),
            fwd.payload
        )

        // Build an upstream DNS reply payload (DNS layer only)
        val replyDns = ByteArray(12 + fwd.question.section.size + 16)
        replyDns[0] = fwd.payload[0]
        replyDns[1] = fwd.payload[1]
        replyDns[2] = 0x81.toByte()
        replyDns[3] = 0x80.toByte()
        replyDns[5] = 1
        replyDns[7] = 1 // ANCOUNT=1
        System.arraycopy(fwd.question.section, 0, replyDns, 12, fwd.question.section.size)
        val a = 12 + fwd.question.section.size
        replyDns[a] = 0xC0.toByte(); replyDns[a + 1] = 0x0C
        replyDns[a + 3] = 1; replyDns[a + 5] = 1; replyDns[a + 9] = 60
        replyDns[a + 11] = 4
        replyDns[a + 12] = 1; replyDns[a + 13] = 2; replyDns[a + 14] = 3; replyDns[a + 15] = 4

        assertTrue(DnsFilter.isMatchingReply(fwd.payload, replyDns, fwd.question.section))

        val ipReply = DnsFilter.forwardReply(query, fwd.ipLen, fwd.ver, replyDns)
        assertEquals(40 + 8 + replyDns.size, ipReply.size)
        assertEquals(6, (ipReply[0].toInt() ushr 4) and 0x0F)
        val payloadLen = ((ipReply[4].toInt() and 0xFF) shl 8) or (ipReply[5].toInt() and 0xFF)
        assertEquals(ipReply.size - 40, payloadLen)
        assertEquals(17, ipReply[6].toInt() and 0xFF)
        assertArrayEquals(InetAddress.getByName("2001:4860:4860::8888").address, ipReply.copyOfRange(8, 24))
        assertArrayEquals(InetAddress.getByName("2001:db8::1").address, ipReply.copyOfRange(24, 40))
        assertEquals(53, ((ipReply[40].toInt() and 0xFF) shl 8) or (ipReply[41].toInt() and 0xFF))
        assertEquals(0xC0DE, ((ipReply[42].toInt() and 0xFF) shl 8) or (ipReply[43].toInt() and 0xFF))
        val udpLen = ((ipReply[44].toInt() and 0xFF) shl 8) or (ipReply[45].toInt() and 0xFF)
        assertEquals(8 + replyDns.size, udpLen)
        assertTrue(udpChecksumValid6(ipReply, 40, udpLen))
        assertArrayEquals(replyDns, ipReply.copyOfRange(48, ipReply.size))
    }

    @Test
    fun ipv6ExtensionHeaderParsesAtIpLen48AndReplyPreservesPayloadLength() {
        // Hop-by-hop options header: next header = 17 (UDP), hdr ext len = 0 (8 bytes total).
        val hopByHop = byteArrayOf(17, 0, 0, 0, 0, 0, 0, 0)
        val query = buildIpv6DnsQuery(
            "ext.example.net",
            txId = 0x7777,
            srcPort = 0x4444,
            nextHeader = 0,
            extraPayload = hopByHop
        )
        val meta = DnsFilter.meta(query, query.size)
        assertNotNull(meta)
        assertEquals(48, meta!!.ipLen)
        assertEquals(17, meta.proto)
        assertEquals(6, meta.ver)

        val action = DnsFilter.inspect(query, query.size, false, emptySet())
        assertTrue(action is DnsAction.Forward)
        val fwd = action as DnsAction.Forward
        assertEquals(48, fwd.ipLen)

        val replyDns = ByteArray(12 + fwd.question.section.size)
        replyDns[0] = fwd.payload[0]; replyDns[1] = fwd.payload[1]
        replyDns[2] = 0x81.toByte(); replyDns[3] = 0x80.toByte()
        replyDns[5] = 1
        System.arraycopy(fwd.question.section, 0, replyDns, 12, fwd.question.section.size)

        val ipReply = DnsFilter.forwardReply(query, 48, 6, replyDns)
        assertEquals(48 + 8 + replyDns.size, ipReply.size)
        val payloadLen = ((ipReply[4].toInt() and 0xFF) shl 8) or (ipReply[5].toInt() and 0xFF)
        assertEquals(ipReply.size - 40, payloadLen)
        assertEquals(0, ipReply[6].toInt() and 0xFF) // outer next header still hop-by-hop
        assertEquals(17, ipReply[40].toInt() and 0xFF) // hop-by-hop's next header is UDP
        assertEquals(53, ((ipReply[48].toInt() and 0xFF) shl 8) or (ipReply[49].toInt() and 0xFF))
        assertEquals(0x4444, ((ipReply[50].toInt() and 0xFF) shl 8) or (ipReply[51].toInt() and 0xFF))
        val udpLen = ((ipReply[52].toInt() and 0xFF) shl 8) or (ipReply[53].toInt() and 0xFF)
        assertEquals(8 + replyDns.size, udpLen)
        assertTrue(udpChecksumValid6(ipReply, 48, udpLen))

        // IPv6 NXDOMAIN with extension header should also work
        val nxAction = DnsFilter.inspect(query, query.size, true, setOf("example.net"))
        assertTrue(nxAction is DnsAction.Reply)
        val nx = (nxAction as DnsAction.Reply).packet
        assertEquals(ipReply.size, nx.size)
        assertEquals(nx.size - 40, ((nx[4].toInt() and 0xFF) shl 8) or (nx[5].toInt() and 0xFF))
        assertEquals(3, nx[48 + 8 + 3].toInt() and 0x0F)
        assertTrue(udpChecksumValid6(nx, 48, nx.size - 48))
    }

    @Test
    fun ipv6FragmentHeaderIsDropped() {
        // Fragment header: next header = 17 (UDP), reserved/offset/flags = 0, identification = 0x11223344
        val frag = byteArrayOf(17, 0, 0, 0, 0x11, 0x22, 0x33, 0x44)
        val query = buildIpv6DnsQuery("frag.example.org", nextHeader = 44, extraPayload = frag)
        assertEquals(DnsAction.Drop, DnsFilter.inspect(query, query.size, false, emptySet()))
        assertNull(DnsFilter.meta(query, query.size))

        // Non-initial fragment with UDP port fields missing (offset != 0)
        val nonFirstFrag = byteArrayOf(17, 0, 0, 8, 0x11, 0x22, 0x33, 0x44)
        val query2 = buildIpv6DnsQuery("frag2.example.org", nextHeader = 44, extraPayload = nonFirstFrag)
        assertEquals(DnsAction.Drop, DnsFilter.inspect(query2, query2.size, false, emptySet()))
    }

    @Test
    fun ipv4FragmentedQueryIsDropped() {
        val query = buildIpv4DnsQuery("frag.example.org")
        query[6] = 0x20 // More fragments flag
        assertTrue(DnsFilter.isFragment(query))
        assertEquals(DnsAction.Drop, DnsFilter.inspect(query, query.size, false, emptySet()))

        val query2 = buildIpv4DnsQuery("frag.example.org")
        query2[6] = 0x00
        query2[7] = 0x10 // non-zero fragment offset
        assertTrue(DnsFilter.isFragment(query2))
        assertEquals(DnsAction.Drop, DnsFilter.inspect(query2, query2.size, false, emptySet()))
    }

    @Test
    fun isMatchingReplyValidatesTxIdQrQuestionAndBounds() {
        val query = buildIpv4DnsQuery("match.example.com", txId = 0xABCD)
        val fwd = DnsFilter.inspect(query, query.size, false, emptySet()) as DnsAction.Forward
        val queryPayload = fwd.payload
        val questionSection = fwd.question.section

        val good = ByteArray(12 + questionSection.size)
        good[0] = queryPayload[0]; good[1] = queryPayload[1]
        good[2] = 0x81.toByte(); good[3] = 0x80.toByte()
        good[5] = 1
        System.arraycopy(questionSection, 0, good, 12, questionSection.size)
        assertTrue(DnsFilter.isMatchingReply(queryPayload, good, questionSection))

        // Wrong TXID
        val wrongTx = good.copyOf()
        wrongTx[1] = (wrongTx[1] + 1).toByte()
        assertFalse(DnsFilter.isMatchingReply(queryPayload, wrongTx, questionSection))

        // Query echoed back (QR = 0)
        val echoed = good.copyOf()
        echoed[2] = 0x01
        assertFalse(DnsFilter.isMatchingReply(queryPayload, echoed, questionSection))

        // QDCOUNT = 0
        val noQuestion = good.copyOf()
        noQuestion[5] = 0
        assertFalse(DnsFilter.isMatchingReply(queryPayload, noQuestion, questionSection))

        // Different question
        val otherQuery = buildIpv4DnsQuery("other.example.com", txId = 0xABCD)
        val otherFwd = DnsFilter.inspect(otherQuery, otherQuery.size, false, emptySet()) as DnsAction.Forward
        assertFalse(DnsFilter.isMatchingReply(queryPayload, otherFwd.payload, questionSection))
        assertFalse(DnsFilter.isMatchingReply(queryPayload, good, otherFwd.question.section))

        // Truncated replies
        assertFalse(DnsFilter.isMatchingReply(queryPayload, ByteArray(0), questionSection))
        assertFalse(DnsFilter.isMatchingReply(queryPayload, ByteArray(11), questionSection))
        assertFalse(
            DnsFilter.isMatchingReply(
                queryPayload,
                good.copyOf(12 + questionSection.size - 1),
                questionSection
            )
        )
        assertFalse(DnsFilter.isMatchingReply(byteArrayOf(0xAB.toByte()), good, questionSection))
    }

    @Test
    fun publicHelpersNeverThrowOnArbitraryShortOrCorruptInputs() {
        val random = Random(1234567L)
        for (trial in 0 until 5000) {
            val size = random.nextInt(80)
            val buf = ByteArray(size)
            random.nextBytes(buf)
            val n = if (trial % 5 == 0) size + random.nextInt(20) else random.nextInt(size + 1)
            val ipLenChoices = intArrayOf(-10, -1, 0, 1, 20, 28, 40, 48, 60, size, size + 1, Int.MAX_VALUE, Int.MIN_VALUE)
            val ipLen = ipLenChoices[random.nextInt(ipLenChoices.size)]
            val ver = intArrayOf(4, 6, 0, 5)[random.nextInt(4)]

            val meta = DnsFilter.meta(buf, n)
            if (meta != null) {
                assertTrue(meta.ipLen >= 20)
                assertTrue(n <= buf.size)
                assertTrue(meta.ipLen <= n - 28)
            }
            DnsFilter.version(buf)
            DnsFilter.headerLen(buf)
            DnsFilter.isFragment(buf)
            DnsFilter.dstPort(buf, ipLen)
            val end = DnsFilter.udpPacketEnd(buf, n, ipLen, ver)
            if (end != null) {
                assertTrue(end <= buf.size)
                assertTrue(end <= n)
            }
            val q = DnsFilter.readQuestion(buf, ipLen, n)
            DnsFilter.checksum(buf, n)
            DnsFilter.txIdMatches(buf, buf.copyOf(n.coerceIn(0, buf.size)))
            DnsFilter.isMatchingReply(buf, buf, q?.section ?: byteArrayOf(1, 2, 3))

            val question = q ?: DnsFilter.Question("x", byteArrayOf(1, 0, 0, 1, 0, 1))
            if (ipLen in 0..buf.size) {
                DnsFilter.nxdomainReply(buf, ipLen, ver, question)
                DnsFilter.servfailReply(buf, ipLen, ver, question)
                DnsFilter.forwardReply(buf, ipLen, ver, buf)
            }
        }
    }

    @Test
    fun randomAndMutatedPacketFuzzingNeverThrowsAndOnlyYieldsValidActions() {
        val random = Random(0x5EED1234L)
        val templates = listOf(
            buildIpv4DnsQuery("www.youtube.com", txId = 0x1111),
            buildIpv4DnsQuery("allowed.example.com", txId = 0x2222),
            buildIpv6DnsQuery("m.youtube.com", txId = 0x3333),
            buildIpv6DnsQuery(
                "sub.example.com",
                txId = 0x4444,
                nextHeader = 0,
                extraPayload = byteArrayOf(17, 0, 0, 0, 0, 0, 0, 0)
            ),
            buildIpv6DnsQuery(
                "frag.example.com",
                nextHeader = 44,
                extraPayload = byteArrayOf(17, 0, 0, 0, 0, 0, 0, 0)
            )
        )
        val blocked = setOf("youtube.com", "blocked.com")
        var forwardCount = 0
        var replyCount = 0

        for (i in 0 until 4000) {
            val buf: ByteArray
            if (i < 2000) {
                // 2000 purely random byte arrays of varying lengths 0..300 with random first nibble.
                val len = random.nextInt(301)
                buf = ByteArray(len)
                random.nextBytes(buf)
                if (buf.isNotEmpty()) {
                    buf[0] = (((random.nextInt(16)) shl 4) or (buf[0].toInt() and 0x0F)).toByte()
                }
            } else {
                // 2000 valid packets with random byte mutations.
                val base = templates[random.nextInt(templates.size)]
                buf = base.copyOf()
                val mutations = 1 + random.nextInt(8)
                repeat(mutations) {
                    val idx = random.nextInt(buf.size)
                    buf[idx] = random.nextInt(256).toByte()
                }
            }

            val lengths = intArrayOf(
                buf.size,
                if (buf.isEmpty()) 0 else random.nextInt(buf.size + 1),
                random.nextInt(buf.size + 60),
                -1,
                Int.MAX_VALUE
            )
            for (n in lengths) {
                val action = DnsFilter.inspect(buf, n, true, blocked)
                val meta = DnsFilter.meta(buf, n)
                when (action) {
                    DnsAction.Drop -> Unit
                    is DnsAction.Forward -> {
                        forwardCount++
                        assertWellFormedQueryAction(buf, n, action.ipLen, action.ver, meta)
                        assertTrue(action.payload.size >= 12 + action.question.section.size)
                        assertTrue(
                            action.payload.copyOfRange(12, 12 + action.question.section.size)
                                .contentEquals(action.question.section)
                        )
                        assertEquals(0, action.payload[2].toInt() and 0x80)
                    }
                    is DnsAction.Reply -> {
                        replyCount++
                        assertNotNull(meta)
                        assertTrue(action.packet.size >= meta!!.ipLen + 8 + 12)
                        assertTrue(action.domain.isNotEmpty())
                        if (meta.ver == 4) {
                            assertEquals(0, DnsFilter.checksum(action.packet, meta.ipLen))
                        }
                    }
                }
            }
        }
        // Sanity: mutated valid packets do produce forwards/replies, and pure random mostly drops.
        assertTrue(forwardCount > 0)
        assertTrue(replyCount > 0)
    }

    private fun assertWellFormedQueryAction(
        buf: ByteArray,
        n: Int,
        ipLen: Int,
        ver: Int,
        meta: DnsFilter.IpMeta?
    ) {
        assertNotNull(meta)
        assertEquals(ipLen, meta!!.ipLen)
        assertEquals(ver, meta.ver)
        assertEquals(DnsFilter.PROTO_UDP, meta.proto)
        assertEquals(DnsFilter.DNS_PORT, DnsFilter.dstPort(buf, ipLen))
        if (ver == 4) assertFalse(DnsFilter.isFragment(buf))
        val packetEnd = DnsFilter.udpPacketEnd(buf, n, ipLen, ver)
        assertNotNull(packetEnd)
        val q = DnsFilter.readQuestion(buf, ipLen, packetEnd!!)
        assertNotNull(q)
        assertEquals(0, buf[ipLen + 8 + 4].toInt() and 0xFF)
        assertEquals(1, buf[ipLen + 8 + 5].toInt() and 0xFF)
    }
}
