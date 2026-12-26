package com.lenid.zoh.dongle

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.lenid.autokit.Cpc200VideoDecoder
import com.lenid.autokit.Cpc200VideoFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import org.mockito.ArgumentMatchers.*
import org.mockito.Mockito.*

class Cpc200VideoDecoderTest {
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x42)
    private val slice = byteArrayOf(0, 0, 1, 0x65, 0x55)

    private fun packet(width: Int, height: Int, data: ByteArray): ByteArray =
        ByteBuffer.allocate(20 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(width)
            putInt(height)
            position(20)
            put(data)
        }.array()

    @Test
    fun dimensionsUseLittleEndianAndSpsScanStaysWithinPayloadPrefix() {
        val frame = packet(1920, 1080, ByteArray(510) + sps)
        assertEquals(1920, Cpc200VideoFrame.readInt(frame, 0))
        assertEquals(1080, Cpc200VideoFrame.readInt(frame, 4))
        assertTrue(Cpc200VideoFrame.containsSps(frame))
        assertFalse(Cpc200VideoFrame.containsSps(packet(1920, 1080, ByteArray(511) + sps)))

        val headerOnlySps = packet(0, 0, slice)
        sps.copyInto(headerOnlySps, 8)
        assertFalse(Cpc200VideoFrame.containsSps(headerOnlySps))
        assertTrue(Cpc200VideoFrame.containsSps(packet(1920, 1080, sps.copyOfRange(1, sps.size))))
    }

    @Test
    fun resizeAndSurfaceDetachRetireCodecsAndGateNewInputsOnSps() {
        val codecs = mutableListOf<MediaCodec>()
        val sizes = mutableListOf<Pair<Int, Int>>()
        var keyframes = 0
        val decoder = object : Cpc200VideoDecoder({ keyframes++ }, { w, h -> sizes.add(w to h) }, "dongle-test") {
            override fun createCodec(format: MediaFormat): MediaCodec {
                val codec = mock(MediaCodec::class.java)
                // No output in this input/routing test. End the native output loop deterministically.
                `when`(codec.dequeueOutputBuffer(any(), anyLong())).thenThrow(IllegalStateException())
                `when`(codec.dequeueInputBuffer(50_000L)).thenReturn(1)
                `when`(codec.getInputBuffer(1)).thenReturn(ByteBuffer.allocate(32))
                codecs.add(codec)
                return codec
            }
            override fun logDecoderStarted(codec: MediaCodec, width: Int, height: Int) = Unit
            override fun logFeedError(error: Exception) = throw AssertionError(error)
        }

        val surface = mock(Surface::class.java)
        val format = mock(MediaFormat::class.java)
        mockStatic(MediaFormat::class.java).use { formats ->
            formats.`when`<MediaFormat> { MediaFormat.createVideoFormat(anyString(), anyInt(), anyInt()) }.thenReturn(format)
            try {
                decoder.feed(packet(1920, 1080, sps))
                assertTrue(codecs.isEmpty())

                decoder.setSurface(surface)
                decoder.feed(packet(1920, 1080, slice))
                assertEquals(2, keyframes)
                val first = codecs.single()
                verify(first, never()).dequeueInputBuffer(anyLong())
                decoder.feed(packet(1920, 1080, sps))
                decoder.feed(packet(1920, 1080, slice))
                verify(first).queueInputBuffer(eq(1), eq(0), eq(sps.size), anyLong(), eq(0))
                verify(first).queueInputBuffer(eq(1), eq(0), eq(slice.size), anyLong(), eq(0))

                decoder.feed(packet(1280, 720, slice))
                val second = codecs[1]
                inOrder(first, second).apply {
                    verify(first).stop()
                    verify(first).release()
                    verify(second).configure(format, surface, null, 0)
                    verify(second).start()
                }
                assertEquals(3, keyframes)
                assertEquals(listOf(1920 to 1080, 1280 to 720), sizes)
                verify(second, never()).dequeueInputBuffer(anyLong())

                decoder.setSurface(null)
                decoder.feed(packet(1280, 720, sps))
                assertEquals(2, codecs.size)
                verify(second).stop()
                verify(second).release()
                assertFalse(decoder.hasFrames)
            } finally {
                decoder.release()
            }
        }
    }
}
