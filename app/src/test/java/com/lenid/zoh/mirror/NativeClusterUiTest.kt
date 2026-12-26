package com.lenid.zoh.mirror
import org.junit.Assert.*
import org.junit.Test
class NativeClusterUiTest {
    @Test fun usesContentCoordinatesAndKeepsAreaValid() {
        assertEquals(listOf(0, 0, 0, 1000), NativeClusterUi.insets(1920, 480, 0, 0, 1000, 0))
        assertEquals(listOf(50, 0, 0, 500), NativeClusterUi.insets(960, 240, 0, 100, 1000, 0))
        val p = NativeClusterUi.insets(1920, 480, 1520, 360, 1520, 360)
        assertTrue(p[0] + p[1] < 480); assertTrue(p[2] + p[3] < 1920)
    }
}
