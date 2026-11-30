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
 * Handles P2P UDP hole-punching, automatic Relay fallback for symmetric NAT,
 * RTT ping measurement, and redundant 60fps arcade input exchange.
 */
class P2PNetplayEngine(
    private val match: MatchInfo,
    private val socket: DatagramSocket
) {
    enum class TransportMode { PUNCHING, DIRECT_P2P, RELAY_FALLBACK }

    @Volatile var mode: TransportMode = TransportMode.PUNCHING
        private set

    val rttMs = AtomicInteger(-1)
    private val running = AtomicBoolean(false)

    private var peerAddress: InetSocketAddress? = null
    private lateinit var relayAddress: InetSocketAddress

    // Frame -> 16-bit input mask received from remote peer
    private val remoteInputs = ConcurrentHashMap<Int, Int>()
    private val localHistory = IntArray(4)

    fun start() {
        if (!running.compareAndSet(false, true)) return

        relayAddress = InetSocketAddress(InetAddress.getByName(match.serverHost), match.relayUdpPort)
        peerAddress = parseEndpoint(match.peerUdp)

        // Receiver loop
        Thread { receiveLoop() }.start()

        // Hole-punch + RTT Ping loop
        Thread { punchAndPingLoop() }.start()
    }

    fun stop() {
        running.set(false)
    }

    fun sendLocalInput(frame: Int, inputMask: Int) {
        val pkt = UdpProtocol.buildInput(match.sessionId, match.role, frame, inputMask, localHistory)
        // Shift redundancy history (last 4 frames)
        for (i in localHistory.size - 1 downTo 1) {
            localHistory[i] = localHistory[i - 1]
        }
        localHistory[0] = inputMask
        sendPacket(pkt)
    }

    fun getConfirmedRemoteInput(frame: Int): Int? {
        return remoteInputs[frame]
    }

    fun getRemoteInput(frame: Int, fallback: Int): Int {
        return remoteInputs[frame] ?: fallback
    }

    private fun sendPacket(inner: ByteArray) {
        try {
            val target = peerAddress
            if (mode == TransportMode.DIRECT_P2P && target != null) {
                socket.send(DatagramPacket(inner, inner.size, target))
            } else if (mode == TransportMode.RELAY_FALLBACK || target == null) {
                val wrapped = UdpProtocol.wrapRelay(match.sessionId, match.role, inner)
                socket.send(DatagramPacket(wrapped, wrapped.size, relayAddress))
            } else {
                // During punching, send via relay too so inputs don't stall
                val wrapped = UdpProtocol.wrapRelay(match.sessionId, match.role, inner)
                socket.send(DatagramPacket(wrapped, wrapped.size, relayAddress))
            }
        } catch (_: Exception) {
        }
    }

    private fun punchAndPingLoop() {
        val punchStart = System.currentTimeMillis()
        while (running.get()) {
            try {
                if (mode == TransportMode.PUNCHING) {
                    val target = peerAddress
                    if (target != null) {
                        val punch = UdpProtocol.buildPunch(UdpProtocol.PKT_PUNCH, match.sessionId, match.role)
                        socket.send(DatagramPacket(punch, punch.size, target))
                    }
                    if (System.currentTimeMillis() - punchStart > 2500L) {
                        mode = TransportMode.RELAY_FALLBACK
                    }
                    Thread.sleep(120)
                } else {
                    val ping = UdpProtocol.buildPingPong(UdpProtocol.PKT_PING, match.sessionId, System.currentTimeMillis())
                    sendPacket(ping)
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
                                sendPacket(pong)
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
