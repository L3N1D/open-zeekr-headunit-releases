package com.lenid.zoh.carplay

import com.shilapi.xcertplay.orchestration.MfiTarget
import org.junit.Assert.*
import org.junit.Test

class CarPlayMfiSourceTest {
    @Test fun noBusDoesNotProbeHardware() {
        assertNull(CarPlayMfiSource.select("") { false })
        val local = requireNotNull(CarPlayMfiSource.select("") { true })
        assertEquals(MfiTarget.LOCAL, local.target)
        assertNull(local.path)
    }
    @Test fun dedicatedBusNeedsNoFilesAndChecksOnlyThatNode() {
        val source = requireNotNull(CarPlayMfiSource.select("42") { error("unexpected file lookup") })
        assertEquals(MfiTarget.I2C, source.target)
        assertTrue(source.accessible { it.path == "/dev/i2c-42" })
        assertFalse(source.accessible { false })
    }
    @Test fun rejectsOtherPathsWithoutFallback() {
        for (value in listOf("-1", "00", "1/2", " ", "/dev/i2c-1", "10000"))
            assertNull(CarPlayMfiSource.select(value) { error("invalid configuration") })
    }
}
