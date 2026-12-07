package io.github.yhzion.velo

import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * The rule of a pull past an end, absent from a JVM test: each step does what the core's does
 * (`native/src/rex/EndPull.zig`, which this mirrors step for step; the rule itself is held by its
 * Zig tests), so the wheel's and the row's ends are felt as the phone feels them.
 */
@Implements(EndPullNative::class)
class ShadowEndPullNative {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        @JvmStatic @Implementation fun wheel(felt: Boolean, over: Float, threshold: Float, rearm: Float): Long {
            var endFelt = felt
            if (kotlin.math.abs(over) < rearm) endFelt = false
            val feltNow = !endFelt && kotlin.math.abs(over) > threshold
            if (feltNow) endFelt = true
            return pack(0f, endFelt, feltNow)
        }

        @JvmStatic @Implementation fun row(pulled: Float, felt: Boolean, over: Float, back: Float, threshold: Float): Long {
            var state = pulled
            var endFelt = felt
            if (over == 0f) {
                if (state == 0f || back >= kotlin.math.abs(state)) {
                    state = 0f
                    endFelt = false
                }
                return pack(state, endFelt, false)
            }
            if (state != 0f && kotlin.math.sign(state) != kotlin.math.sign(over)) {
                state = 0f
                endFelt = false
            }
            state = (state + over).coerceIn(-threshold * 2, threshold * 2)
            val feltNow = !endFelt && kotlin.math.abs(state) >= threshold
            if (feltNow) endFelt = true
            return pack(state, endFelt, feltNow)
        }

        /** The answer as the rule packs it: the pull's over-past as a float's bits, felt for the pull in bit 32, felt by this step in bit 33. */
        private fun pack(pulled: Float, felt: Boolean, feltNow: Boolean): Long =
            (pulled.toRawBits().toLong() and 0xFFFFFFFFL) or
                (if (felt) 1L shl 32 else 0L) or
                (if (feltNow) 2L shl 32 else 0L)
    }
}
