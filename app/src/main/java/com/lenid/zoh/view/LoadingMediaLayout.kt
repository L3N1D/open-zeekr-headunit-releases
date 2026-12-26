package com.lenid.zoh.view

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.VideoView

/** Sizing and image motion shared by the loading screen and its previews. */
internal object LoadingMediaLayout {
    data class Size(val width: Int, val height: Int)

    fun scaledSize(width: Int, height: Int, scale: Float, videoWidth: Int = 0, videoHeight: Int = 0): Size {
        var baseWidth = width
        var baseHeight = height
        if (videoWidth > 0 && videoHeight > 0) {
            val videoRatio = videoWidth.toFloat() / videoHeight
            if (videoRatio > width.toFloat() / height) {
                baseHeight = (width / videoRatio).toInt()
            } else {
                baseWidth = (height * videoRatio).toInt()
            }
        }
        // Round the fitted dimensions before applying the user's scale, as in the original preview.
        return Size((baseWidth * scale).toInt(), (baseHeight * scale).toInt())
    }

    fun center(view: View, params: FrameLayout.LayoutParams, size: Size?) {
        if (size != null) {
            params.width = size.width
            params.height = size.height
        }
        params.gravity = Gravity.CENTER
        view.layoutParams = params
    }

    fun prepareImage(container: View?, image: ImageView?, scale: Float, keepRatio: Boolean) {
        if (image == null) return
        container?.post {
            val width = container.width
            val height = container.height
            if (width > 0 && height > 0) {
                val params = image.layoutParams as? FrameLayout.LayoutParams ?: return@post
                center(image, params, scaledSize(width, height, scale))
            }
        }
        image.scaleType = if (keepRatio) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_XY
    }

    fun resizeVideo(container: View?, video: VideoView?, scale: Float, keepRatio: Boolean, videoWidth: Int, videoHeight: Int) {
        if (container == null || video == null) return
        val width = container.width
        val height = container.height
        if (width <= 0 || height <= 0) return
        val size = if (keepRatio) scaledSize(width, height, scale, videoWidth, videoHeight)
                   else scaledSize(width, height, scale)
        center(video, video.layoutParams as FrameLayout.LayoutParams, size)
    }

    fun startImageZoom(image: ImageView): ObjectAnimator =
        ObjectAnimator.ofPropertyValuesHolder(
            image,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.05f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.05f)
        ).apply {
            duration = 8000
            repeatMode = ObjectAnimator.REVERSE
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
}
