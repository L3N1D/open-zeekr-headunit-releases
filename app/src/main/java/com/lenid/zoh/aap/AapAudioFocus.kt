package com.lenid.zoh.aap

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lenid.zoh.aap.protocol.Channel
import com.lenid.zoh.aap.protocol.proto.Control
import com.lenid.zoh.decoder.audio.AudioDecoder
import com.lenid.zoh.decoder.audio.CarAudioPlatform
import com.lenid.zoh.decoder.audio.PlaybackFocusLease
import com.lenid.zoh.decoder.audio.PlaybackFocusPolicy
import com.lenid.zoh.utils.AppLog
import com.lenid.zoh.utils.Settings

/** Owns the system focus clients and decoder playback lease for one AA session. */
internal class AapAudioFocus(
    private val audioDecoder: AudioDecoder,
    private val audioManager: AudioManager,
    private val settings: Settings,
    sessionConfig: AudioSessionConfig
) {
    private val staticAudioFocus = sessionConfig.staticFocus
    private val enableAudioSink = sessionConfig.enabled
    private val playbackFocusMode = sessionConfig.focusMode

    private var audioFocusRequest: AudioFocusRequest? = null
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var protocolFocusCallback: AudioManager.OnAudioFocusChangeListener? = null
    // AudioManager identifies focus by listener, not by AudioFocusRequest object. Each session
    // uses one explicit instance so requests replace its client without sharing another session's.
    private val protocolFocusListener = object : AudioManager.OnAudioFocusChangeListener {
        override fun onAudioFocusChange(change: Int) {
            protocolFocusCallback?.onAudioFocusChange(change)
        }
    }

    @Volatile
    private var playbackFocusRequest: AudioFocusRequest? = null
    @Volatile
    private var legacyPlaybackFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    // Dynamic-mode playback focus: some phones never send an AudioFocusRequestNotification(GAIN)
    // when media starts (the always-grant handshake makes them assume the head unit always holds
    // focus), so relying on the protocol notification alone leaves the car radio playing alongside
    // AA audio. Instead we hold system audio focus for as long as any AA audio channel is actively
    // playing and release it when the last one stops. Static mode manages focus permanently and is
    // left untouched.
    //
    // Whether we take it at all is PlaybackFocusPolicy's call: on a head unit that is also the
    // phone's Bluetooth A2DP sink, the focus grab makes the sink service AVRCP-pause that same
    // phone, silencing the stream we are playing. AUTO finds that out by trying and watching, and
    // the answer is remembered in settings so the trial happens once per head unit.
    private val playbackLease = PlaybackFocusLease()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val drainPollScheduled = java.util.concurrent.atomic.AtomicBoolean()
    private val drainPoll = object : Runnable {
        override fun run() {
            releaseDrainedPlaybackFocus(SystemClock.elapsedRealtime())
            drainPollScheduled.set(false)
            if (playbackLease.snapshot().isNotEmpty()) scheduleDrainPoll()
        }
    }

    private fun releaseDrainedPlaybackFocus(nowMs: Long) {
        for ((channel, activity) in playbackLease.snapshot()) {
            if (audioDecoder.isQuiescent(channel, activity.owner, nowMs) && playbackLease.release(channel, activity)) {
                holdingPlaybackFocus = false
                releasePlaybackFocus()
            }
        }
    }

    private fun scheduleDrainPoll() {
        if (drainPollScheduled.compareAndSet(false, true)) mainHandler.postDelayed(drainPoll, 50)
    }

    val decoderSession = audioDecoder.openSession(
        AudioDecoder.PlaybackCallbacks(
            activity = ::onAudioPlaybackStarted,
            registered = { channel, owner -> playbackLease.register(channel, owner)?.let(::postPlaybackRelease) },
            retired = { channel, owner -> playbackLease.retire(channel, owner)?.let(::postPlaybackRelease) },
            canRender = { staticAudioFocus || !enableAudioSink ||
                playbackLease.canRender(SystemClock.elapsedRealtime()) },
            onSessionClosed = {
                playbackLease.close()
                // Post before the shared output's bounded join; all resources belong to this AapAudio.
                mainHandler.post { releaseAllFocusOnMain() }
            }
        )
    )

    private val playbackFocusListener = object : AudioManager.OnAudioFocusChangeListener {
        override fun onAudioFocusChange(change: Int) {
            AppLog.i("AapAudio: playback audio focus changed: $change")
        }
    }

    @Volatile
    private var holdingPlaybackFocus = false
    @Volatile
    private var focusAcquiredAtMs = 0L
    @Volatile
    private var selfDefeatingStops = 0
    @Volatile
    private var selfDefeatingLatched = settings.playbackFocusSelfDefeating

    /** Which of the gates said no, so a reporter log names it instead of leaving it to be inferred. */
    private fun declineReason(): String = when {
        staticAudioFocus -> "static audio focus holds it instead"
        !enableAudioSink -> "the audio sink is off"
        // The mode is asked first because only AUTO consults the latch. Asking the latch first read
        // a persisted flag out to every mode, so a NEVER decline reported a reason it never used.
        playbackFocusMode != PlaybackFocusPolicy.Mode.AUTO -> "mode=$playbackFocusMode"
        selfDefeatingLatched -> "taking it stops this phone's own playback (mode=AUTO, learned)"
        else -> "mode=$playbackFocusMode"
    }

    private fun shouldAcquirePlaybackFocus(): Boolean = PlaybackFocusPolicy.shouldAcquire(
        mode = playbackFocusMode,
        staticAudioFocus = staticAudioFocus,
        audioSinkEnabled = enableAudioSink,
        isAudioChannel = true,
        selfDefeatingLatched = selfDefeatingLatched
    )

    /**
     * Whether a focus request the phone asked for over the protocol should reach the system.
     *
     * [AapControl] answers every AudioFocusRequestNotification with an always-grant reply, which is
     * what keeps AA routing audio to us; separately it asks the system for the focus the phone
     * wanted, so other apps on the head unit duck. That second half is the same act that makes an
     * A2DP sink AVRCP-pause the phone we project, and it honours GAIN as a *permanent* grab, so it
     * needs the same rule as the playback path.
     *
     * RELEASE is never gated: abandoning focus must always work, or a grab from before the link
     * came up would be stranded for the rest of the session.
     *
     * The latch gates this path but is never armed by it: arming happens in [onAudioPlaybackStopped],
     * which only runs while the playback path holds focus. So this path follows what that one
     * learned rather than learning anything itself.
     */
    fun shouldHonourProtocolFocusRequest(isRelease: Boolean): Boolean {
        if (isRelease) return true

        // isAudioChannel: the notification arrives on the control channel, but the question being
        // asked is about audio focus. The flag means "this is an audio-focus decision", not "this
        // message came in on an audio channel".
        val honour = shouldAcquirePlaybackFocus()

        if (!honour) {
            AppLog.i("AapAudio: phone asked for audio focus - leaving system audio focus alone " +
                    "(${declineReason()})")
        }
        return honour
    }

    /** AapControl replies synchronously; system focus, including static startup, runs on main. */
    fun postProtocolFocusChange(stream: Int, focusRequest: Int, callback: AudioManager.OnAudioFocusChangeListener) {
        mainHandler.post {
            if (!playbackLease.isOpen()) return@post
            try { requestFocusChange(stream, focusRequest, callback) }
            catch (e: Exception) { AppLog.e("AapAudio: protocol focus request failed", e) }
            // releaseAllFocus also posts cleanup after invalidating this session. A Binder call
            // already in flight is followed by that cleanup on the same main queue.
        }
    }

    /** Called on main for protocol requests and CommManager's permanent static-focus request. */
    private fun requestFocusChange(stream: Int, focusRequest: Int, callback: AudioManager.OnAudioFocusChangeListener): Int {
        AppLog.i("Audio Focus Request: stream=$stream, type=$focusRequest")
        val isRelease = focusRequest == Control.AudioFocusRequestNotification.AudioFocusRequestType.RELEASE_VALUE
        if (isRelease) retainPlaybackFocusBeforeProtocolRelease()
        else protocolFocusCallback = callback

        var result = AudioManager.AUDIOFOCUS_REQUEST_FAILED

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { // API 26+
            if (focusRequest == Control.AudioFocusRequestNotification.AudioFocusRequestType.RELEASE_VALUE) {
                AppLog.i("Releasing audio focus")
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
                result = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                val usage = when (stream) {
                    AudioManager.STREAM_NOTIFICATION -> AudioAttributes.USAGE_NOTIFICATION
                    AudioManager.STREAM_VOICE_CALL -> AudioAttributes.USAGE_VOICE_COMMUNICATION
                    CarAudioPlatform.NAVIGATION_STREAM -> if (CarAudioPlatform.hasZeekrAudioRoutes)
                        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE else AudioAttributes.USAGE_MEDIA
                    else -> AudioAttributes.USAGE_MEDIA
                }

                val audioAttributes = AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(if (usage == AudioAttributes.USAGE_MEDIA) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()

                audioFocusRequest = AudioFocusRequest.Builder(focusRequest)
                        .setAudioAttributes(audioAttributes)
                        .setWillPauseWhenDucked(false)
                        .setOnAudioFocusChangeListener(protocolFocusListener)
                        .build()

                result = audioManager.requestAudioFocus(audioFocusRequest!!)
                AppLog.i("Audio focus request result: ${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "FAILED ($result)"}")
            }
        } else { // API < 26
            @Suppress("DEPRECATION")
            result = when (focusRequest) {
                Control.AudioFocusRequestNotification.AudioFocusRequestType.RELEASE_VALUE -> {
                    legacyFocusListener?.let { audioManager.abandonAudioFocus(it) }
                    legacyFocusListener = null
                    AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }
                Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_VALUE -> {
                    legacyFocusListener = protocolFocusListener
                    audioManager.requestAudioFocus(protocolFocusListener, stream, AudioManager.AUDIOFOCUS_GAIN)
                }
                Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_TRANSIENT_VALUE -> {
                    legacyFocusListener = protocolFocusListener
                    audioManager.requestAudioFocus(protocolFocusListener, stream, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                }
                Control.AudioFocusRequestNotification.AudioFocusRequestType.GAIN_TRANSIENT_MAY_DUCK_VALUE -> {
                    legacyFocusListener = protocolFocusListener
                    audioManager.requestAudioFocus(protocolFocusListener, stream, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                }
                else -> AudioManager.AUDIOFOCUS_REQUEST_FAILED
            }
            AppLog.i("Audio focus request result (legacy): ${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "FAILED"}")
        }
        if (!isRelease && focusRequest == AudioManager.AUDIOFOCUS_GAIN &&
                result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) holdingPlaybackFocus = false
        if (isRelease) protocolFocusCallback = null
        return result
    }

    private fun retainPlaybackFocusBeforeProtocolRelease() {
        releaseDrainedPlaybackFocus(SystemClock.elapsedRealtime())
        if (playbackLease.snapshot().isEmpty() || !shouldAcquirePlaybackFocus()) return
        // A protocol permanent GAIN removes the separate playback client from Android's stack.
        // Refresh it before abandoning protocol focus so pending PCM has no focus-free interval.
        // holdingPlaybackFocus cannot prove that the client survived that permanent GAIN.
        focusAcquiredAtMs = SystemClock.elapsedRealtime()
        try { holdingPlaybackFocus = requestPlaybackFocus() }
        catch (e: Exception) {
            holdingPlaybackFocus = false
            AppLog.e("AapAudio: cannot retain playback focus at protocol release", e)
        }
        // Retirement can post a release before this request is published, capturing no resource.
        // Recheck after Binder returns and abandon the current request if demand disappeared.
        if (!playbackLease.isOpen() || playbackLease.snapshot().isEmpty()) {
            holdingPlaybackFocus = false
            releasePlaybackFocus()
        }
    }

    /**
     * Use transient gain for dynamic playback: permanent GAIN sends other players (for example
     * the car radio) a permanent loss, so they may not resume when we abandon it. Transient loss
     * lets them pause and resume once all AA output drains. Static focus uses its separate path.
     */
    private fun requestPlaybackFocus(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()

            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(audioAttributes)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(playbackFocusListener)
                    .build()
            playbackFocusRequest = request

            val result = audioManager.requestAudioFocus(request)
            AppLog.i("AapAudio: Playback transient focus request result: ${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "FAILED ($result)"}")
            return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            legacyPlaybackFocusListener = playbackFocusListener
            @Suppress("DEPRECATION")
            val result = audioManager.requestAudioFocus(playbackFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            AppLog.i("AapAudio: Playback transient focus request result (legacy): ${if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) "GRANTED" else "FAILED"}")
            return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun releasePlaybackFocus(
        expectedRequest: AudioFocusRequest? = playbackFocusRequest,
        expectedLegacyListener: AudioManager.OnAudioFocusChangeListener? = legacyPlaybackFocusListener
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            expectedRequest?.let {
                AppLog.i("AapAudio: Releasing playback transient audio focus")
                audioManager.abandonAudioFocusRequest(it)
            }
            if (playbackFocusRequest === expectedRequest) playbackFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            expectedLegacyListener?.let {
                AppLog.i("AapAudio: Releasing playback transient audio focus (legacy)")
                audioManager.abandonAudioFocus(it)
            }
            if (legacyPlaybackFocusListener === expectedLegacyListener) legacyPlaybackFocusListener = null
        }
    }

    /** Registration retirement uses the same revision and resource checks as sleep release. */
    private fun postPlaybackRelease(version: Long) {
        val request = playbackFocusRequest
        val listener = legacyPlaybackFocusListener
        mainHandler.post {
            if (!playbackLease.acceptsRelease(version)) return@post
            holdingPlaybackFocus = false
            releasePlaybackFocus(request, listener)
        }
    }

    fun releaseForSleep() {
        postPlaybackRelease(playbackLease.clear())
    }

    fun releaseAllFocus() {
        AppLog.i("AapAudio: Releasing all audio focus.")
        audioDecoder.closeSession(decoderSession)
    }

    private fun releaseAllFocusOnMain() {
        // The latch is a property of the head unit, so it comes back from settings rather than
        // clearing: a unit that pauses the phone when we take focus does it on every connection,
        // and re-running the trial each time would cost the user the same interrupted tracks again.
        holdingPlaybackFocus = false
        focusAcquiredAtMs = 0L
        selfDefeatingStops = 0
        selfDefeatingLatched = settings.playbackFocusSelfDefeating
        protocolFocusCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
            playbackFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            playbackFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            legacyFocusListener?.let { audioManager.abandonAudioFocus(it) }
            legacyFocusListener = null
            @Suppress("DEPRECATION")
            legacyPlaybackFocusListener?.let { audioManager.abandonAudioFocus(it) }
            legacyPlaybackFocusListener = null
        }
    }

    fun onAudioPlaybackStarted(channel: Int, owner: Any) {
        if (staticAudioFocus || !enableAudioSink || !Channel.isAudio(channel)) return
        // Keep ownership bookkeeping separate from AudioService Binder work. This entry point
        // can run on the receive path; requesting focus inline would stall incoming audio while
        // Android or a vendor service is slow. The posted request rechecks its lease so an old
        // channel cannot acquire focus after teardown or release a replacement's playback.
        val request = playbackLease.activity(channel, owner, SystemClock.elapsedRealtime())
        scheduleDrainPoll()
        if (request == null) return
        mainHandler.post {
            if (!playbackLease.accepts(request)) return@post
            val acquire = shouldAcquirePlaybackFocus()
            var granted = false
            if (acquire) {
                // A new lease can invalidate a queued sleep release while the system focus
                // resource is still held. Reuse it instead of overwriting/leaking its identity.
                if (holdingPlaybackFocus) granted = true
                else {
                    focusAcquiredAtMs = SystemClock.elapsedRealtime()
                    try { granted = requestPlaybackFocus() }
                    catch (e: Exception) { AppLog.e("AapAudio: playback focus request failed", e) }
                }
            } else {
                releasePlaybackFocus()
                AppLog.i("AapAudio: playback without system focus (${declineReason()})")
            }
            if (playbackLease.complete(request)) holdingPlaybackFocus = granted
            else {
                // Teardown, quiet drain or timeout invalidated an in-flight Binder request.
                holdingPlaybackFocus = false
                releasePlaybackFocus()
            }
        }
    }

    /**
     * Stop diagnostics use the protocol clock; focus release waits for actual output progress.
     * Releasing on the last wire Stop can let the radio resume over buffered prompt tails.
     * The drain poll releases dynamic focus only after the current owners become quiescent;
     * stale owners cannot release a replacement channel's claim.
     */
    fun onAudioPlaybackStopped(channel: Int) {
        if (staticAudioFocus || !enableAudioSink || !Channel.isAudio(channel)) return
        if (holdingPlaybackFocus) noteStopWhileHoldingFocus(channel)
        scheduleDrainPoll()
    }

    /**
     * Watches for the pathology AUTO is trying out: the media channel closing again almost as soon
     * as we took focus, because the phone stopped its own playback in response. Two of those in a
     * row and we stop asking for focus, so the session settles instead of cycling every few seconds.
     *
     * The answer is written to settings because it describes the head unit, not this connection.
     * Re-picking the focus mode clears it, which is the way back if the two stops were a coincidence.
     */
    private fun noteStopWhileHoldingFocus(channel: Int) {
        if (selfDefeatingLatched || focusAcquiredAtMs == 0L) return

        val elapsedMs = SystemClock.elapsedRealtime() - focusAcquiredAtMs
        if (!PlaybackFocusPolicy.countsAsSelfDefeating(channel == Channel.ID_AUD, elapsedMs)) {
            selfDefeatingStops = 0
            return
        }

        selfDefeatingStops++
        AppLog.d("AapAudio: media stopped ${elapsedMs}ms after taking audio focus " +
                "($selfDefeatingStops/${PlaybackFocusPolicy.SELF_DEFEATING_LIMIT})")
        if (selfDefeatingStops >= PlaybackFocusPolicy.SELF_DEFEATING_LIMIT) {
            selfDefeatingLatched = true
            settings.playbackFocusSelfDefeating = true
            AppLog.w("AapAudio: taking system audio focus is stopping the phone's own playback " +
                    "(the head unit is most likely its Bluetooth audio sink) - not acquiring it again, " +
                    "on this or a later connection, until the focus mode is re-picked")
        }
    }
}
