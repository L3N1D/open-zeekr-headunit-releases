package com.lenid.zoh.dex

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pWfdInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.net.NetworkInterface
import java.net.SocketException

/** Main-thread observer for a firmware-advertised WFD sink. Group negotiation remains with Android. */
internal class WirelessDexDiscovery(
    context: Context,
    private val projectionBusy: () -> Boolean,
    private val onState: (State) -> Unit
) {
    enum class Reason {
        UNSUPPORTED_ANDROID, WIFI_DIRECT_UNAVAILABLE, PERMISSION_REQUIRED, LOCATION_DISABLED,
        PROJECTION_BUSY, WIFI_DIRECT_DISABLED, SINK_NOT_ADVERTISED, WAITING_FOR_PHONE,
        WAITING_FOR_GROUP, WAITING_FOR_ADDRESS, AMBIGUOUS_SOURCE, CLIENT_ADDRESS_UNAVAILABLE,
        CHANNEL_LOST, DISCOVERY_FAILED
    }

    sealed class State {
        data class Waiting(val reason: Reason) : State()
        data class Unavailable(val reason: Reason) : State()
        data class Ready(val peer: DexPeer) : State()
    }

    companion object {
        fun requiredRuntimePermission(): String = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else Manifest.permission.ACCESS_FINE_LOCATION
    }

    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var latest: State? = null

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (session != null) return
        latest = null
        if (Build.VERSION.SDK_INT < 30) return show(State.Unavailable(Reason.UNSUPPORTED_ANDROID))
        if (projectionBusy()) return show(State.Unavailable(Reason.PROJECTION_BUSY))
        if (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            return show(State.Unavailable(Reason.WIFI_DIRECT_UNAVAILABLE))
        }
        val manager = app.getSystemService(WifiP2pManager::class.java)
            ?: return show(State.Unavailable(Reason.WIFI_DIRECT_UNAVAILABLE))
        val observer = Session(manager)
        session = observer
        observer.open()
    }

    fun stop() {
        check(Looper.myLooper() == Looper.getMainLooper())
        val observer = session
        session = null
        if (Build.VERSION.SDK_INT >= 30) observer?.close()
        latest = null
    }

    private fun show(state: State) {
        if (state == latest) return
        latest = state
        onState(state)
    }

    @RequiresApi(30)
    @SuppressLint("MissingPermission") // Session.guarded checks the runtime permission for this SDK.
    private inner class Session(private val manager: WifiP2pManager) {
        private var channel: WifiP2pManager.Channel? = null
        private var registered = false
        private var revision = 0
        private var startedDiscovery = false
        private var lastAttempt: Long? = null
        private val refreshTask: Runnable = Runnable { refresh() }
        private var samplingSince: Long? = null
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Only a refresh signal. Addresses, group membership and WFD roles come from the service.
                if (session !== this@Session) return
                revision++
                handler.removeCallbacks(refreshTask)
                handler.postDelayed(refreshTask, 100)
            }
        }

        fun open() = guarded {
            channel = manager.initialize(app, handler.looper) {
                if (session === this) fail(Reason.CHANNEL_LOST)
            }
            if (channel == null) return@guarded fail(Reason.CHANNEL_LOST)
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            refresh()
        }

        fun close() {
            handler.removeCallbacks(refreshTask)
            if (registered) app.unregisterReceiver(receiver)
            registered = false
            val ch = channel ?: return
            channel = null
            // Never cancel negotiation or remove a group: either may belong to Android Auto.
            // Peer discovery is a radio-wide operation, so leave a concurrently active projection alone.
            if (startedDiscovery && !projectionBusy()) {
                try { manager.stopPeerDiscovery(ch, null) } catch (_: RuntimeException) { /* Channel may already be gone. */ }
            }
            try { ch.close() } catch (_: RuntimeException) { /* Already disconnected or permission revoked. */ }
        }

        private fun fail(reason: Reason) {
            stop()
            show(State.Unavailable(reason))
        }

        private inline fun guarded(action: () -> Unit) {
            if (session !== this) return
            if (projectionBusy()) return fail(Reason.PROJECTION_BUSY)
            if (ContextCompat.checkSelfPermission(app, requiredRuntimePermission()) != PackageManager.PERMISSION_GRANTED) {
                return fail(Reason.PERMISSION_REQUIRED)
            }
            try {
                action()
            } catch (_: SecurityException) {
                fail(Reason.PERMISSION_REQUIRED)
            } catch (_: IllegalStateException) {
                fail(Reason.CHANNEL_LOST)
            }
        }

        private fun refresh(): Unit = guarded {
            val ch = channel ?: return@guarded
            val request = ++revision
            handler.removeCallbacks(refreshTask)
            handler.postDelayed(refreshTask, 4000)
            if (Build.VERSION.SDK_INT < 33 && app.getSystemService(LocationManager::class.java)?.isLocationEnabled == false) {
                return@guarded show(State.Unavailable(Reason.LOCATION_DISABLED))
            }
            val now = SystemClock.elapsedRealtime()
            if (samplingSince?.let { now - it >= 8000 } == true) {
                show(State.Unavailable(Reason.DISCOVERY_FAILED))
                if (session !== this) return@guarded
            }
            if (samplingSince == null) samplingSince = now
            val snapshot = Snapshot(ch, request)
            manager.requestP2pState(ch) { snapshot.p2pState = it; snapshot.received() }
            manager.requestDeviceInfo(ch) { snapshot.localDevice = it; snapshot.received() }
            manager.requestGroupInfo(ch) { snapshot.group = it; snapshot.received() }
            manager.requestConnectionInfo(ch) { snapshot.connection = it; snapshot.received() }
            manager.requestPeers(ch) { snapshot.peers = it.deviceList; snapshot.received() }
            manager.requestDiscoveryState(ch) { snapshot.discoveryState = it; snapshot.received() }
        }

        private inner class Snapshot(private val ch: WifiP2pManager.Channel, private val request: Int) {
            private var remaining = 6
            var p2pState = 0
            var discoveryState = 0
            var localDevice: WifiP2pDevice? = null
            var group: WifiP2pGroup? = null
            var connection: WifiP2pInfo? = null
            var peers: Collection<WifiP2pDevice> = emptyList()

            fun received() {
                if (--remaining != 0 || request != revision) return
                samplingSince = null
                guarded { resolve() }
            }

            private fun resolve() {
                if (p2pState != WifiP2pManager.WIFI_P2P_STATE_ENABLED) return show(State.Unavailable(Reason.WIFI_DIRECT_DISABLED))
                val wfd = localDevice?.wfdInfo
                if (wfd == null || !wfd.isEnabled || (wfd.deviceType != WifiP2pWfdInfo.DEVICE_TYPE_PRIMARY_SINK &&
                        wfd.deviceType != WifiP2pWfdInfo.DEVICE_TYPE_SOURCE_OR_PRIMARY_SINK)) {
                    return show(State.Unavailable(Reason.SINK_NOT_ADVERTISED))
                }
                val current = group
                val info = connection
                if (current == null && info?.groupFormed != true) {
                    // The sink can mark a session busy during invitation before the group is formed.
                    if (!wfd.isSessionAvailable) return show(State.Waiting(Reason.WAITING_FOR_GROUP))
                    show(State.Waiting(Reason.WAITING_FOR_PHONE))
                    if (session === this@Session && !projectionBusy()) discoverIfIdle()
                    return
                }
                if (current == null || info?.groupFormed != true || current.isGroupOwner != info.isGroupOwner) {
                    return show(State.Waiting(Reason.WAITING_FOR_GROUP))
                }
                // A negotiated group stops discovery. Its owner is not necessarily the WFD source.
                startedDiscovery = false
                val members = if (current.isGroupOwner) current.clientList else listOfNotNull(current.owner)
                val sources = peers.mapNotNull { peer ->
                    peer.deviceAddress?.let { mac -> sourcePort(peer)?.let { mac.lowercase() to it } }
                }.toMap()
                val entries = members.map { peer ->
                    DexGroupMember(peer.deviceAddress, sourcePort(peer), if (Build.VERSION.SDK_INT >= 35) peer.ipAddress else null)
                }
                val result = resolveDexEndpoint(current.isGroupOwner, info.groupOwnerAddress, Build.VERSION.SDK_INT >= 35,
                    entries, sources, addressesOn(current.`interface`))
                show(when (result) {
                    DexEndpoint.NoSource -> State.Waiting(Reason.WAITING_FOR_GROUP)
                    DexEndpoint.MultipleSources -> State.Unavailable(Reason.AMBIGUOUS_SOURCE)
                    DexEndpoint.NoClientAddressApi -> State.Unavailable(Reason.CLIENT_ADDRESS_UNAVAILABLE)
                    DexEndpoint.IpPending -> State.Waiting(Reason.WAITING_FOR_ADDRESS)
                    is DexEndpoint.Found -> State.Ready(result.peer)
                })
            }

            private fun discoverIfIdle() {
                if (discoveryState != WifiP2pManager.WIFI_P2P_DISCOVERY_STOPPED) return
                startedDiscovery = false
                val now = SystemClock.elapsedRealtime()
                if (lastAttempt?.let { now - it < 10_000 } == true) return
                lastAttempt = now
                manager.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { if (session === this@Session) startedDiscovery = true }
                    override fun onFailure(reason: Int) {
                        if (session === this@Session && request == revision) show(State.Unavailable(Reason.DISCOVERY_FAILED))
                    }
                })
            }
        }

        private fun sourcePort(device: WifiP2pDevice): Int? {
            val wfd = device.wfdInfo ?: return null
            return if (wfd.isEnabled && (wfd.deviceType == WifiP2pWfdInfo.DEVICE_TYPE_WFD_SOURCE ||
                        wfd.deviceType == WifiP2pWfdInfo.DEVICE_TYPE_SOURCE_OR_PRIMARY_SINK)) wfd.controlPort else 0
        }

        private fun addressesOn(name: String?): List<DexInterfaceAddress> {
            if (name.isNullOrBlank()) return emptyList()
            return try {
                NetworkInterface.getByName(name)?.interfaceAddresses.orEmpty().map {
                    DexInterfaceAddress(it.address, it.networkPrefixLength.toInt())
                }
            } catch (_: SocketException) { emptyList() }
        }
    }
}
