package com.p2parcade.app.net

import java.nio.ByteBuffer

data class MatchInfo(
    val sessionId: Long,
    val role: Int, // 1 = Host (P1), 2 = Guest (P2)
    val peerCode: String,
    val peerName: String,
    val peerUdp: String,
    val serverHost: String,
    val relayUdpPort: Int,
    val romHash: String
)

object UdpProtocol {
    const val MAGIC0: Byte = 0x50 // 'P'
    const val MAGIC1: Byte = 0x32 // '2'

    const val PKT_PROBE: Byte = 0x01
    const val PKT_PROBE_ACK: Byte = 0x02
    const val PKT_PUNCH: Byte = 0x03
    const val PKT_PUNCH_ACK: Byte = 0x04
    const val PKT_INPUT: Byte = 0x05
    const val PKT_PING: Byte = 0x06
    const val PKT_PONG: Byte = 0x07
    const val PKT_RELAY_WRAP: Byte = 0x10

    fun buildProbe(token: String): ByteArray {
        val tb = token.toByteArray(Charsets.US_ASCII)
        val bb = ByteBuffer.allocate(3 + tb.size)
        bb.put(MAGIC0).put(MAGIC1).put(PKT_PROBE).put(tb)
        return bb.array()
    }

    fun buildPunch(type: Byte, sessionId: Long, role: Int): ByteArray {
        val bb = ByteBuffer.allocate(8)
        bb.put(MAGIC0).put(MAGIC1).put(type)
        bb.putInt(sessionId.toInt())
        bb.put(role.toByte())
        return bb.array()
    }

    /**
     * [2B magic][1B PKT_INPUT][4B sessionId][1B role][4B frame][2B currentMask][1B histCount][histCount*2B]
     */
    fun buildInput(sessionId: Long, role: Int, frame: Int, currentMask: Int, history: IntArray): ByteArray {
        val count = history.size.coerceAtMost(4)
        val bb = ByteBuffer.allocate(15 + count * 2)
        bb.put(MAGIC0).put(MAGIC1).put(PKT_INPUT)
        bb.putInt(sessionId.toInt())
        bb.put(role.toByte())
        bb.putInt(frame)
        bb.putShort(currentMask.toShort())
        bb.put(count.toByte())
        for (i in 0 until count) {
            bb.putShort(history[i].toShort())
        }
        return bb.array()
    }

    fun buildPingPong(type: Byte, sessionId: Long, timestampMs: Long): ByteArray {
        val bb = ByteBuffer.allocate(15)
        bb.put(MAGIC0).put(MAGIC1).put(type)
        bb.putInt(sessionId.toInt())
        bb.putLong(timestampMs)
        return bb.array()
    }

    fun wrapRelay(sessionId: Long, senderRole: Int, inner: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(8 + inner.size)
        bb.put(MAGIC0).put(MAGIC1).put(PKT_RELAY_WRAP)
        bb.putInt(sessionId.toInt())
        bb.put(senderRole.toByte())
        bb.put(inner)
        return bb.array()
    }
}
