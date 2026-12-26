package com.lenid.autokit

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface

/** Owns the CPC200 H.264 decoder, USB frame input and render thread for one output surface. */
abstract class Cpc200VideoDecoder(
    private val requestKeyframe: () -> Unit,
    private val onFrameSize: (width: Int, height: Int) -> Unit,
    private val drainThreadName: String,
) {
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var waitKeyframe = true
    private var drainThread: Thread? = null
    @Volatile var hasFrames = false
        private set

    protected abstract fun createCodec(format: MediaFormat): MediaCodec
    protected abstract fun logDecoderStarted(codec: MediaCodec, width: Int, height: Int)
    protected abstract fun logFeedError(error: Exception)
    protected open fun setDrainThreadPriority() {}

    @Synchronized
    fun setSurface(s: Surface?) {
        stopCodec()
        surface = s
        hasFrames = false
        if (s != null) requestKeyframe()
    }

    /** Called from the dongle's USB reader thread. */
    @Synchronized
    fun feed(payload: ByteArray) {
        if (payload.size <= Cpc200VideoFrame.HEADER_BYTES) return
        val target = surface ?: return
        val frameWidth = Cpc200VideoFrame.readInt(payload, 0)
        val frameHeight = Cpc200VideoFrame.readInt(payload, 4)
        if (codec == null || frameWidth != width || frameHeight != height) {
            stopCodec()
            startCodec(target, frameWidth, frameHeight)
            onFrameSize(frameWidth, frameHeight)
        }
        if (waitKeyframe) {
            if (!Cpc200VideoFrame.containsSps(payload)) {
                requestKeyframe()
                return
            }
            waitKeyframe = false
        }
        val active = codec ?: return
        try {
            val index = active.dequeueInputBuffer(50_000)
            if (index < 0) return
            val buffer = active.getInputBuffer(index)!!
            buffer.clear()
            val length = minOf(payload.size - Cpc200VideoFrame.HEADER_BYTES, buffer.remaining())
            buffer.put(payload, Cpc200VideoFrame.HEADER_BYTES, length)
            active.queueInputBuffer(index, 0, length, System.nanoTime() / 1000, 0)
        } catch (error: Exception) {
            logFeedError(error)
            stopCodec()
        }
    }

    private fun startCodec(target: Surface, frameWidth: Int, frameHeight: Int) {
        width = frameWidth
        height = frameHeight
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
        val next = createCodec(format)
        next.configure(format, target, null, 0)
        next.start()
        codec = next
        waitKeyframe = true
        logDecoderStarted(next, width, height)
        drainThread = Thread({
            setDrainThreadPriority()
            drain(next)
        }, drainThreadName).apply { start() }
    }

    private fun drain(active: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!Thread.currentThread().isInterrupted) {
                val index = active.dequeueOutputBuffer(info, 100_000)
                if (index >= 0) {
                    active.releaseOutputBuffer(index, true)
                    hasFrames = true
                }
            }
        } catch (_: IllegalStateException) {
            // The codec was stopped while waiting for an output buffer.
        }
    }

    private fun stopCodec() {
        val active = codec ?: return
        codec = null
        drainThread?.interrupt()
        try { active.stop() } catch (_: Exception) {}
        try { active.release() } catch (_: Exception) {}
        drainThread?.join(500)
        drainThread = null
    }

    @Synchronized
    fun release() {
        stopCodec()
        surface = null
    }
}
