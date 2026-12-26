package com.lenid.zoh.main

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.lenid.zoh.R
import com.lenid.zoh.connection.wifi.modes.nativeaa.DriverCandidatePolicy
import com.lenid.zoh.connection.wifi.modes.nativeaa.NativeDriverSelectionPolicy
import com.lenid.zoh.utils.BluetoothHelper

internal class HomeDriverDeviceAdapter(
    context: Context,
    devices: MutableList<BluetoothDevice>,
    private val candidates: BluetoothHelper.DriverCandidates,
    private val connectedMacs: Set<String>,
    private val preferredMac: String,
    private val lastUsedMac: String,
) : ArrayAdapter<BluetoothDevice>(context, R.layout.list_item_driver_device, devices) {
    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.list_item_driver_device, parent, false)
        val device = getItem(position) ?: return view
        val nameView = view.findViewById<TextView>(R.id.deviceName)
        val statusView = view.findViewById<TextView>(R.id.deviceStatus)
        val badgeView = view.findViewById<TextView>(R.id.badgeText)

        val iconView = view.findViewById<ImageView>(R.id.deviceIcon)
        if (candidates.verdictOf(device.address) != DriverCandidatePolicy.Verdict.NOT_A_PHONE) {
            iconView.setImageResource(R.drawable.ic_phone)
        } else {
            iconView.setImageResource(R.drawable.ic_headphones)
        }

        nameView.text = device.name ?: "Unknown Device"

        when (NativeDriverSelectionPolicy.presenceOf(device.address, connectedMacs, candidates.presenceReadable)) {
            NativeDriverSelectionPolicy.DriverPresence.CONNECTED -> {
                statusView.text = "🟢 " + context.getString(R.string.driver_device_connected)
                statusView.setTextColor(ContextCompat.getColor(context, R.color.brand_teal))
            }
            NativeDriverSelectionPolicy.DriverPresence.DISCONNECTED -> {
                statusView.text = context.getString(R.string.driver_device_disconnected)
                statusView.setTextColor(Color.LTGRAY)
            }
            NativeDriverSelectionPolicy.DriverPresence.UNKNOWN -> {
                statusView.text = context.getString(R.string.driver_device_paired)
                statusView.setTextColor(Color.LTGRAY)
            }
        }

        when {
            device.address.equals(preferredMac, ignoreCase = true) -> {
                badgeView.text = "⭐ " + context.getString(R.string.driver_device_preferred)
                badgeView.visibility = View.VISIBLE
                badgeView.setBackgroundResource(R.drawable.bg_setting_single)
            }
            device.address.equals(lastUsedMac, ignoreCase = true) -> {
                badgeView.text = context.getString(R.string.driver_device_last_used)
                badgeView.visibility = View.VISIBLE
                badgeView.setBackgroundResource(R.drawable.bg_setting_single)
            }
            else -> {
                badgeView.visibility = View.GONE
            }
        }

        val isTop = position == 0
        val isBottom = position == count - 1
        val bgRes = when {
            isTop && isBottom -> R.drawable.bg_setting_single
            isTop -> R.drawable.bg_setting_top
            isBottom -> R.drawable.bg_setting_bottom
            else -> R.drawable.bg_setting_middle
        }
        view.setBackgroundResource(bgRes)
        return view
    }
}
