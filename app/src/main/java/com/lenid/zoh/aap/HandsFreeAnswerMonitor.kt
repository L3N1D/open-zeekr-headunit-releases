package com.lenid.zoh.aap

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.lenid.zoh.utils.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Watches the existing HFP client connection only while a call is awaiting an answer. */
internal class HandsFreeAnswerMonitor(
    private val context: Context,
    private val answered: (String, Int, String) -> Unit
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var number: String? = null
    private var listener: BluetoothProfile.ServiceListener? = null
    private var proxy: BluetoothProfile? = null
    private var poll: Job? = null

    fun watch(rawNumber: String?) {
        val digits = rawNumber?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }
        if (digits == number) return
        number = digits
        poll?.cancel()
        poll = null
        listener = null
        proxy?.let { adapter?.closeProfileProxy(HEADSET_CLIENT, it) }
        proxy = null
        if (digits == null || adapter == null) return
        val connection = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
                if (listener !== this) {
                    adapter.closeProfileProxy(profile, service)
                    return
                }
                val owner = this
                proxy = service
                poll?.cancel()
                poll = CoroutineScope(Dispatchers.Main).launch {
                    try {
                        val getCalls = service.javaClass.getMethod("getCurrentCalls", BluetoothDevice::class.java)
                        while (isActive) {
                            val ids = withContext(Dispatchers.IO) {
                                service.connectedDevices.flatMap { device ->
                                    val calls = getCalls.invoke(service, device) as? List<*> ?: emptyList<Any>()
                                    calls.filterNotNull().mapNotNull { call ->
                                        val type = call.javaClass
                                        val state = type.getMethod("getState").invoke(call) as Int
                                        val value = type.getMethod("getNumber").invoke(call) as? String
                                        if (matchesActive(digits, value, state))
                                            type.getMethod("getId").invoke(call).toString()
                                        else null
                                    }
                                }
                            }
                            if (ids.size == 1 && listener === owner && number == digits) {
                                AppLog.i("Cluster call answer confirmed by HFP snapshot")
                                answered(digits, 0, ids.single())
                                break
                            }
                            delay(500)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLog.w("Cluster call HFP snapshot unavailable: " + (e.cause ?: e).javaClass.simpleName)
                    }
                }
            }
            override fun onServiceDisconnected(profile: Int) {
                if (listener === this) {
                    poll?.cancel()
                }
            }
        }
        listener = connection
        try {
            adapter.getProfileProxy(context, connection, HEADSET_CLIENT)
        } catch (e: RuntimeException) {
            AppLog.w("Cluster call HFP profile unavailable: " + e.javaClass.simpleName)
        }
    }

    companion object {
        private const val HEADSET_CLIENT = 16
        internal fun matchesActive(digits: String, value: String?, state: Int) =
            state == 0 && digits.isNotEmpty() && digits == value?.filter(Char::isDigit)
    }
}
