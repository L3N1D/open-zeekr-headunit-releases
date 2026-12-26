package com.lenid.zoh.dex.transport

/** RTP/AVP/TCP frames have a two-byte network-order size and may straddle any socket read. */
internal class Rfc4571 {
    private val packet = ByteArray(65535)
    private var headerBytes = 0
    private var size = 0
    private var received = 0

    fun feed(data: ByteArray, length: Int, deliver: (ByteArray, Int) -> Unit) {
        var offset = 0
        while (offset < length) {
            if (headerBytes < 2) {
                size = (size shl 8) or (data[offset++].toInt() and 255)
                headerBytes++
                if (headerBytes < 2) continue
            }
            val count = minOf(length - offset, size - received)
            data.copyInto(packet, received, offset, offset + count)
            offset += count
            received += count
            if (received == size) {
                if (size > 0) deliver(packet, size)
                headerBytes = 0
                size = 0
                received = 0
            }
        }
    }
}
