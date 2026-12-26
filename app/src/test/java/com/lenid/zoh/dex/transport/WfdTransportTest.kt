package com.lenid.zoh.dex.transport

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class WfdTransportTest {
    private val source = "rtsp://192.168.49.1:7236"
    private fun req(method: String, seq: Int, body: String = "") =
        "$method * RTSP/1.0\r\nCSeq: $seq\r\nContent-Length: ${body.toByteArray().size}\r\n\r\n$body"

    @Test fun fragmentedHandshakeNegotiatesMediaAndHonorsTeardown() {
        val script = req("OPTIONS", 51) + "RTSP/1.0 200 OK\r\nCSeq: 1\r\n\r\n" +
            req("GET_PARAMETER", 52, "wfd_video_formats\r\nwfd_client_rtp_ports\r\nwfd_content_protection\r\n") +
            req("SET_PARAMETER", 53, "wfd_presentation_URL: $source/wfd1.0/streamid=7 none\r\n") +
            req("SET_PARAMETER", 54, "wfd_trigger_method: SETUP\r\n") +
            "RTSP/1.0 200 OK\r\nCSeq: 2\r\nSession: 123abc;timeout=30\r\nTransport: RTP/AVP/UDP;unicast;server_port=30000-30005\r\n\r\n" +
            "RTSP/1.0 200 OK\r\nCSeq: 3\r\n\r\n" + req("GET_PARAMETER", 55) + req("TEARDOWN", 56)
        val wire = script.byteInputStream()
        val fragmented = object : InputStream() {
            override fun read() = wire.read()
            override fun read(b: ByteArray, off: Int, len: Int) = wire.read(b, off, minOf(3, len))
        }
        val negotiated = mutableListOf<Pair<Int?,Int?>>()
        val output = ByteArrayOutputStream()
        WfdSession(source, 19002) { a,b -> negotiated.add(a to b) }.run(fragmented, output)
        assertEquals(listOf(30000 to 30005), negotiated)
        val reply = output.toString("UTF-8")
        assertTrue(reply.contains("wfd_content_protection: none\r\n"))
        assertTrue(reply.contains("SETUP $source/wfd1.0/streamid=7 RTSP/1.0"))
        assertTrue(reply.contains("client_port=19002-19003"))
        assertTrue(reply.contains("PLAY $source/wfd1.0/streamid=7 RTSP/1.0\r\nCSeq: 3\r\nSession: 123abc"))
        assertTrue(reply.endsWith("CSeq: 56\r\n\r\n"))
    }

    @Test fun oversizedOrProtectedSessionDoesNotStartPlayback() {
        fun run(text: String): Exception {
            return try {
                WfdSession(source, 19000) { _,_ -> fail() }.run(text.byteInputStream(), ByteArrayOutputStream())
                throw AssertionError("Expected failure")
            } catch (e: IOException) { e }
        }
        assertTrue(run("SET_PARAMETER * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 2147483647\r\n\r\n").message.orEmpty().contains("Content-Length"))
        assertTrue(run(req("SET_PARAMETER", 1, "wfd_content_protection: HDCP2.1 port=1234\r\n")) is WfdSession.ProtectedContent)
    }


    @Test fun tcpTransportListensBeforeSetupAndReassemblesFragmentedRtp() {
        var listening = false
        var playing = false
        val received = ByteArrayOutputStream()
        val script = req("OPTIONS", 51) +
            req("SET_PARAMETER", 53, "wfd_sec_rtp_transport: TCP\r\n") +
            req("SET_PARAMETER", 54, "wfd_trigger_method: SETUP\r\n") +
            "RTSP/1.0 200 OK\r\nCSeq: 2\r\nSession: s3\r\nTransport: RTP/AVP/TCP;unicast\r\n\r\n" +
            "RTSP/1.0 200 OK\r\nCSeq: 3\r\n\r\n" + req("TEARDOWN", 56)
        WfdSession(source, 19002, { listening = true }) { _,_ -> assertTrue(listening); playing = true }
            .run(script.byteInputStream(), received)
        assertTrue(playing)
        assertTrue(received.toString("UTF-8").contains("RTP/AVP/TCP;unicast;client_port=19002"))
        val split = Rfc4571()
        val results = mutableListOf<List<Byte>>()
        for (one in byteArrayOf(0,0,0,3,1,2,3,0,1,8)) {
            split.feed(byteArrayOf(one), 1) { data, n -> results += data.copyOf(n).toList() }
        }
        assertEquals(listOf(listOf<Byte>(1,2,3), listOf<Byte>(8)), results)
    }

    private fun ts(pid: Int, payload: ByteArray, start: Boolean = true): ByteArray {
        require(payload.size in 1..182)
        val d = ByteArray(188) { -1 }
        d[0] = 0x47
        d[1] = ((if (start) 0x40 else 0) or (pid shr 8)).toByte()
        d[2] = pid.toByte()
        d[3] = 0x30
        d[4] = (183-payload.size).toByte()
        d[5] = 0
        payload.copyInto(d, 188-payload.size)
        return d
    }
    private fun rtp(seq: Int, vararg packets: ByteArray): ByteArray {
        val out = ByteArray(12+188*packets.size)
        out[0] = 0x80.toByte()
        out[1] = 33
        out[2] = (seq shr 8).toByte()
        out[3] = seq.toByte()
        out[11] = 1
        packets.forEachIndexed { i, data -> data.copyInto(out, 12+188*i) }
        return out
    }
    private val pat = byteArrayOf(0,0,0xb0.toByte(),13,0,1,0xc1.toByte(),0,0,0,1,0xe1.toByte(),0,0,0,0,0)
    private val pmt = byteArrayOf(0,2,0xb0.toByte(),23,0,1,0xc1.toByte(),0,0,0xe1.toByte(),1,0xf0.toByte(),0,
        0x1b,0xe1.toByte(),1,0xf0.toByte(),0,0x83.toByte(),0xe1.toByte(),2,0xf0.toByte(),0,0,0,0,0)
    private fun pes(content: ByteArray, size: Int = content.size) =
        byteArrayOf(0,0,1,0xe0.toByte(),0,(size+3).toByte(),0x80.toByte(),0,0) + content

    @Test fun rtpYieldsNegotiatedVideoAndLpcmAndDiscardsIncompleteFrameOnLoss() {
        val outputs = mutableListOf<Pair<Int,List<Byte>>>()
        val media = WfdMedia { type, bytes, offset,_ -> outputs += type to bytes.copyOfRange(offset,bytes.size).toList() }
        fun send(p: ByteArray) = media.receive(p,p.size)
        assertTrue(send(rtp(65534,ts(0,pat),ts(256,pmt),ts(257,pes(byteArrayOf(5), 10)))))
        assertTrue(send(rtp(0,ts(257,byteArrayOf(6,7),false),ts(258,pes(byteArrayOf(1,2))),ts(257,pes(byteArrayOf(8,9))))))
        assertFalse(send(rtp(0,ts(257,pes(byteArrayOf(3))))))
        assertEquals(listOf(0x83 to listOf<Byte>(1,2),0x1b to listOf<Byte>(8,9)),outputs)
        assertEquals(1L,media.lost)
        assertEquals(65536L,media.extendedSequence)
    }
}
