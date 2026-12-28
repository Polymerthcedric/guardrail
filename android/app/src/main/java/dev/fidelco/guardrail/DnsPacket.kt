package dev.fidelco.guardrail

import dev.fidelco.guardrail.core.DnsFilter

/**
 * Compatibility wrapper around the pure-Kotlin [DnsFilter].
 */
object DnsPacket {
    const val PROTO_UDP = DnsFilter.PROTO_UDP
    const val DNS_PORT = DnsFilter.DNS_PORT

    fun meta(buf: ByteArray, n: Int) = DnsFilter.meta(buf, n)
    fun isFragment(buf: ByteArray) = DnsFilter.isFragment(buf)
    fun dstPort(buf: ByteArray, ipLen: Int) = DnsFilter.dstPort(buf, ipLen)
    fun udpPacketEnd(buf: ByteArray, packetLength: Int, ipLen: Int, ver: Int) =
        DnsFilter.udpPacketEnd(buf, packetLength, ipLen, ver)
    fun readQuestion(buf: ByteArray, ipLen: Int, packetLength: Int) =
        DnsFilter.readQuestion(buf, ipLen, packetLength)
    fun txIdMatches(query: ByteArray, reply: ByteArray) = DnsFilter.txIdMatches(query, reply)
    fun isMatchingReply(queryPayload: ByteArray, reply: ByteArray, questionSection: ByteArray) =
        DnsFilter.isMatchingReply(queryPayload, reply, questionSection)
    fun nxdomainReply(request: ByteArray, ipLen: Int, ver: Int, q: DnsFilter.Question) =
        DnsFilter.nxdomainReply(request, ipLen, ver, q)
    fun servfailReply(request: ByteArray, ipLen: Int, ver: Int, q: DnsFilter.Question) =
        DnsFilter.servfailReply(request, ipLen, ver, q)
    fun forwardReply(request: ByteArray, ipLen: Int, ver: Int, reply: ByteArray) =
        DnsFilter.forwardReply(request, ipLen, ver, reply)
    fun checksum(data: ByteArray, length: Int) = DnsFilter.checksum(data, length)
}
