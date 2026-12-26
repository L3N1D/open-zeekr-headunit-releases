package com.lenid.autokit

/** Layout of the video payload sent by a CPC200 dongle. */
internal object Cpc200VideoFrame {
    const val HEADER_BYTES = 20

    fun readInt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or ((data[offset + 3].toInt() and 0xFF) shl 24)

    fun containsSps(data: ByteArray): Boolean {
        val end = minOf(data.size - 4, HEADER_BYTES + 512)
        for (i in HEADER_BYTES until end) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 &&
                (data[i + 3].toInt() and 0x1F) == 7) return true
        }
        return false
    }
}
