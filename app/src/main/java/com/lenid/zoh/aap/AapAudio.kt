package com.lenid.zoh.aap

import com.lenid.zoh.decoder.audio.CarAudioPlatform
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.lenid.zoh.aap.protocol.AudioConfigs
import com.lenid.zoh.aap.protocol.Channel
import com.lenid.zoh.decoder.audio.AudioSinkCodec
import com.lenid.zoh.decoder.audio.AudioDecoder
import com.lenid.zoh.decoder.audio.AudioDiagnostics
import com.lenid.zoh.decoder.audio.AudioSinkSetupPolicy
import com.lenid.zoh.decoder.audio.AudioStreamCatalog
import com.lenid.zoh.utils.AppLog
import com.lenid.zoh.utils.Settings
import java.util.concurrent.ConcurrentHashMap

internal class AapAudio(
        private val audioDecoder: AudioDecoder,
        audioManager: AudioManager,
        private val settings: Settings) {

    internal val sessionConfig = AudioSessionConfig.from(settings)
    private val staticAudioFocus = sessionConfig.staticFocus
    private val separateAudioStreams = sessionConfig.separateStreams
    // Checked against what this device actually reports, not taken on trust: settings travel
    // between head units, and an id this one does not have would be silence with no message.
    private val mediaAudioStream = AudioStreamCatalog.sanitize(audioManager, sessionConfig.mediaStream)
    private val guidanceAudioStream = AudioStreamCatalog.sanitize(audioManager, sessionConfig.guidanceStream)
    private val systemAudioStream = AudioStreamCatalog.sanitize(audioManager, sessionConfig.systemStream)
    private val audioLatencyMultiplier get() = settings.audioLatencyMultiplier
    private val useAacAudio = sessionConfig.quality == AudioQuality.AAC
    // The codec each sink actually carries, from the phone's Media Sink Setup. The setting alone
    // used to decide, and the band cap now announces AAC the setting knows nothing about.
    private val sinkCodecs = ConcurrentHashMap<Int, AudioSinkCodec>()
    private val defaultCodec = if (useAacAudio) AudioSinkCodec.AAC_LC else AudioSinkCodec.PCM
    private val pcmTiming = mapOf(
        Channel.ID_AUD to AudioTimestampMonitor(),
        Channel.ID_AU1 to AudioTimestampMonitor(),
        Channel.ID_AU2 to AudioTimestampMonitor()
    )
    private val audioQueueCapacity get() = settings.audioQueueCapacity
    private val enableAudioSink = sessionConfig.enabled
    private val attachHwDspEqualizer = sessionConfig.attachHwDspEqualizer

    private val focus = AapAudioFocus(audioDecoder, audioManager, settings, sessionConfig)
    private val decoderSession = focus.decoderSession

    fun shouldHonourProtocolFocusRequest(isRelease: Boolean) = focus.shouldHonourProtocolFocusRequest(isRelease)

    fun postProtocolFocusChange(stream: Int, focusRequest: Int, callback: AudioManager.OnAudioFocusChangeListener) {
        focus.postProtocolFocusChange(stream, focusRequest, callback)
    }

    fun releaseAllFocus() = focus.releaseAllFocus()

    /**
     * Processes a message as an audio stream packet.
     * Returns true if the packet was identified and processed as audio data, false otherwise.
     */
    fun process(message: AapMessage): Boolean {
        if (!AudioMediaPayload.isMedia(message.type)) return false
        val offset = AudioMediaPayload.offset(message)
        if (offset >= 0) {
            if (AudioMediaPayload.requiresAck(message.type)) {
                notePcmTiming(message, message.size - offset)
                decode(message.channel, offset, message.data, message.size - offset)
            } else {
                // CSD is not playback: do not take focus, duck music or feed the jitter bank.
                if (audioDecoder.getTrack(message.channel, decoderSession) == null) {
                    startAudioTrack(message.channel, announcePlayback = false)
                }
                audioDecoder.configure(message.channel, message.data, offset, message.size - offset, decoderSession)
            }
        }
        return true
    }

    private fun notePcmTiming(message: AapMessage, size: Int) {
        val monitor = pcmTiming[message.channel] ?: return
        // AAC timestamps can be repeated for several access units from the same capture batch.
        if ((audioDecoder.sinkCodecFor(message.channel, decoderSession) ?: sinkCodecs[message.channel] ?: defaultCodec).isAac) return
        val format = AudioConfigs.get(message.channel)
        val bytesPerFrame = format.numberOfChannels * format.numberOfBits / 8
        if (bytesPerFrame <= 0 || format.sampleRate <= 0) return
        val durationUs = (size / bytesPerFrame).toLong() * 1_000_000L / format.sampleRate
        val arrivalUs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            SystemClock.elapsedRealtimeNanos() / 1000L
        } else {
            SystemClock.elapsedRealtime() * 1000L
        }
        val report = monitor.onPacket(AudioMediaPayload.timestampUs(message), arrivalUs, durationUs) ?: return
        val line = "AapAudio: ${Channel.name(message.channel)} $report"
        AppLog.i(line)
        if (report.hasGap) AudioDiagnostics.record(arrivalUs / 1000L, line)
    }

    private fun finishPcmTiming(channel: Int, boundary: String) {
        val report = pcmTiming[channel]?.finish() ?: return
        // Navigation often ends before the ten-second periodic report. Flush the partial
        // segment on the ordered control path, without treating Stop time as a packet arrival.
        val line = "AapAudio: ${Channel.name(channel)} $report boundary=$boundary"
        AppLog.i(line)
        if (report.hasGap) AudioDiagnostics.record(SystemClock.elapsedRealtime(), line)
    }

    /**
     * [announcePlayback] is false when the sink is only being built. Announcing takes transient
     * system audio focus, which pauses the car radio, and a sink that has been set up is not a
     * sink that is playing: the phone sets all three up at connect and may never send to two.
     */
    private fun startAudioTrack(channel: Int, announcePlayback: Boolean = true) {
        if (audioDecoder.getTrack(channel, decoderSession) != null) return

        val config = AudioConfigs.get(channel)
        val stream = streamFor(channel)

        val gain = gainFor(channel)

        // The latency preference sets the network reserve for every audio sink. Guidance
        // shares the same delivery stalls as music. Short completed prompts can still drain
        // below the target on Stop; the mixer bounds the wait when Stop has not arrived.
        val effectiveMultiplier = audioLatencyMultiplier

        val fromSetup = sinkCodecs[channel]
        val codec = fromSetup ?: defaultCodec
        val codecSource = if (fromSetup != null) "setup" else "setting"
        AppLog.i("AudioDecoder.start: channel=$channel, stream=$stream, gain=$gain, sampleRate=${config.sampleRate}, numberOfBits=${config.numberOfBits}, numberOfChannels=${config.numberOfChannels}, codec=$codec, source=$codecSource, latencyMultiplier=$effectiveMultiplier, queueCapacity=$audioQueueCapacity, attachHwDspEqualizer=$attachHwDspEqualizer")
        // Static focus can keep the media mixer alive. Sending navigation through that
        // same mixer would give its PCM the media track's attributes and volume group.
        val shareStaticMixer = staticAudioFocus &&
            !(CarAudioPlatform.hasZeekrAudioRoutes && separateAudioStreams && stream != mediaAudioStream)
        audioDecoder.start(channel, stream, config.sampleRate, config.numberOfBits, config.numberOfChannels,
            codec.isAac, gain, effectiveMultiplier, audioQueueCapacity, shareStaticMixer, attachHwDspEqualizer,
            preferAAudio = settings.useAAudioOutput, isAdts = codec == AudioSinkCodec.AAC_LC_ADTS, session = decoderSession)
        if (announcePlayback) audioDecoder.getTrack(channel, decoderSession)?.let {
            focus.onAudioPlaybackStarted(channel, it.playbackOwner)
        }
    }

    /** Records the codec the phone named for [channel] in its Media Sink Setup. */
    fun noteSinkCodec(channel: Int, setupType: Int) {
        if (!Channel.isAudio(channel)) return
        finishPcmTiming(channel, "Setup")
        val codec = AudioSinkCodecPolicy.codecFor(setupType)
        if (codec == null) {
            AppLog.w("AapAudio: sink setup type $setupType on ${Channel.name(channel)} is not an audio codec, keeping codec=$defaultCodec from the setting")
            sinkCodecs.remove(channel)
        } else {
            sinkCodecs[channel] = codec
        }
    }

    /**
     * Build a sink when the phone sets it up, rather than on the first byte of audio.
     *
     * Both paths run on the transport's read thread, but setup happens before the phone streams
     * anything, where building an AudioTrack and, on the AAC path, a whole MediaCodec costs nobody
     * a gap. On the first byte of audio it cost the stream one. Setup is also the only point where
     * this sink's codec is known, so a track kept from a previous session is replaced here.
     *
     * A setup is not always the first of a session though, and a live sink is not replaced on one:
     * [AudioSinkSetupPolicy] carries what that cost.
     */
    fun precreateAudioTrack(channel: Int) {
        if (!Channel.isAudio(channel)) return
        val hasLiveTrack = audioDecoder.getTrack(channel, decoderSession) != null
        if (!AudioSinkSetupPolicy.rebuilds(hasLiveTrack, audioDecoder.sinkCodecFor(channel, decoderSession), sinkCodecs[channel])) {
            AppLog.i("AapAudio: ${Channel.name(channel)} is already set up, keeping the sink it has")
            return
        }
        if (hasLiveTrack) audioDecoder.stop(channel, decoderSession)
        startAudioTrack(channel, announcePlayback = false)
    }

    /** The sink is ready at Setup; Start can warm its output before the first PCM arrives. */
    fun preparePlayback(channel: Int) {
        finishPcmTiming(channel, "Start")
        if (!enableAudioSink || !Channel.isAudio(channel)) return
        audioDecoder.preparePlayback(channel, decoderSession)?.let { focus.onAudioPlaybackStarted(channel, it) }
    }

    private fun decode(channel: Int, start: Int, buf: ByteArray, len: Int) {
        var length = len
        if (length > AUDIO_BUFS_SIZE) {
            AppLog.e("Error audio len: %d  aud_buf_BUFS_SIZE: %d", length, AUDIO_BUFS_SIZE)
            length = AUDIO_BUFS_SIZE
        }

        val track = audioDecoder.getTrack(channel, decoderSession)
        if (track == null) {
            startAudioTrack(channel)
        } else {
            // Cheap and already guarded: it returns at once unless this is the first channel to
            // carry audio. The track may have been built at setup, so this is where focus is taken.
            focus.onAudioPlaybackStarted(channel, track.playbackOwner)
        }

        audioDecoder.decode(channel, buf, start, length, decoderSession)
    }

    private fun gainFor(channel: Int): Float {
        val offset = when (channel) {
            Channel.ID_AUD -> settings.mediaVolumeOffset
            Channel.ID_AU1 -> settings.guidanceVolumeOffset
            Channel.ID_AU2 -> settings.systemVolumeOffset
            else -> 0
        }
        return (1.0f + (offset / 100.0f)).coerceIn(0.0f, 2.0f)
    }

    fun updateGains() {
        val mediaGain = gainFor(Channel.ID_AUD)
        val guidanceGain = gainFor(Channel.ID_AU1)
        val systemGain = gainFor(Channel.ID_AU2)

        audioDecoder.setGain(Channel.ID_AUD, mediaGain, decoderSession)
        audioDecoder.setGain(Channel.ID_AU1, guidanceGain, decoderSession)
        audioDecoder.setGain(Channel.ID_AU2, systemGain, decoderSession)
    }

    internal fun streamFor(channel: Int): Int = AudioConfigs.stream(
        channel, separateAudioStreams, mediaAudioStream, guidanceAudioStream, systemAudioStream
    )

    internal fun needsSessionRestart(): Boolean = sessionConfig != AudioSessionConfig.from(settings)

    fun restartAudio() {
        AppLog.i("AapAudio: Restarting all audio tracks")
        pcmTiming.keys.forEach { finishPcmTiming(it, "Restart") }
        // sinkCodecs is kept: the phone sets a sink up once per session, and a restarted track
        // still carries the codec that setup named.
        audioDecoder.stop(decoderSession)
    }

    fun stopAudio(channel: Int) {
        finishPcmTiming(channel, "Stop")
        AppLog.i("Audio Stop: " + Channel.name(channel))
        // The mixer drains buffered speech and controls media ducking on its render clock.
        // Keep the decoder/output alive for the next prompt or media resume.
        audioDecoder.pause(channel, decoderSession)
        focus.onAudioPlaybackStopped(channel)
    }

    /**
     * Park all audio channels and release transient playback focus (e.g. device sleep).
     * Channels will resume cleanly when new audio packets arrive.
     */
    fun pauseAllAudio() {
        AppLog.i("AapAudio: Pausing all audio tracks for sleep")
        pcmTiming.keys.forEach { finishPcmTiming(it, "Sleep") }
        audioDecoder.pauseAll(decoderSession)
        focus.releaseForSleep()
    }

    companion object {
        private const val AUDIO_BUFS_SIZE = 65536 * 4  // Up to 256 Kbytes
    }
}
