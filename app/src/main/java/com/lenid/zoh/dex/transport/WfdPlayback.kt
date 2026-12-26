package com.lenid.zoh.dex.transport

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** All codecs/AudioTrack belong to the media thread, including mute and release. */
internal class WfdPlayback(
    private val surface: Surface,
    private val audioEnabled: () -> Boolean,
    private val firstPicture: () -> Unit,
    private val videoSize: (Int, Int) -> Unit,
) : AutoCloseable {
    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var track: AudioTrack? = null
    private val videoInfo = MediaCodec.BufferInfo()
    private val audioInfo = MediaCodec.BufferInfo()
    private var firstReported = false
    private var trackRate = 0

    fun sample(type: Int, bytes: ByteArray, offset: Int, ptsUs: Long) {
        when (type) {
            WfdMedia.AVC -> {
                val codec = video ?: decoder(
                    MediaFormat.createVideoFormat("video/avc", 1280, 720).apply {
                        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, WfdMedia.MAX_PES)
                    }, surface
                ).also { video = it }
                submit(codec, bytes, offset, bytes.size - offset, ptsUs)
            }
            WfdMedia.AAC -> if (audioEnabled()) aac(bytes, offset, ptsUs)
            WfdMedia.LPCM -> if (audioEnabled()) pcm(bytes, offset)
        }
    }

    private fun decoder(format: MediaFormat, surface: Surface?): MediaCodec {
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
            return codec
        } catch (e: Exception) {
            codec.release()
            throw e
        }
    }

    private fun submit(codec: MediaCodec, b: ByteArray, offset: Int, length: Int, ptsUs: Long) {
        drain()
        val index = codec.dequeueInputBuffer(8_000)
        if (index < 0) return
        val input = requireNotNull(codec.getInputBuffer(index))
        input.clear()
        if (length > input.remaining()) {
            codec.queueInputBuffer(index, 0, 0, ptsUs, 0)
            return
        }
        input.put(b, offset, length)
        codec.queueInputBuffer(index, 0, length, ptsUs, 0)
    }

    fun drain() {
        if (!audioEnabled() && (audio != null || track != null)) releaseAudio()
        video?.let { codec ->
            while (true) {
                val index = codec.dequeueOutputBuffer(videoInfo, 0)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    fun dimension(low: String, high: String, ordinary: String) =
                        if (f.containsKey(low) && f.containsKey(high)) f.getInteger(high)-f.getInteger(low)+1
                        else f.getInteger(ordinary)
                    videoSize(dimension("crop-left", "crop-right", MediaFormat.KEY_WIDTH),
                        dimension("crop-top", "crop-bottom", MediaFormat.KEY_HEIGHT))
                    continue
                }
                if (index < 0) break
                val frame = videoInfo.flags and (MediaCodec.BUFFER_FLAG_CODEC_CONFIG or MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0
                codec.releaseOutputBuffer(index, frame)
                if (frame && !firstReported) { firstReported = true; firstPicture() }
            }
        }
        audio?.let { codec ->
            while (true) {
                val index = codec.dequeueOutputBuffer(audioInfo, 0)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (index < 0) break
                try {
                    val out = codec.getOutputBuffer(index) ?: continue
                    out.position(audioInfo.offset)
                    out.limit(audioInfo.offset + audioInfo.size)
                    track?.write(out, out.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
            }
        }
    }

    private fun aac(d: ByteArray, offset: Int, ptsUs: Long) {
        var p = offset
        var pts = ptsUs
        while (p+7 <= d.size && d[p].toInt() and 255 == 255 && d[p+1].toInt() and 0xf6 == 0xf0) {
            val head = if (d[p+1].toInt() and 1 == 0) 9 else 7
            val frame = ((d[p+3].toInt() and 3) shl 11) or ((d[p+4].toInt() and 255) shl 3) or ((d[p+5].toInt() and 255) shr 5)
            if (frame <= head || p+frame > d.size) return
            val sf = (d[p+2].toInt() ushr 2) and 15
            val ch = ((d[p+2].toInt() and 1) shl 2) or ((d[p+3].toInt() ushr 6) and 3)
            val aot = ((d[p+2].toInt() ushr 6) and 3) + 1
            if (sf != 3 || ch != 2 || aot != 2) return // WFD AAC-LC 48 kHz stereo
            val codec = audio ?: decoder(MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 2).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(((aot shl 3) or (sf ushr 1)).toByte(),
                    (((sf and 1) shl 7) or (ch shl 3)).toByte())))
            }, null).also { audio = it }
            audioTrack(48000)
            if (!audioEnabled()) return
            // A focus change is acted on when the media loop next drains.
            val idx = codec.dequeueInputBuffer(0)
            if (idx >= 0) {
                val buffer = requireNotNull(codec.getInputBuffer(idx))
                buffer.clear()
                val count = if (frame-head <= buffer.remaining()) frame-head else 0
                buffer.put(d, p+head, count)
                codec.queueInputBuffer(idx, 0, count, pts, 0)
            }
            p += frame
            pts += 1024_000_000L / 48000
        }
    }

    private fun pcm(d: ByteArray, p: Int) {
        if (p+4 > d.size || d[p].toInt() and 255 != 0xa0 || d[p+3].toInt() and 0xff != 0x11) return
        val count = (d[p+1].toInt() and 255) * 80 * 2 // samples in 16-bit stereo access units
        if (count == 0 || count*2 > d.size-p-4) return
        val samples = ShortArray(count)
        ByteBuffer.wrap(d, p+4, count*2).order(ByteOrder.BIG_ENDIAN).asShortBuffer().get(samples)
        audioTrack(48000).write(samples, 0, count, AudioTrack.WRITE_NON_BLOCKING)
    }

    private fun audioTrack(rate: Int): AudioTrack {
        if (trackRate != rate || track == null) {
            track?.release()
            val minSize = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(maxOf(minSize, rate*4/10)).build()
            trackRate = rate
            track!!.play()
        }
        return requireNotNull(track)
    }

    private fun releaseAudio() {
        // pause/flush discards sound already buffered before focus loss.
        track?.let { t ->
            try { t.pause(); t.flush() } finally { t.release() }
        }
        track = null
        audio?.release()
        audio = null
    }

    override fun close() {
        try { releaseAudio() } finally { video?.release(); video = null }
    }
}
