package com.lenid.zoh.dex.transport

import java.io.ByteArrayOutputStream

/** MPEG-TS over RTP (payload type 33). The negotiated WFD service has one program. */
internal class WfdMedia(private val sample: (type: Int, bytes: ByteArray, offset: Int, ptsUs: Long) -> Unit) {
    private var pmtPid = -1
    private var lastSeq = -1
    private val pat = Section()
    private val pmt = Section()
    private val streams = mutableMapOf<Int, Pes>()
    var ssrc: Int? = null
        private set
    var extendedSequence = 0L
        private set
    var lost = 0L
        private set

    fun receive(data: ByteArray, length: Int): Boolean {
        if (length !in 12..data.size || data[0].toInt() and 0xc0 != 0x80 || data[1].toInt() and 0x7f != 33) return false
        var position = 12 + 4 * (data[0].toInt() and 15)
        if (data[0].toInt() and 16 != 0) {
            if (position + 4 > length) return false
            position += 4 + 4 * u16(data, position + 2)
        }
        val pad = if (data[0].toInt() and 32 != 0) data[length - 1].toInt() and 255 else 0
        val end = length - pad
        if (end <= position || (end - position) % 188 != 0 || data[position] != 0x47.toByte()) return false
        val incomingSsrc = (u16(data, 8) shl 16) or u16(data, 10)
        if (ssrc != null && ssrc != incomingSsrc) return false
        val seq = u16(data, 2)
        if (lastSeq < 0) extendedSequence = seq.toLong() else {
            val delta = (seq - lastSeq) and 65535
            if (delta == 0 || delta > 32768) return false
            lost += delta - 1
            extendedSequence += delta.toLong()
            if (delta > 1) {
                streams.values.forEach { it.reset() }
                pat.reset()
                pmt.reset()
            }
        }
        ssrc = incomingSsrc
        lastSeq = seq
        while (position + 188 <= end) {
            packet(data, position)
            position += 188
        }
        return true
    }

    private fun packet(d: ByteArray, start: Int) {
        if (d[start] != 0x47.toByte() || d[start+1].toInt() and 128 != 0) return
        val pid = u16(d, start+1) and 0x1fff
        val pusi = d[start+1].toInt() and 0x40 != 0
        val flags = d[start+3].toInt() and 0xff
        if (flags and 0xc0 != 0 || flags and 0x10 == 0) return
        var p = start+4
        if (flags and 0x20 != 0) p += 1 + (d[p].toInt() and 255)
        val end = start+188
        if (p >= end) return
        when (pid) {
            0 -> pat.feed(d, p, end, pusi)?.let { table ->
                if (table.size < 12 || table[0].toInt() != 0) return
                var q = 8
                while (q+4 <= table.size-4) {
                    if (u16(table,q) != 0) {
                        val next = u16(table,q+2) and 0x1fff
                        if (next != pmtPid) { pmtPid = next; pmt.reset(); streams.clear() }
                        break
                    }
                    q += 4
                }
            }
            pmtPid -> pmt.feed(d, p, end, pusi)?.let { table ->
                if (table.size < 16 || table[0].toInt() != 2) return
                val endTable = table.size - 4
                var q = 12 + (u16(table, 10) and 0x0fff)
                val present = mutableSetOf<Int>()
                val selected = mutableSetOf<Int>()
                while (q + 5 <= endTable) {
                    val type = table[q].toInt() and 255
                    val es = u16(table, q+1) and 0x1fff
                    val next = q+5+(u16(table,q+3) and 0xfff)
                    if (next > endTable) return
                    if (type in TYPES && selected.add(if (type == AVC) AVC else AAC)) {
                        present += es
                        if (streams[es]?.type != type) streams[es] = Pes(type)
                    }
                    q = next
                }
                streams.keys.retainAll(present)
            }
            else -> streams[pid]?.feed(d, p, end, pusi)
        }
    }

    private class Section {
        private val buffer = ByteArray(1024)
        private var size = 0
        private var active = false
        fun reset() { size = 0; active = false }
        fun feed(d: ByteArray, start: Int, end: Int, first: Boolean): ByteArray? {
            var p = start
            if (first) {
                reset()
                p += 1 + (d[p].toInt() and 255)
                active = true
            }
            if (!active || p >= end) return null
            val count = minOf(end-p, buffer.size-size)
            d.copyInto(buffer, size, p, p+count)
            size += count
            if (size < 3) return null
            val expected = 3 + (u16(buffer, 1) and 0x0fff)
            if (expected !in 3..buffer.size) { reset(); return null }
            if (size < expected) return null
            reset()
            return buffer.copyOf(expected)
        }
    }

    private inner class Pes(val type: Int) {
        private val bytes = ByteArrayOutputStream()
        private var expected = -1
        private var active = false
        fun reset() { bytes.reset(); expected = -1; active = false }
        fun feed(d: ByteArray, start: Int, end: Int, first: Boolean) {
            if (first) {
                if (active && expected == 0) deliver()
                reset()
                active = true
            }
            if (!active) return
            val count = if (expected > 0) minOf(expected-bytes.size(), end-start) else end-start
            if (bytes.size()+count > MAX_PES) { reset(); return }
            bytes.write(d, start, count)
            if (expected < 0 && bytes.size() >= 6) {
                val prefix = bytes.toByteArray()
                if (prefix[0].toInt() != 0 || prefix[1].toInt() != 0 || prefix[2].toInt() != 1) { reset(); return }
                val declared = u16(prefix, 4)
                expected = if (declared == 0) 0 else declared+6
            }
            if (expected > 0 && bytes.size() >= expected) { deliver(); reset() }
        }
        fun deliver() {
            val full = bytes.toByteArray()
            val d = if (expected > 0 && full.size > expected) full.copyOf(expected) else full
            if (d.size < 9) return
            val offset = 9 + (d[8].toInt() and 255)
            if (offset >= d.size) return
            val pts = if (d[7].toInt() and 0x80 != 0 && offset >= 14) {
                ((d[9].toLong() and 14) shl 29) or ((d[10].toLong() and 255) shl 22) or
                    ((d[11].toLong() and 254) shl 14) or ((d[12].toLong() and 255) shl 7) or ((d[13].toLong() and 255) shr 1)
            } else 0L
            sample(type, d, offset, pts * 1000 / 90)
        }
    }

    companion object {
        const val AVC = 0x1b
        const val AAC = 0x0f
        const val LPCM = 0x83
        const val MAX_PES = 1 shl 20
        private val TYPES = setOf(AVC, AAC, LPCM)
        internal fun u16(d: ByteArray, p: Int) = ((d[p].toInt() and 255) shl 8) or (d[p+1].toInt() and 255)
    }
}
