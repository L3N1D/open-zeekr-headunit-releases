package com.lenid.zoh.carplay

import com.shilapi.xcertplay.orchestration.MfiTarget
import java.io.File

internal class CarPlayMfiSource private constructor(val target: MfiTarget, val path: String?) {
    fun accessible(check: (File) -> Boolean = { it.canRead() && it.canWrite() }): Boolean =
        path != null && check(File(path))

    companion object {
        fun select(bus: String, hasIdentity: () -> Boolean): CarPlayMfiSource? = when {
            bus.matches(Regex("0|[1-9][0-9]{0,3}")) -> CarPlayMfiSource(MfiTarget.I2C, "/dev/i2c-$bus")
            bus.isNotEmpty() -> null
            hasIdentity() -> CarPlayMfiSource(MfiTarget.LOCAL, null)
            else -> null
        }
    }
}
