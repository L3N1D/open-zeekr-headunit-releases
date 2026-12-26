package com.lenid.zoh.dongle

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Process
import com.lenid.autokit.Cpc200VideoDecoder
import com.lenid.autokit.Cpc200VideoFrame
import com.lenid.zoh.decoder.video.LowLatencyFormat
import com.lenid.zoh.utils.AppLog

class DongleVideo(
    requestKeyframe: () -> Unit,
    onFrameSize: (width: Int, height: Int) -> Unit,
) : Cpc200VideoDecoder(requestKeyframe, onFrameSize, "dongle-video") {
    override fun createCodec(format: MediaFormat): MediaCodec {
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        LowLatencyFormat.apply(format, codec.name)
        return codec
    }

    override fun setDrainThreadPriority() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
    }

    override fun logDecoderStarted(codec: MediaCodec, width: Int, height: Int) {
        AppLog.i("[$TAG] decoder ${codec.name} started ${width}x$height")
    }

    override fun logFeedError(error: Exception) {
        AppLog.e("[$TAG] feed: ${error.message}")
    }

    companion object {
        const val TAG = "DongleVideo"
        fun le(b: ByteArray, o: Int) = Cpc200VideoFrame.readInt(b, o)
    }
}
