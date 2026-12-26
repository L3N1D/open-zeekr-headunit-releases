package com.lenid.zoh.mirror

/** Android Auto offers standard codec sizes; a 4:1 display uses centred content margins. */
internal object ClusterVideoGeometry {
    data class Geometry(val frameWidth: Int, val frameHeight: Int, val contentWidth: Int, val contentHeight: Int)
    fun calculate(windowWidth: Int, windowHeight: Int, highResolution: Boolean): Geometry {
        val fw = if (highResolution) 1920 else 800
        val fh = if (highResolution) 1080 else 480
        if (windowWidth <= 0 || windowHeight <= 0) return Geometry(fw, fh, fw, fh)
        return if (windowWidth.toLong() * fh < windowHeight.toLong() * fw) {
            Geometry(fw, fh, ((fh.toLong() * windowWidth / windowHeight).toInt() and -2).coerceAtLeast(2), fh)
        } else {
            Geometry(fw, fh, fw, ((fw.toLong() * windowHeight / windowWidth).toInt() and -2).coerceAtLeast(2))
        }
    }
}
