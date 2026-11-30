package com.p2parcade.app.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure P2P UDP netplay engine.
 * Once matched via the signaling server, 100% of punch, input, and ping traffic
 * flows directly peer-to-peer between the two devices — zero server bandwidth used.
 */
class P2PNetplayEngine(
    private val match: MatchInfo,
    private val socket: DatagramSocket
) {
    enum class TransportMode { PUNCHING, DIRECT_P2P }

    @Volatile var mode: TransportMode = TransportMode.PUNCHING
        private set

    val rttMs = AtomicInteger(-1)
    private val running = AtomicBoolean(false)

    @Volatile private var peerAddress: InetSocketAddress? = null

    // Frame -> 16-bit input mask received from remote peer
    private val remoteInputs = ConcurrentHashMap<Int, Int>()
    private val localHistory = IntArray(4)

    fun start() {
        if (!running.compareAndSet(false, true)) return

        peerAddress = parseEndpoint(match.peerUdp)

        // Receiver loop
        Thread { receiveLoop() }.start()

        // Direct UDP hole-punch + RTT Ping loop
        Thread { punchAndPingLoop() }.start()
    }

    fun stop() {
        running.set(false)
    }

    fun sendLocalInput(frame: Int, inputMask: Int) {
        val pkt = UdpProtocol.buildInput(match.sessionId, match.role, frame, inputMask, localHistory)
        for (i in localHistory.size - 1 downTo 1) {
            localHistory[i] = localHistory[i - 1]
        }
        localHistory[0] = inputMask
        sendDirect(pkt)
    }

    fun getConfirmedRemoteInput(frame: Int): Int? {
        return remoteInputs[frame]
    }

    fun getRemoteInput(frame: Int, fallback: Int): Int {
        return remoteInputs[frame] ?: fallback
    }

    private fun sendDirect(payload: ByteArray) {
        val target = peerAddress ?: return
        try {
            socket.send(DatagramPacket(payload, payload.size, target))
        } catch (_: Exception) {
        }
    }

    private fun punchAndPingLoop() {
        while (running.get()) {
            try {
                if (mode == TransportMode.PUNCHING) {
                    val punch = UdpProtocol.buildPunch(UdpProtocol.PKT_PUNCH, match.sessionId, match.role)
                    sendDirect(punch)
                    Thread.sleep(100)
                } else {
                    val ping = UdpProtocol.buildPingPong(UdpProtocol.PKT_PING, match.sessionId, System.currentTimeMillis())
                    sendDirect(ping)
                    Thread.sleep(1000)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(1024)
        while (running.get()) {
            try {
                val dp = DatagramPacket(buf, buf.size)
                socket.receive(dp)
                if (dp.length < 3 || buf[0] != UdpProtocol.MAGIC0 || buf[1] != UdpProtocol.MAGIC1) {
                    continue
                }
                val bb = ByteBuffer.wrap(buf, 0, dp.length)
                bb.position(2)
                when (bb.get()) {
                    UdpProtocol.PKT_PUNCH -> {
                        if (dp.length >= 8) {
                            val sid = bb.int.toLong() and 0xFFFFFFFFL
                            if (sid == match.sessionId) {
                                peerAddress = InetSocketAddress(dp.address, dp.port)
                                mode = TransportMode.DIRECT_P2P
                                val ack = UdpProtocol.buildPunch(UdpProtocol.PKT_PUNCH_ACK, match.sessionId, match.role)
                                socket.send(DatagramPacket(ack, ack.size, dp.address, dp.port))
                            }
                        }
                    }

                    UdpProtocol.PKT_PUNCH_ACK -> {
                        if (dp.length >= 8) {
                            val sid = bb.int.toLong() and 0xFFFFFFFFL
                            if (sid == match.sessionId) {
                                peerAddress = InetSocketAddress(dp.address, dp.port)
                                mode = TransportMode.DIRECT_P2P
                            }
                        }
                    }

                    UdpProtocol.PKT_INPUT -> {
                        if (dp.length >= 15) {
                            val sid = bb.int.toLong() and 0xFFFFFFFFL
                            val senderRole = bb.get().toInt()
                            if (sid == match.sessionId && senderRole != match.role) {
                                peerAddress = InetSocketAddress(dp.address, dp.port)
                                mode = TransportMode.DIRECT_P2P
                                val frame = bb.int
                                val mask = bb.short.toInt() and 0xFFFF
                                val histCount = bb.get().toInt() and 0xFF
                                remoteInputs[frame] = mask
                                for (i in 0 until histCount) {
                                    if (bb.remaining() >= 2) {
                                        val prevMask = bb.short.toInt() and 0xFFFF
                                        remoteInputs.putIfAbsent(frame - 1 - i, prevMask)
                                    }
                                }
                            }
                        }
                    }

                    UdpProtocol.PKT_PING -> {
                        if (dp.length >= 15) {
                            val sid = bb.int.toLong() and 0xFFFFFFFFL
                            val ts = bb.long
                            if (sid == match.sessionId) {
                                val pong = UdpProtocol.buildPingPong(UdpProtocol.PKT_PONG, match.sessionId, ts)
                                sendDirect(pong)
                            }
                        }
                    }

                    UdpProtocol.PKT_PONG -> {
                        if (dp.length >= 15) {
                            val sid = bb.int.toLong() and 0xFFFFFFFFL
                            val ts = bb.long
                            if (sid == match.sessionId) {
                                val rtt = (System.currentTimeMillis() - ts).toInt().coerceAtLeast(0)
                                rttMs.set(rtt)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun parseEndpoint(endpoint: String): InetSocketAddress? {
        if (endpoint.isBlank() || !endpoint.contains(":")) return null
        return try {
            val idx = endpoint.lastIndexOf(':')
            val host = endpoint.substring(0, idx)
            val port = endpoint.substring(idx + 1).toInt()
            InetSocketAddress(InetAddress.getByName(host), port)
        } catch (_: Exception) {
            null
        }
    }
}
