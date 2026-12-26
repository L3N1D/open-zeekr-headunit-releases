package com.lenid.zoh.dex.transport

import android.util.Log
import android.view.Surface
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.ServerSocket
import java.io.EOFException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One session with the source discovered on an already formed Wi-Fi Direct group. */
internal class DexStreamReceiver(
    private val peer: InetAddress,
    private val port: Int,
    private val surface: Surface,
    private val onStatus: (String) -> Unit,
    private val onVideoSize: (Int, Int) -> Unit = { _, _ -> },
) : Closeable {
    private val lock = Any()
    @Volatile private var closed = false
    @Volatile private var audioEnabled = false
    @Volatile private var shown = false
    @Volatile private var mediaFailure: Exception? = null
    private var started = false
    private var control: Socket? = null
    private var media: MediaPorts? = null

    fun setAudioEnabled(enabled: Boolean) { audioEnabled = enabled }

    fun start(local: InetAddress) {
        synchronized(lock) {
            if (started || closed) return
            started = true
        }
        thread(name = "DeX RTSP") {
            var mediaThread: Thread? = null
            var end = "CLOSED"
            try {
                check(!closed)
                require(local is Inet4Address && peer is Inet4Address && port in 1..65535)
                require(!local.isAnyLocalAddress && !local.isLoopbackAddress && !peer.isLoopbackAddress &&
                    !peer.isMulticastAddress && !peer.isAnyLocalAddress && peer != local)
                // Reject a stale interface IP from a group that has already disappeared.
                require(NetworkInterface.getByInetAddress(local)?.isUp == true)
                emit("CONNECTING")
                val socket = Socket()
                synchronized(lock) {
                    if (closed) { socket.close(); return@thread }
                    control = socket
                }
                socket.bind(InetSocketAddress(local, 0))
                socket.connect(InetSocketAddress(peer, port), 8_000)
                socket.soTimeout = 12_000
                val ports = MediaPorts.open(local)
                synchronized(lock) {
                    if (closed) { ports.close(); return@thread }
                    media = ports
                }
                emit("NEGOTIATING")
                val wfd = WfdSession("rtsp://${peer.hostAddress}:$port", ports.rtp.localPort, ports::prepareTcp) { remoteRtp, remoteRtcp ->
                    socket.soTimeout = 65_000
                    mediaThread = thread(name = "DeX RTP") {
                        try {
                            play(ports, remoteRtp, remoteRtcp)
                        } catch (e: Exception) {
                            if (!closed && !ports.rtp.isClosed) {
                                mediaFailure = e
                                socket.close()
                            }
                        }
                    }
                }
                wfd.run(socket.getInputStream(), socket.getOutputStream())
            } catch (e: WfdSession.ProtectedContent) {
                end = "PROTECTED_CONTENT"
            } catch (e: Exception) {
                if (!closed) {
                    end = "ERROR"
                    Log.w("DexStreamReceiver", "WFD session ended", mediaFailure ?: e)
                }
            } finally {
                synchronized(lock) { media?.close(); control?.close() }
                mediaThread?.join()
                if (!closed) onStatus(end)
            }
        }
    }

    private fun play(ports: MediaPorts, remoteRtp: Int?, remoteRtcp: Int?) {
        val playback = WfdPlayback(surface, { audioEnabled && !closed }, { shown = true; emit("PLAYING") }, onVideoSize)
        try {
            ports.rtp.soTimeout = 25
            ports.rtp.receiveBufferSize = 1 shl 20
            val media = WfdMedia(playback::sample)
            val tcpInput = ports.acceptTcp(peer)?.getInputStream()
            val framed = Rfc4571()
            val packet = DatagramPacket(ByteArray(8192), 8192)
            val start = System.nanoTime()
            var lastPacket = start
            var lastReport = start
            var expectedPort = remoteRtp
            var previousSequence = 0L
            var previousLost = 0L
            val receiverSsrc = java.util.Random().nextInt()
            while (!closed && !ports.rtp.isClosed) {
                try {
                    if (tcpInput == null) {
                        packet.length = packet.data.size
                        ports.rtp.receive(packet)
                        if (packet.address == peer && (expectedPort == null || packet.port == expectedPort)
                            && media.receive(packet.data, packet.length)) {
                            expectedPort = packet.port
                            lastPacket = System.nanoTime()
                        }
                    } else {
                        val count = tcpInput.read(packet.data)
                        if (count < 0) throw EOFException("Source closed the RTP stream")
                        framed.feed(packet.data, count) { data, size ->
                            if (media.receive(data, size)) lastPacket = System.nanoTime()
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Drain output and apply focus loss even while the desktop picture is static.
                }
                playback.drain()
                val now = System.nanoTime()
                if ((!shown && now-start > TimeUnit.SECONDS.toNanos(20)) ||
                    now-lastPacket > TimeUnit.SECONDS.toNanos(60)) throw IOException("WFD media timed out")
                val reportPort = remoteRtcp ?: expectedPort?.takeIf { it < 65535 }?.plus(1)
                val ssrc = media.ssrc
                if (tcpInput == null && reportPort != null && ssrc != null && now-lastReport >= TimeUnit.SECONDS.toNanos(1)) {
                    val count = media.extendedSequence - previousSequence
                    val fraction = if (count > 0) minOf(255L, (media.lost-previousLost)*256/count).toInt() else 0
                    val report = ByteBuffer.allocate(32).put(0x81.toByte()).put(201.toByte()).putShort(7)
                        .putInt(receiverSsrc).putInt(ssrc).putInt((fraction shl 24) or minOf(media.lost,0x7fffffL).toInt())
                        .putInt(media.extendedSequence.toInt()).array()
                    ports.rtcp.send(DatagramPacket(report, report.size, peer, reportPort))
                    previousSequence = media.extendedSequence
                    previousLost = media.lost
                    lastReport = now
                }
            }
        } finally {
            playback.close()
        }
    }

    private fun emit(status: String) { if (!closed) onStatus(status) }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            audioEnabled = false
            media?.close()
            control?.close()
        }
    }

    private class MediaPorts(val rtp: DatagramSocket, val rtcp: DatagramSocket) : Closeable {
        @Volatile private var listener: ServerSocket? = null
        private var connected: Socket? = null

        @Synchronized fun prepareTcp() {
            if (rtp.isClosed) throw IOException("Media session closed")
            listener = ServerSocket(rtp.localPort, 2, rtp.localAddress)
        }

        fun acceptTcp(peer: InetAddress): Socket? {
            val server = listener ?: return null
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12)
            while (true) {
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0) throw SocketTimeoutException("No RTP connection from source")
                server.soTimeout = remaining.toInt()
                val socket = server.accept()
                synchronized(this) {
                    if (socket.inetAddress == peer && !rtp.isClosed) {
                        connected = socket
                        socket.soTimeout = 25
                        return socket
                    }
                }
                socket.close()
            }
        }

        @Synchronized override fun close() {
            rtp.close()
            rtcp.close()
            listener?.close()
            connected?.close()
        }

        companion object {
            fun open(local: InetAddress): MediaPorts {
                // Both ports must already be reserved when we advertise the pair in M3.
                for (port in 19000..19062 step 2) {
                    val first = try { DatagramSocket(InetSocketAddress(local, port)) } catch (_: java.net.BindException) { continue }
                    try {
                        return MediaPorts(first, DatagramSocket(InetSocketAddress(local, port+1)))
                    } catch (_: java.net.BindException) { first.close() }
                    catch (e: Exception) { first.close(); throw e }
                }
                throw IOException("No free Wi-Fi Direct RTP/RTCP port pair")
            }
        }
    }
}
