package io.github.yhzion.velo.ui

// Debug builds only: try other strengths of the key feel table (#384, #401) on a device by hand, with no new build.
// The table's own values are in native/src/input/KeyFeel.zig (`specs`, `latch_delay_ms`); what feels right goes there.
// A strength's name tunes that step in whichever preset plays.

/**
 * The name that sets when the catch's tick starts, in ms after its click starts: `latch_delay_ms`'s own meaning. The
 * tick then pauses for what is left once the click has played, as the core times it.
 */
internal const val LatchDelayName = "latch_delay"

/**
 * A tuning from [text], as `-e feel` gives it to [KeyBarPreviewActivity]: `name=value` pairs joined by `,`, each name
 * one of the core's strengths ([FeelStrength.zigName], a scale of 0 to 1) or [LatchDelayName] (ms). A pair that does
 * not read is left out, and [unread] hears it. Null or blank text changes nothing.
 */
internal fun parseFeelTuning(text: String?, unread: (String) -> Unit = {}): FeelTuning {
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
    if (scales.isEmpty() && latchDelay == null) return FeelTuning.None
    return FeelTuning { step, before ->
        val scaled = scales[step.strength]?.let { step.copy(scale = it) } ?: step
        // A pause of what is left of the beat once the click has played, as the core times it (`delayOf`).
        if (step.strength == FeelStrength.CatchTick) latchDelay?.let { scaled.copy(delayMillis = (it - before).coerceAtLeast(0)) } ?: scaled
        else scaled
    }
}
