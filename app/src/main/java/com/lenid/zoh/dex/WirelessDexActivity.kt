package com.lenid.zoh.dex

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.lenid.zoh.App
import com.lenid.zoh.R
import com.lenid.zoh.app.BaseActivity
import com.lenid.zoh.carplay.DirectCarPlayService
import com.lenid.zoh.dex.transport.DexStreamReceiver
import com.lenid.zoh.dongle.DongleService

/** A user-initiated foreground receiver. The other projection services own their own sessions. */
@RequiresApi(30)
class WirelessDexActivity : BaseActivity(), SurfaceHolder.Callback {
    private lateinit var screen: FrameLayout
    private lateinit var video: SurfaceView
    private lateinit var panel: View
    private lateinit var status: TextView
    private lateinit var resume: Button
    private lateinit var action: Button
    private lateinit var discovery: WirelessDexDiscovery
    private val main = Handler(Looper.getMainLooper())
    private var foreground = false
    private var listening = false
    private var permissionGrantedForStart = false
    private var peer: DexPeer? = null
    private var stream: DexStreamReceiver? = null
    private var generation = 0L
    private var audioFocus: AudioFocusRequest? = null
    private var waitingForCallEnd = false
    private var videoWidth = 1280
    private var videoHeight = 720

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionGrantedForStart = hasPermission()
        if (permissionGrantedForStart && foreground) begin()
        else if (!permissionGrantedForStart) show(R.string.dex_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wireless_dex)
        screen = findViewById(R.id.dex_display)
        video = findViewById(R.id.dex_video)
        panel = findViewById(R.id.dex_panel)
        status = findViewById(R.id.dex_status)
        action = findViewById(R.id.dex_action)
        resume = findViewById(R.id.dex_resume)
        resume.setOnClickListener { panel.visibility = View.GONE }
        findViewById<View>(R.id.dex_back).setOnClickListener { finish() }
        discovery = WirelessDexDiscovery(this, ::projectionBusy, ::discoveryChanged)
        screen.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitVideo() }
        video.holder.addCallback(this)
        action.setOnClickListener {
            if (listening) end(R.string.dex_intro)
            else if (projectionBusy()) show(R.string.dex_busy)
            else if (hasPermission()) begin()
            else {
                val required = WirelessDexDiscovery.requiredRuntimePermission()
                // Android 12 requires both in one prompt to let the user grant precise location.
                permissions.launch(if (Build.VERSION.SDK_INT >= 31 && required == Manifest.permission.ACCESS_FINE_LOCATION)
                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, required) else arrayOf(required))
            }
        }
        // The system Back control also exits while the desktop occupies the full app window.
        video.setOnClickListener { if (video.keepScreenOn) show(R.string.dex_playing, playingControls = true) }
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(this,
        WirelessDexDiscovery.requiredRuntimePermission()) == PackageManager.PERMISSION_GRANTED

    private fun projectionBusy() = App.provide(this).commManager.isBusy ||
        DirectCarPlayService.sessionRunning() || DongleService.state.value.active

    override fun onStart() {
        super.onStart()
        foreground = true
        if (permissionGrantedForStart) begin()
    }

    override fun onStop() {
        foreground = false
        permissionGrantedForStart = false
        end(R.string.dex_intro)
        super.onStop()
    }

    private fun begin() {
        permissionGrantedForStart = false
        if (!foreground || listening) return
        if (projectionBusy()) { show(R.string.dex_busy); return }
        listening = true
        show(R.string.dex_phone)
        main.post(checkProjection)
        discovery.start()
    }

    private val checkProjection = object : Runnable {
        override fun run() {
            if (!listening) return
            if (projectionBusy()) {
                end(R.string.dex_busy)
                return
            }
            if (waitingForCallEnd) acquireAudioFocus(generation)
            main.postDelayed(this, 750)
        }
    }

    private fun discoveryChanged(state: WirelessDexDiscovery.State) {
        if (!listening) return
        when (state) {
            is WirelessDexDiscovery.State.Unavailable -> end(reasonText(state.reason))
            is WirelessDexDiscovery.State.Waiting -> {
                peer = null
                stopStream()
                show(reasonText(state.reason))
            }
            is WirelessDexDiscovery.State.Ready -> {
                if (peer != state.peer) stopStream()
                peer = state.peer
                connectIfReady()
            }
        }
    }

    private fun connectIfReady() {
        val sender = peer ?: return
        if (!listening || !foreground || stream != null || !video.holder.surface.isValid) return
        if (projectionBusy()) { end(R.string.dex_busy); return }
        val ticket = ++generation
        val receiver = DexStreamReceiver(sender.address, sender.port, video.holder.surface, { message ->
            main.post { if (ticket == generation && listening) transportChanged(message, ticket) }
        }, { width, height ->
            main.post {
                if (ticket == generation && width > 0 && height > 0) {
                    videoWidth = width
                    videoHeight = height
                    fitVideo()
                }
            }
        })
        stream = receiver
        show(R.string.dex_connecting)
        receiver.start(sender.localAddress)
    }

    private fun transportChanged(message: String, ticket: Long) {
        when (message) {
            "CONNECTING" -> show(R.string.dex_connecting)
            "NEGOTIATING" -> show(R.string.dex_negotiating)
            "PLAYING" -> {
                if (projectionBusy()) { end(R.string.dex_busy); return }
                panel.visibility = View.GONE
                video.keepScreenOn = true
                acquireAudioFocus(ticket)
            }
            "CLOSED" -> end(R.string.dex_closed)
            "PROTECTED_CONTENT" -> end(R.string.dex_protected)
            "ERROR" -> end(R.string.dex_error)
        }
    }

    private fun acquireAudioFocus(ticket: Long) {
        if (audioFocus != null) return
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        waitingForCallEnd = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
        if (waitingForCallEnd) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setWillPauseWhenDucked(true)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener({ change ->
                if (ticket == generation) stream?.setAudioEnabled(change == AudioManager.AUDIOFOCUS_GAIN)
            }, main)
            .build()
        audioFocus = request
        stream?.setAudioEnabled(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
    }

    private fun fitVideo() {
        if (screen.width <= 0 || screen.height <= 0) return
        val scale = minOf(screen.width.toDouble() / videoWidth, screen.height.toDouble() / videoHeight)
        val width = (videoWidth * scale).toInt().coerceAtLeast(1)
        val height = (videoHeight * scale).toInt().coerceAtLeast(1)
        val params = video.layoutParams
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            video.layoutParams = params
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = connectIfReady()
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = connectIfReady()
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopStream()
        if (listening) show(R.string.dex_connecting)
    }

    private fun stopStream() {
        generation++
        val old = stream
        stream = null
        old?.setAudioEnabled(false)
        old?.close()
        audioFocus?.let { (getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        audioFocus = null
        waitingForCallEnd = false
        video.keepScreenOn = false
    }

    private fun end(message: Int) {
        val wasListening = listening
        listening = false
        main.removeCallbacks(checkProjection)
        if (wasListening) discovery.stop()
        peer = null
        stopStream()
        show(message)
    }

    private fun show(message: Int, playingControls: Boolean = false) {
        panel.visibility = View.VISIBLE
        resume.visibility = if (playingControls) View.VISIBLE else View.GONE
        status.setText(message)
        action.setText(if (listening) R.string.dex_stop else R.string.dex_start)
    }
}

private fun reasonText(reason: WirelessDexDiscovery.Reason): Int = when (reason) {
    WirelessDexDiscovery.Reason.UNSUPPORTED_ANDROID -> R.string.dex_android
    WirelessDexDiscovery.Reason.WIFI_DIRECT_UNAVAILABLE -> R.string.dex_no_p2p
    WirelessDexDiscovery.Reason.PERMISSION_REQUIRED -> R.string.dex_permission
    WirelessDexDiscovery.Reason.LOCATION_DISABLED -> R.string.dex_location
    WirelessDexDiscovery.Reason.PROJECTION_BUSY -> R.string.dex_busy
    WirelessDexDiscovery.Reason.WIFI_DIRECT_DISABLED -> R.string.dex_wifi
    WirelessDexDiscovery.Reason.SINK_NOT_ADVERTISED -> R.string.dex_no_sink
    WirelessDexDiscovery.Reason.WAITING_FOR_PHONE -> R.string.dex_phone
    WirelessDexDiscovery.Reason.WAITING_FOR_GROUP -> R.string.dex_group
    WirelessDexDiscovery.Reason.WAITING_FOR_ADDRESS -> R.string.dex_address
    WirelessDexDiscovery.Reason.AMBIGUOUS_SOURCE -> R.string.dex_ambiguous
    WirelessDexDiscovery.Reason.CLIENT_ADDRESS_UNAVAILABLE -> R.string.dex_client_address
    WirelessDexDiscovery.Reason.CHANNEL_LOST -> R.string.dex_channel
    WirelessDexDiscovery.Reason.DISCOVERY_FAILED -> R.string.dex_discovery_failed
}
