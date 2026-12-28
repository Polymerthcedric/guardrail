package dev.fidelco.guardrail.core

import java.util.Locale

sealed class DnsAction {
    data object Drop : DnsAction()
    data class Reply(val packet: ByteArray, val domain: String) : DnsAction()
    data class Forward(val payload: ByteArray, val domain: String, val ipLen: Int, val ver: Int, val question: DnsFilter.Question) : DnsAction()
}

object DnsFilter {

    const val PROTO_UDP = 17
    const val DNS_PORT = 53
    private const val RCODE_NXDOMAIN = 0x83
    private const val RCODE_SERVFAIL = 0x82

    class IpMeta(val ipLen: Int, val proto: Int, val ver: Int)
    class Question(val name: String, val section: ByteArray)

    fun inspect(
        buf: ByteArray,
        packetLength: Int,
        filterActive: Boolean,
        blockedDomains: Set<String>
    ): DnsAction {
        if (packetLength < 28 || packetLength > buf.size) return DnsAction.Drop
        val meta = meta(buf, packetLength) ?: return DnsAction.Drop
        if (meta.ver == 4 && isFragment(buf)) return DnsAction.Drop
        if (meta.proto != PROTO_UDP || dstPort(buf, meta.ipLen) != DNS_PORT) return DnsAction.Drop
        val packetEnd = udpPacketEnd(buf, packetLength, meta.ipLen, meta.ver) ?: return DnsAction.Drop
        val q = readQuestion(buf, meta.ipLen, packetEnd) ?: return DnsAction.Drop
        if (filterActive && FocusPolicyEngine.domainBlocked(q.name, blockedDomains)) {
            return DnsAction.Reply(nxdomainReply(buf, meta.ipLen, meta.ver, q), q.name)
        }
        val payload = buf.copyOfRange(meta.ipLen + 8, packetEnd)
        return DnsAction.Forward(payload, q.name, meta.ipLen, meta.ver, q)
    }

    fun version(buf: ByteArray): Int = if (buf.isEmpty()) 0 else (buf[0].toInt() ushr 4) and 0x0F

    fun headerLen(buf: ByteArray): Int = if (buf.isEmpty()) 0 else (buf[0].toInt() and 0x0F) * 4

    fun meta(buf: ByteArray, n: Int): IpMeta? {
        if (n > buf.size || n < 20) return null
        return when (version(buf)) {
            4 -> {
                val ihl = headerLen(buf)
                if (ihl < 20 || ihl > n - 28) {
                    null
                } else {
                    IpMeta(ihl, buf[9].toInt() and 0xFF, 4)
                }
            }
            6 -> {
                if (n < 40) return null
                var off = 40
                var nh = buf[6].toInt() and 0xFF
                while (nh == 0 || nh == 43 || nh == 51 ||
                    nh == 60 || nh == 135 || nh == 139 || nh == 140
                ) {
                    if (off > n - 2) return null
                    val nextNh = buf[off].toInt() and 0xFF
                    val units = buf[off + 1].toInt() and 0xFF
                    val step = if (nh == 51) (units + 2) * 4 else (units + 1) * 8
                    if (step <= 0 || step > n - off) return null
                    off += step
                    nh = nextNh
                }
                // Fragment header (44) is not chained past; fragments are dropped upstream.
                if (nh == 44 || off > n - 28) null else IpMeta(off, nh, 6)
            }
            else -> null
        }
    }

    fun isFragment(buf: ByteArray): Boolean {
        if (buf.size < 8) return false
        val offset = ((buf[6].toInt() and 0x1F) shl 8) or (buf[7].toInt() and 0xFF)
        return (buf[6].toInt() and 0x20) != 0 || offset != 0
    }

    fun dstPort(buf: ByteArray, ipLen: Int): Int {
        if (ipLen < 0 || ipLen > buf.size - 4) return -1
        return ((buf[ipLen + 2].toInt() and 0xFF) shl 8) or (buf[ipLen + 3].toInt() and 0xFF)
    }

