package com.lenid.zoh.view

import org.junit.Assert.assertEquals
import org.junit.Test

class LoadingMediaLayoutTest {
    @Test fun fittingRoundsBeforeScalingOnBothAxes() {
        assertEquals(LoadingMediaLayout.Size(637, 358), LoadingMediaLayout.scaledSize(1275, 876, .5f, 1920, 1080))
        assertEquals(LoadingMediaLayout.Size(246, 438), LoadingMediaLayout.scaledSize(1796, 876, .5f, 1080, 1920))
    }

    @Test fun unknownVideoDimensionsUseTheScaledContainer() {
        assertEquals(LoadingMediaLayout.Size(898, 438), LoadingMediaLayout.scaledSize(1796, 876, .5f, 0, 1080))
        assertEquals(LoadingMediaLayout.Size(637, 438), LoadingMediaLayout.scaledSize(1275, 876, .5f))
    }
}
