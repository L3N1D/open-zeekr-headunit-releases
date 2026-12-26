package com.lenid.zoh.mirror

import com.lenid.zoh.carplay.DirectCarPlayService
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.view.Surface
import com.lenid.zoh.utils.AppLog

/**
 * Lets the "OH Route Map" app (and only it) attach its HUD Surface to the cluster video. Raw
 * transact codes keep it free of AIDL (1-4 were the old AA-picture mirror, now gone):
 *  5 = attach a Surface for the cluster video stream ([ClusterVideo])
 *  6 = detach the cluster Surface
 *  7 = cluster status: replies 1 while the phone is streaming the cluster video, else 0
 *  9 = reconnect active Android Auto using its existing transport (1 accepted, 0 offline, -1 throttled)
 *  8 = cluster shape: replies content width, content height, frame width, frame height as
 *      announced at connect (the phone draws inside, centred), or nothing before that
 */
class HudMirrorService : Service() {
    private var lastReconnect = -7000L

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in 5..9) return super.onTransact(code, data, reply, flags)
            if (!callerAllowed()) {
                AppLog.w("HudMirrorService: refused uid ${getCallingUid()}")
                return false
            }
            when (code) {
                9 -> {
                    // Same caller allowlist as surface attachment. Never starts a disconnected phone.
                    val now = android.os.SystemClock.elapsedRealtime()
                    val accepted = synchronized(this@HudMirrorService) {
                        val connected = com.lenid.zoh.App.provide(this@HudMirrorService).commManager.isConnected
                        if (!connected) 0
                        else if (now - lastReconnect < 7000L) -1
                        else {
                            lastReconnect = now
                            androidx.core.content.ContextCompat.startForegroundService(this@HudMirrorService,
                                Intent(this@HudMirrorService, com.lenid.zoh.aap.AapService::class.java)
                                    .setAction(com.lenid.zoh.aap.AapService.ACTION_RECONNECT))
                            1
                        }
                    }
                    reply?.writeInt(accepted)
                }
                5 -> {
                    ClusterVideo.attachSurface(Surface.CREATOR.createFromParcel(data))
                    AppLog.i("HudMirrorService: cluster surface attached")
                }
                6 -> { ClusterVideo.detachSurface(); AppLog.i("HudMirrorService: cluster surface detached") }
                7 -> reply?.writeInt(if (ClusterVideo.streaming || DirectCarPlayService.clusterStreaming()) 1 else 0)
                8 -> DirectCarPlayService.clusterSize()?.let { (w, h) ->
                    reply?.writeInt(w); reply?.writeInt(h); reply?.writeInt(w); reply?.writeInt(h)
                } ?: ClusterVideo.announced?.let { s ->
                    reply?.writeInt(s.contentWidth); reply?.writeInt(s.contentHeight)
                    reply?.writeInt(s.codecWidth); reply?.writeInt(s.codecHeight)
                }
            }
            return true
        }
    }

    private fun callerAllowed(): Boolean {
        val uid = Binder.getCallingUid()
        return packageManager.getPackagesForUid(uid)?.contains(ROUTE_MAP_PACKAGE) == true
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        ClusterVideo.detachSurface()
        return false
    }

    companion object {
        private const val ROUTE_MAP_PACKAGE = "com.lenid.ohroutemap"
    }
}
