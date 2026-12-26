package com.lenid.zoh.dex.transport

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/** The phone is the RTSP server. Both ends send requests on the same connection. */
internal class WfdSession(
    private val sourceUri: String,
    private val rtpPort: Int,
    private val prepareTcp: (() -> Unit)? = null,
    private val onPlay: (sourceRtpPort: Int?, sourceRtcpPort: Int?) -> Unit,
) {
    class ProtectedContent : IOException("The source requested protected content")
    private var presentationUri = "$sourceUri/wfd1.0/streamid=0"
    private var session = ""
    private var tcpMedia = false
    private var nextSeq = 0
    private var phase = Phase.OPTIONS
    private var remotePorts: Pair<Int?, Int?> = null to null
    private enum class Phase { OPTIONS, PARAMETERS, SETUP, PLAY, STREAMING }

    fun run(input: InputStream, output: OutputStream) {
        val parser = RtspText()
        val buffer = ByteArray(8192)
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(25)
        while (true) {
            if (phase != Phase.STREAMING && System.nanoTime() - deadline >= 0)
                throw java.net.SocketTimeoutException("WFD negotiation timed out")
            val count = input.read(buffer)
            if (count < 0) {
                if (phase != Phase.STREAMING) throw EOFException("Source closed during WFD negotiation")
                return
            }
            for (msg in parser.feed(buffer, count)) {
                if (!handle(msg, output)) return
            }
        }
    }

    private fun handle(msg: RtspText.Message, output: OutputStream): Boolean {
        val first = msg.head.substringBefore("\r\n").split(' ')
        val seq = RtspText.headerValue(msg.head, "CSeq")?.toIntOrNull()
            ?: throw IOException("Missing RTSP sequence")
        if (first.first() == "RTSP/1.0") {
            if (seq != nextSeq) return true
            if (first.getOrNull(1) != "200") throw IOException("RTSP request refused")
            when (phase) {
                Phase.SETUP -> {
                    session = RtspText.headerValue(msg.head, "Session")?.substringBefore(';')?.trim()
                        ?.takeIf { it.matches(Regex("[a-zA-Z0-9._~+/-]{1,128}")) }
                        ?: throw IOException("Invalid RTSP session")
                    val transport = RtspText.headerValue(msg.head, "Transport").orEmpty()
                    if (transport.contains("multicast", true) || (transport.isNotEmpty() &&
                            (transport.contains("/TCP", true) != tcpMedia)))
                        throw IOException("Source selected an unsupported transport")
                    val ports = transport.split(';').map { it.trim() }
                        .firstOrNull { it.startsWith("server_port=", true) }
                        ?.substringAfter('=')?.split('-').orEmpty()
                    val rtp = ports.firstOrNull()?.toIntOrNull()?.takeIf { it in 1..65535 }
                    val rtcp = ports.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
                    remotePorts = rtp to (rtcp ?: rtp?.takeIf { it < 65535 }?.plus(1))
                    phase = Phase.PLAY
                    request(output, "PLAY", presentationUri, "Session: $session\r\n")
                }
                Phase.PLAY -> {
                    phase = Phase.STREAMING
                    onPlay(remotePorts.first, remotePorts.second)
                }
                else -> Unit
            }
            return true
        }
        if (first.size != 3 || first[2] != "RTSP/1.0") throw IOException("Invalid RTSP request")
        fun reply(code: String = "200 OK", headers: String = "", body: String = "") {
            val content = if (body.isEmpty()) "" else "Content-Type: text/parameters\r\nContent-Length: ${body.toByteArray().size}\r\n"
            send(output, "RTSP/1.0 $code\r\nCSeq: $seq\r\n$headers$content\r\n$body")
        }
        when (first[0]) {
            "OPTIONS" -> {
                reply(headers = "Public: org.wfa.wfd1.0, OPTIONS, GET_PARAMETER, SET_PARAMETER, SETUP, PLAY, TEARDOWN\r\n")
                if (phase == Phase.OPTIONS) {
                    phase = Phase.PARAMETERS
                    request(output, "OPTIONS", "*", "Require: org.wfa.wfd1.0\r\n")
                }
            }
            "GET_PARAMETER" -> reply(body = describe(msg.body))
            "SET_PARAMETER" -> {
                val params = msg.body.lineSequence().filter { ':' in it }
                    .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
                if (listOf("wfd_content_protection", "wfd2_content_protection").any { key ->
                        params[key]?.let { !it.equals("none", true) } == true
                    }) {
                    reply("406 Not Acceptable")
                    throw ProtectedContent()
                }
                val transport = params["wfd_sec_rtp_transport"] ?: params["wfd_client_rtp_ports"]
                if (transport != null) {
                    val wantsTcp = transport.contains("TCP", ignoreCase = true)
                    if ((wantsTcp && prepareTcp == null) || (phase >= Phase.SETUP && wantsTcp != tcpMedia)) {
                        reply("461 Unsupported Transport")
                        throw IOException("Unsupported WFD transport selection")
                    }
                    tcpMedia = wantsTcp
                }
                params["wfd_presentation_URL"]?.substringBefore(' ')?.let {
                    val uri = try { URI(it) } catch (_: Exception) { null }
                    if (uri?.scheme != "rtsp" || uri.host == null || uri.userInfo != null || it.length > 1024)
                        throw IOException("Invalid WFD presentation URI")
                    // Used only as a request target on the already connected peer socket.
                    presentationUri = it
                }
                val trigger = params["wfd_trigger_method"]
                if (trigger == "TEARDOWN") {
                    reply()
                    if (session.isNotEmpty()) request(output, "TEARDOWN", presentationUri, "Session: $session\r\n")
                    return false
                }
                if (trigger == "SETUP" && phase != Phase.PARAMETERS) {
                    reply("455 Method Not Valid in This State")
                    return true
                }
                reply()
                if (trigger == "SETUP") {
                    phase = Phase.SETUP
                    val transportHeader = if (tcpMedia) {
                        prepareTcp?.invoke()
                        "RTP/AVP/TCP;unicast;client_port=$rtpPort"
                    } else {
                        "RTP/AVP/UDP;unicast;client_port=$rtpPort-${rtpPort + 1}"
                    }
                    request(output, "SETUP", presentationUri, "Transport: $transportHeader\r\n")
                }
            }
            "TEARDOWN" -> { reply(); return false }
            else -> reply("405 Method Not Allowed")
        }
        return true
    }

    private fun describe(asked: String): String = buildString {
        val keys = mutableSetOf<String>()
        for (line in asked.lineSequence()) {
            val key = line.trim()
            if (keys.size >= 64) break
            if (!KEY.matches(key) || !keys.add(key)) continue
            val value = when (key) {
                // H.264 CBP 3.2, CEA 640x480p60 and 1280x720p30, native 720p30.
                "wfd_video_formats" -> "28 00 01 02 00000021 00000000 00000000 00 0000 0000 00 none none"
                "wfd_audio_codecs" -> "LPCM 00000002 00, AAC 00000001 00"
                "wfd_client_rtp_ports" -> "RTP/AVP/UDP;unicast $rtpPort 0 mode=play"
                "wfd_connector_type" -> "07"
                "wfd_sec_dex_support" -> "1"
                "wfd_sec_dex_mouse_support" -> "0"
                "wfd_sec_screensharing" -> "yes"
                else -> "none"
            }
            append(key).append(": ").append(value).append("\r\n")
        }
    }

    private fun request(output: OutputStream, method: String, uri: String, headers: String) {
        send(output, "$method $uri RTSP/1.0\r\nCSeq: ${++nextSeq}\r\n$headers\r\n")
    }

    private companion object {
        val KEY = Regex("[A-Za-z0-9_]{1,64}")
    }

    private fun send(output: OutputStream, msg: String) {
        output.write(msg.toByteArray(Charsets.UTF_8))
        output.flush()
    }
}