    fun udpPacketEnd(buf: ByteArray, packetLength: Int, ipLen: Int, ver: Int): Int? {
        if (packetLength < 0 || packetLength > buf.size || ipLen < 0) return null
        if (ipLen > packetLength - 8) return null
        val ipPacketEnd = when (ver) {
            4 -> {
                if (packetLength < 20) return null
                ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            }
            6 -> {
                if (packetLength < 40) return null
                40 + (((buf[4].toInt() and 0xFF) shl 8) or (buf[5].toInt() and 0xFF))
            }
            else -> return null
        }
        if (ipPacketEnd > packetLength || ipPacketEnd > buf.size) return null
        if (ipPacketEnd < ipLen || ipPacketEnd - ipLen < 8) return null
        val udpLen = ((buf[ipLen + 4].toInt() and 0xFF) shl 8) or (buf[ipLen + 5].toInt() and 0xFF)
        if (udpLen < 25 || udpLen > ipPacketEnd - ipLen) return null
        return ipLen + udpLen
    }

    fun readQuestion(buf: ByteArray, ipLen: Int, packetLength: Int): Question? {
        if (packetLength < 0 || packetLength > buf.size || ipLen < 0) return null
        if (ipLen > packetLength - 20) return null
        val dnsStart = ipLen + 8
        if ((buf[dnsStart + 2].toInt() and 0x80) != 0) return null
        if ((buf[dnsStart + 4].toInt() and 0xFF) != 0 ||
            (buf[dnsStart + 5].toInt() and 0xFF) != 1
        ) return null
        var pos = ipLen + 20
        val sectionStart = pos
        val sb = StringBuilder()
        var terminated = false
        while (pos < packetLength) {
            val len = buf[pos].toInt() and 0xFF
            if (len == 0) {
                pos += 1
                terminated = true
                break
            }
            if ((len and 0xC0) == 0xC0 || len > 63) return null
            if (pos > packetLength - 1 - len) return null
            val label = String(buf, pos + 1, len, Charsets.UTF_8).lowercase(Locale.US)
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(label)
            pos += 1 + len
        }
        if (!terminated || pos > packetLength - 4 || sb.isEmpty()) return null
        val section = ByteArray(pos + 4 - sectionStart)
        System.arraycopy(buf, sectionStart, section, 0, section.size)
        return Question(sb.toString(), section)
    }

    fun txIdMatches(query: ByteArray, reply: ByteArray): Boolean =
        query.size >= 2 && reply.size >= 2 && query[0] == reply[0] && query[1] == reply[1]

    fun isMatchingReply(queryPayload: ByteArray, reply: ByteArray, questionSection: ByteArray): Boolean {
        if (queryPayload.size < 2) return false
        if (reply.size < 12 || reply.size - 12 < questionSection.size) return false
        if (!txIdMatches(queryPayload, reply)) return false
        if ((reply[2].toInt() and 0x80) == 0) return false
        val qdCount = ((reply[4].toInt() and 0xFF) shl 8) or (reply[5].toInt() and 0xFF)
        if (qdCount < 1) return false
        return reply.copyOfRange(12, 12 + questionSection.size).contentEquals(questionSection)
    }

    fun nxdomainReply(request: ByteArray, ipLen: Int, ver: Int, q: Question): ByteArray =
        statusReply(request, ipLen, ver, q, RCODE_NXDOMAIN)

    fun servfailReply(request: ByteArray, ipLen: Int, ver: Int, q: Question): ByteArray =
        statusReply(request, ipLen, ver, q, RCODE_SERVFAIL)

    private fun statusReply(request: ByteArray, ipLen: Int, ver: Int, q: Question, rcodeByte: Int): ByteArray {
        if (ipLen < 0 || ipLen > request.size - 28) return ByteArray(0)
        val dns = ByteArray(12 + q.section.size)
        dns[0] = request[ipLen + 8]
        dns[1] = request[ipLen + 9]
        dns[2] = 0x81.toByte()
        dns[3] = rcodeByte.toByte()
        dns[5] = 0x01
        System.arraycopy(q.section, 0, dns, 12, q.section.size)
        return buildReply(request, ipLen, ver, dns)
    }

    fun forwardReply(request: ByteArray, ipLen: Int, ver: Int, reply: ByteArray): ByteArray =
        buildReply(request, ipLen, ver, reply)

    private fun buildReply(request: ByteArray, ipLen: Int, ver: Int, payload: ByteArray): ByteArray {
        if (ipLen < 0 || ipLen > request.size - 28) return ByteArray(0)
        if (ver != 4 && ver != 6) return ByteArray(0)
        if (ver == 6 && ipLen < 40) return ByteArray(0)
        return if (ver == 4) buildReply4(request, ipLen, payload) else buildReply6(request, ipLen, payload)
    }

