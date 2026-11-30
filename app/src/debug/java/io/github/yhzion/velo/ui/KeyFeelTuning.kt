package io.github.yhzion.velo.ui

// Debug builds only: try other strengths of the key feel table (#384) on a device by hand, with no new build. The
// table's own values are in native/src/input/KeyFeel.zig (`strengths`, `latch_delay_ms`); what feels right goes there.

/** The name that sets the delay of the catch's tick, in ms. */
internal const val LatchDelayName = "latch_delay"

/**
 * A tuning from [text], as `-e feel` gives it to [KeyBarPreviewActivity]: `name=value` pairs joined by `,`, each name
 * one of the core's strengths ([FeelStrength.zigName], a scale of 0 to 1) or [LatchDelayName] (ms). A pair that does
 * not read is left out, and [unread] hears it. Null or blank text changes nothing.
 */
internal fun parseFeelTuning(text: String?, unread: (String) -> Unit = {}): (FeelStep) -> FeelStep {
    val scales = mutableMapOf<FeelStrength, Float>()
    var latchDelay: Int? = null
    for (pair in text.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
        val name = pair.substringBefore('=').trim()
        val value = pair.substringAfter('=', "").trim()
        val strength = FeelStrength.ofName(name)
        when {
            name == LatchDelayName -> value.toIntOrNull()?.takeIf { it in 0..1000 }?.let { latchDelay = it } ?: unread(pair)
            strength != null -> value.toFloatOrNull()?.takeIf { it in 0f..1f }?.let { scales[strength] = it } ?: unread(pair)
            else -> unread(pair)
        }
    }
    if (scales.isEmpty() && latchDelay == null) return { it }
    return { step ->
        val scaled = scales[step.strength]?.let { step.copy(scale = it) } ?: step
        if (step.strength == FeelStrength.CatchTick) latchDelay?.let { scaled.copy(delayMillis = it) } ?: scaled else scaled
    }
}
