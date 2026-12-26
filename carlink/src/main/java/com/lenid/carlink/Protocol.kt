package com.lenid.carlink

import com.lenid.autokit.Cpc200Protocol

typealias Protocol = Cpc200Protocol

internal fun Protocol.commandName(c: Int): String = when (c) {
    Cpc200Protocol.CMD_SCANNING -> "Поиск телефона…"
    Cpc200Protocol.CMD_DEVICE_FOUND -> "Телефон найден"
    Cpc200Protocol.CMD_DEVICE_NOT_FOUND -> "Телефон не найден"
    Cpc200Protocol.CMD_CONNECT_FAILED -> "Ошибка подключения"
    Cpc200Protocol.CMD_BT_CONNECTED -> "Bluetooth подключён"
    Cpc200Protocol.CMD_BT_DISCONNECTED -> "Bluetooth отключён"
    Cpc200Protocol.CMD_WIFI_CONNECTED -> "Wi-Fi подключён"
    Cpc200Protocol.CMD_WIFI_DISCONNECTED -> "Wi-Fi отключён"
    else -> ""
}
