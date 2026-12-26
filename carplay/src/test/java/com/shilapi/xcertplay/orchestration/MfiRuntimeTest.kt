package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.transport.I2cTransport
import org.junit.Assert.*
import org.junit.Test

class MfiRuntimeTest {
    @Test fun hardwareClientUsesTheDiscoveredChipForProtocolReads() {
        val bus = object : I2cTransport {
            var selected = -1
            override fun transaction(address7Bit: Int, writeData: ByteArray, readLength: Int): ByteArray {
                if (readLength == 0) {
                    selected = writeData.single().toInt()
                    return byteArrayOf()
                }
                assertEquals(1, readLength)
                assertTrue(writeData.isEmpty())
                return when (selected) {
                    0 -> byteArrayOf(3)
                    2 -> byteArrayOf(3)
                    else -> error("Unexpected register")
                }
            }
        }
        val chip = MfiRuntime.scan(bus)
        assertEquals(0, bus.selected)
        assertEquals(3, chip.protocolMajor())
        assertEquals(2, bus.selected)
    }
}
