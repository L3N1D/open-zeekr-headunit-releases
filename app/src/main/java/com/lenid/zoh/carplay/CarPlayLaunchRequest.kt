package com.lenid.zoh.carplay

/** Keeps the user's transport selection across system dialogs and an asynchronous service bind. */
internal class CarPlayLaunchRequest(savedState: String? = null) {
    private enum class Step { IDLE, USB, WIRELESS, USB_PERMISSIONS, WIRELESS_PERMISSIONS, VPN }

    private var step = Step.values().firstOrNull { it.name == savedState } ?: Step.IDLE
    val savedState: String get() = step.name

    fun select(wireless: Boolean) {
        if (step == Step.IDLE) step = if (wireless) Step.WIRELESS else Step.USB
    }

    /** Only consume a ready choice when the bound service can actually receive it. */
    fun takeIfBound(bound: Boolean): Boolean? {
        if (!bound) return null
        val wireless = when (step) {
            Step.USB -> false
            Step.WIRELESS -> true
            else -> return null
        }
        step = Step.IDLE
        return wireless
    }

    fun awaitPermissions(wireless: Boolean) {
        step = if (wireless) Step.WIRELESS_PERMISSIONS else Step.USB_PERMISSIONS
    }

    fun permissionsResult(granted: Boolean) {
        step = when (step) {
            Step.USB_PERMISSIONS -> if (granted) Step.USB else Step.IDLE
            Step.WIRELESS_PERMISSIONS -> if (granted) Step.WIRELESS else Step.IDLE
            else -> step
        }
    }

    fun awaitVpn() {
        step = Step.VPN
    }

    fun vpnResult(granted: Boolean) {
        if (step == Step.VPN) step = if (granted) Step.USB else Step.IDLE
    }
}
