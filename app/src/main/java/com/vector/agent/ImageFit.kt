package com.vector.agent

import kotlin.math.ceil

/**
 * Picks the screenshot size to send. Providers shrink oversized images before the model sees them, which
 * silently shifts every coordinate the model returns. Staying inside the tightest documented limit
 * (1568 px and 1568 patches of 28 px, for older Claude models) means the model sees the image we measured.
 */
object ImageFit {
    private const val MAX_EDGE = 1568
    private const val MAX_PATCHES = 1568
    private const val PATCH = 28.0

    fun size(width: Int, height: Int): Pair<Int, Int> {
        if (fits(width, height)) return width to height
        if (height > width) {
            val (h, w) = size(height, width)
            return w to h
        }
        val aspect = width.toDouble() / height
        var low = 1
        var high = width
        while (low + 1 < high) {
            val mid = (low + high) / 2
            if (fits(mid, shortSide(mid, aspect))) low = mid else high = mid
        }
        return low to shortSide(low, aspect)
    }

    private fun shortSide(long: Int, aspect: Double) = Math.rint(long / aspect).toInt().coerceAtLeast(1)

    private fun fits(w: Int, h: Int): Boolean {
        val across = ceil(w / PATCH).toInt()
        val down = ceil(h / PATCH).toInt()
        return across * PATCH <= MAX_EDGE && down * PATCH <= MAX_EDGE && across * down <= MAX_PATCHES
    }
}
