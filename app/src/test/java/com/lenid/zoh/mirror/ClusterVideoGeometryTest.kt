package com.lenid.zoh.mirror

import org.junit.Assert.assertEquals
import org.junit.Test

class ClusterVideoGeometryTest {
    @Test fun fullDimIsOneToOneInsideStandard1080pCodec() {
        val g = ClusterVideoGeometry.calculate(1920, 480, true)
        assertEquals(ClusterVideoGeometry.Geometry(1920, 1080, 1920, 480), g)
        assertEquals(300, (g.frameHeight - g.contentHeight) / 2)
    }
    @Test fun oldCompanionsKeepLegacyCodecAndCrop() {
        assertEquals(ClusterVideoGeometry.Geometry(800, 480, 800, 200),
            ClusterVideoGeometry.calculate(1920, 480, false))
        assertEquals(ClusterVideoGeometry.Geometry(800, 480, 800, 480),
            ClusterVideoGeometry.calculate(800, 480, false))
    }
    @Test fun unknownAndTallWindowsHaveValidEvenDimensions() {
        assertEquals(ClusterVideoGeometry.Geometry(1920, 1080, 1920, 1080),
            ClusterVideoGeometry.calculate(0, 0, true))
        assertEquals(ClusterVideoGeometry.Geometry(1920, 1080, 1080, 1080),
            ClusterVideoGeometry.calculate(480, 480, true))
    }
}
