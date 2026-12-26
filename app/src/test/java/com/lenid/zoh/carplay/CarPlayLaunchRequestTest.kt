package com.lenid.zoh.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarPlayLaunchRequestTest {
    @Test fun wiredSelectionSurvivesBothDialogsAndServiceRebind() {
        var request = CarPlayLaunchRequest()
        request.select(wireless = false)
        assertNull(request.takeIfBound(false))
        assertEquals(false, request.takeIfBound(true))
        request.awaitPermissions(wireless = false)

        request = CarPlayLaunchRequest(request.savedState)
        request.permissionsResult(granted = true)
        assertNull(request.takeIfBound(false))
        assertEquals(false, request.takeIfBound(true))
        request.awaitVpn()

        request = CarPlayLaunchRequest(request.savedState)
        request.vpnResult(granted = true)
        assertNull(request.takeIfBound(false))
        assertEquals(false, request.takeIfBound(true))
        assertNull(request.takeIfBound(true))
    }

    @Test fun bindingBeforeDialogResultWaitsForConsent() {
        val request = CarPlayLaunchRequest()
        request.awaitVpn()
        request.select(wireless = true)
        assertNull(request.takeIfBound(true))
        request.vpnResult(granted = true)
        assertEquals(false, request.takeIfBound(true))
        request.vpnResult(granted = true)
        assertNull(request.takeIfBound(true))
    }

    @Test fun permissionDenialAllowsRetryAndKeepsTheNewTransport() {
        val request = CarPlayLaunchRequest()
        request.awaitPermissions(wireless = false)
        request.permissionsResult(granted = false)
        assertNull(request.takeIfBound(true))
        request.select(wireless = true)
        assertEquals(true, request.takeIfBound(true))
        request.awaitPermissions(wireless = true)
        val restored = CarPlayLaunchRequest(request.savedState)
        restored.permissionsResult(granted = true)
        assertEquals(true, restored.takeIfBound(true))
    }

    @Test fun vpnDenialCannotStartADeferredUsbSession() {
        val request = CarPlayLaunchRequest()
        request.awaitVpn()
        request.vpnResult(granted = false)
        assertNull(request.takeIfBound(true))
        request.select(wireless = false)
        assertEquals(false, request.takeIfBound(true))
    }
}
