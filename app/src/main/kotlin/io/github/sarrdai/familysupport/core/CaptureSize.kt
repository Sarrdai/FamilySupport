package io.github.sarrdai.familysupport.core

import kotlin.math.max
import kotlin.math.roundToInt

data class CaptureSize(val width: Int, val height: Int) {
    companion object {
        private const val MAX_LONG_SIDE = 1600f

        /** Scales the display down to a size every video encoder accepts, i.e. with sides divisible by 16. */
        fun fit(width: Int, height: Int): CaptureSize {
            val scale = (MAX_LONG_SIDE / max(width, height)).coerceAtMost(1f)
            fun align(side: Int) = ((side * scale / 16).roundToInt() * 16).coerceAtLeast(16)
            return CaptureSize(align(width), align(height))
        }
    }
}
