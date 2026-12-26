package com.lenid.zoh.main

import android.content.Context
import android.content.res.Configuration
import android.os.Build

/** Apply screen-specific density before BaseActivity wraps the context with the selected locale. */
internal fun Context.withUiScale(percent: Int): Context {
    val scale = percent / 100.0f
    if (scale == 1.0f || Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1) return this
    val scaled = Configuration(resources.configuration)
    scaled.densityDpi = (resources.displayMetrics.densityDpi * scale).toInt()
    return createConfigurationContext(scaled)
}
