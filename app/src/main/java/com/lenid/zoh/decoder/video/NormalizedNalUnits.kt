package com.lenid.zoh.decoder.video

/** Visits Annex B units in a decoder packet, giving each consumer its own four-byte-prefixed copy. */
internal object NormalizedNalUnits {
    fun forEach(data: ByteArray, offset: Int, size: Int, consume: (ByteArray, Int) -> Unit) {
        val end = offset + size
        var start = nextStart(data, offset, end)
        while (start < end) {
            val prefixSize = if (data[start + 2] == 1.toByte()) 3 else 4
            val next = nextStart(data, start + prefixSize, end)
            val padding = 4 - prefixSize
            val unit = ByteArray(next - start + padding)
            data.copyInto(unit, padding, start, next)
            consume(unit, 4)
            start = next
        }
    }

    private fun nextStart(data: ByteArray, from: Int, end: Int): Int {
        // A trailing three-byte prefix without a header stays in the preceding unit.
        for (i in from until end - 3) {
            if (data[i] != 0.toByte() || data[i + 1] != 0.toByte()) continue
            if (data[i + 2] == 1.toByte() ||
                (data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte())) return i
        }
        return end
    }
}
