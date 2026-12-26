package com.lenid.zoh.mirror

/** Insets are in visible content coordinates, not codec coordinates (which include margins). */
internal object NativeClusterUi {
    fun insets(width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int): List<Int> {
        val horizontalBudget = (width - (400 * width / 1920).coerceAtLeast(1)).coerceAtLeast(0)
        val verticalBudget = (height - (120 * height / 480).coerceAtLeast(1)).coerceAtLeast(0)
        val l = (left.coerceIn(0, 1520) * width / 1920).coerceAtMost(horizontalBudget)
        val r = (right.coerceIn(0, 1520) * width / 1920).coerceAtMost((horizontalBudget - l).coerceAtLeast(0))
        val t = (top.coerceIn(0, 360) * height / 480).coerceAtMost(verticalBudget)
        val b = (bottom.coerceIn(0, 360) * height / 480).coerceAtMost((verticalBudget - t).coerceAtLeast(0))
        return listOf(t, b, l, r)
    }
}
