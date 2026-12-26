package com.lenid.carlink

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import com.lenid.autokit.Cpc200VideoDecoder
import com.lenid.autokit.Cpc200VideoFrame

class VideoDecoder(
    requestKeyframe: () -> Unit,
    onFrameSize: (width: Int, height: Int) -> Unit,
) : Cpc200VideoDecoder(requestKeyframe, onFrameSize, "carlink-video") {
    override fun createCodec(format: MediaFormat): MediaCodec {
        if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    }

    override fun logDecoderStarted(codec: MediaCodec, width: Int, height: Int) {
        Log.i(TAG, "decoder started ${width}x$height")
    }

    override fun logFeedError(error: Exception) {
        Log.e(TAG, "feed", error)
    }

    companion object {
        const val TAG = "CarlinkVideo"
        fun le(b: ByteArray, o: Int) = Cpc200VideoFrame.readInt(b, o)
    }
}
