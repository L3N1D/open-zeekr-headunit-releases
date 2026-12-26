package com.lenid.zoh.dongle

import com.lenid.autokit.Cpc200Protocol
import com.lenid.zoh.R

typealias DongleProtocol = Cpc200Protocol

/** What a dongle status command means to the driver, or 0 for one that says nothing new. */
internal fun DongleProtocol.commandText(c: Int): Int = when (c) {
    Cpc200Protocol.CMD_SCANNING -> R.string.dongle_status_scanning
    Cpc200Protocol.CMD_DEVICE_FOUND -> R.string.dongle_status_found
    Cpc200Protocol.CMD_DEVICE_NOT_FOUND -> R.string.dongle_status_not_found
    Cpc200Protocol.CMD_CONNECT_FAILED -> R.string.dongle_status_failed
    Cpc200Protocol.CMD_BT_CONNECTED -> R.string.dongle_status_bt_on
    Cpc200Protocol.CMD_BT_DISCONNECTED -> R.string.dongle_status_bt_off
    Cpc200Protocol.CMD_WIFI_CONNECTED -> R.string.dongle_status_wifi_on
    Cpc200Protocol.CMD_WIFI_DISCONNECTED -> R.string.dongle_status_wifi_off
    else -> 0
}