    private fun buildReply4(request: ByteArray, ipLen: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val total = ipLen + udpLen
        val out = ByteArray(total)
        System.arraycopy(request, 0, out, 0, ipLen)
        System.arraycopy(request, 16, out, 12, 4)
        System.arraycopy(request, 12, out, 16, 4)
        out[2] = ((total ushr 8) and 0xFF).toByte()
        out[3] = (total and 0xFF).toByte()
        out[8] = 64 // TTL
        out[10] = 0
        out[11] = 0
        val ipSum = checksum(out, ipLen)
        out[10] = ((ipSum ushr 8) and 0xFF).toByte()
        out[11] = (ipSum and 0xFF).toByte()
        val u = ipLen
        out[u] = ((DNS_PORT ushr 8) and 0xFF).toByte()
        out[u + 1] = (DNS_PORT and 0xFF).toByte()
        out[u + 2] = request[ipLen]
        out[u + 3] = request[ipLen + 1]
        out[u + 4] = ((udpLen ushr 8) and 0xFF).toByte()
        out[u + 5] = (udpLen and 0xFF).toByte()
        out[u + 6] = 0
        out[u + 7] = 0
        System.arraycopy(payload, 0, out, ipLen + 8, payload.size)
        val udpSum = udpChecksum4(out, ipLen, udpLen)
        out[u + 6] = ((udpSum ushr 8) and 0xFF).toByte()
        out[u + 7] = (udpSum and 0xFF).toByte()
        return out
    }

    private fun buildReply6(request: ByteArray, ipLen: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val total = ipLen + udpLen
        val out = ByteArray(total)
        System.arraycopy(request, 0, out, 0, ipLen)
        System.arraycopy(request, 24, out, 8, 16)
        System.arraycopy(request, 8, out, 24, 16)
        val payloadLen = total - 40
        out[4] = ((payloadLen ushr 8) and 0xFF).toByte()
        out[5] = (payloadLen and 0xFF).toByte()
        val u = ipLen
        out[u] = 0
        out[u + 1] = DNS_PORT.toByte()
        out[u + 2] = request[ipLen]
        out[u + 3] = request[ipLen + 1]
        out[u + 4] = ((udpLen ushr 8) and 0xFF).toByte()
        out[u + 5] = (udpLen and 0xFF).toByte()
        out[u + 6] = 0
        out[u + 7] = 0
        System.arraycopy(payload, 0, out, ipLen + 8, payload.size)
        val udpSum = udpChecksum6(out, ipLen, udpLen)
        out[u + 6] = ((udpSum ushr 8) and 0xFF).toByte()
        out[u + 7] = (udpSum and 0xFF).toByte()
        return out
    }

    fun checksum(data: ByteArray, length: Int): Int {
        val len = minOf(length, data.size)
        if (len <= 0) return 0xFFFF
        var sum = 0
        var i = 0
        while (i + 1 < len) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < len) sum += (data[i].toInt() and 0xFF) shl 8
        while (sum ushr 16 != 0) sum = (sum and 0xFFFF) + (sum ushr 16)
        return sum.inv() and 0xFFFF
    }

    private fun udpChecksum4(pkt: ByteArray, ipLen: Int, udpLen: Int): Int {
        var sum = 0L
        var i = 12
        while (i < 20) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += PROTO_UDP
        sum += udpLen
        return finishUdpChecksum(sum, pkt, ipLen, udpLen)
    }

    private fun udpChecksum6(pkt: ByteArray, ipLen: Int, udpLen: Int): Int {
        var sum = 0L
        var i = 8
        while (i < 40) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        sum += PROTO_UDP
        sum += udpLen
        return finishUdpChecksum(sum, pkt, ipLen, udpLen)
    }

    private fun finishUdpChecksum(initial: Long, pkt: ByteArray, ipLen: Int, udpLen: Int): Int {
        var sum = initial
        var i = ipLen
        val end = ipLen + udpLen
        while (i + 1 < end) {
            sum += ((pkt[i].toInt() and 0xFF) shl 8) or (pkt[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) sum += (pkt[i].toInt() and 0xFF) shl 8
        var s = ((sum and 0xFFFF) + (sum ushr 16)).toInt()
        s = (s and 0xFFFF) + (s ushr 16)
        val csum = s.inv() and 0xFFFF
        // RFC 768: a computed checksum of 0x0000 is transmitted as 0xFFFF.
        return if (csum == 0) 0xFFFF else csum
    }
}
