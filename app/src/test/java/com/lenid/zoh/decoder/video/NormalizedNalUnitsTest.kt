package com.lenid.zoh.decoder.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NormalizedNalUnitsTest {
    @Test
    fun mixedPrefixesAndTrailingBytesArePreservedInsidePacketSlice() {
        val packet = byteArrayOf(99, 0, 0, 1, 0x67, 0, 0, 0, 1, 0x68, 0, 0, 1, 99)
        val units = mutableListOf<ByteArray>()
        NormalizedNalUnits.forEach(packet, 1, packet.size - 2) { unit, header ->
            assertEquals(4, header)
            units.add(unit)
        }

        assertEquals(2, units.size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x67), units[0])
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x68, 0, 0, 1), units[1])
    }

    @Test
    fun consumersCanMutateTheirUnitWithoutChangingTheInput() {
        val packet = byteArrayOf(0, 0, 0, 1, 0x65)
        val original = packet.copyOf()
        var count = 0
        NormalizedNalUnits.forEach(packet, 0, packet.size) { unit, _ ->
            unit.fill(0)
            count++
        }
        assertEquals(1, count)
        assertArrayEquals(original, packet)
    }
}
