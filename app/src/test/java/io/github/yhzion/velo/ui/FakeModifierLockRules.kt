package io.github.yhzion.velo.ui

/**
 * The key bar's modifiers as the core packs them (`ModifierLock.pack`, #654), with no tap to make a double tap of: each
 * of [armed] armed and each of [locked] locked, in two bits from bit 2 × its code (Ctrl 0, Alt 1, Shift 2).
 */
fun modifierState(armed: Set<String> = emptySet(), locked: Set<String> = emptySet()): ModifierState {
    var code = 0L
    for (key in armed) code = code or (1L shl (2 * FakeModifierCodes.getValue(key)))
    for (key in locked) code = code or (2L shl (2 * FakeModifierCodes.getValue(key)))
    return ModifierState(code)
}

private val FakeModifierCodes = mapOf("Ctrl" to 0, "Alt" to 1, "Shift" to 2)

/**
 * Modifier rules for a JVM test, which cannot load the core: the answers the test chose ([answers], by the state a tap
 * starts from and its key), never the core's rule again (it is tested in `ModifierLock.zig`). Without one, a tap arms a
 * modifier or lets it go and locks nothing, as a single tap does; a used key lets the armed modifiers go and keeps the
 * locked ones; [only] keeps the modifiers named. [asked] records each tap the bar asks about, [usedFrom] the state each
 * used key starts from.
 *
 * [timed] rules also keep the last tap in the state as the core packs it, and answer a tap with the core's timing: a
 * tap on a locked modifier lets it go, and a second tap on the same one that comes down within the timeout of the first
 * one's leaving locks it; a used key forgets the last tap. A test of the bar's wiring then sees what a quick second tap
 * does on the phone.
 */
class FakeModifierLockRules(
    var answers: Map<Pair<ModifierState, String>, ModifierState> = emptyMap(),
    private val timed: Boolean = false,
) : ModifierLockRules {
    data class Tap(val state: ModifierState, val key: String, val downMillis: Long, val upMillis: Long, val doubleTapMillis: Long)

    val asked = mutableListOf<Tap>()
    val usedFrom = mutableListOf<ModifierState>()

    override fun tap(state: ModifierState, key: String, downMillis: Long, upMillis: Long, doubleTapMillis: Long): ModifierState {
        asked += Tap(state, key, downMillis, upMillis, doubleTapMillis)
        answers[state to key]?.let { return it }
        val armed = state.latched - state.locked
        if (timed) {
            if (key in state.locked) return modifierState(armed, state.locked - key)
            val code = FakeModifierCodes.getValue(key)
            val since = downMillis - (state.code ushr 8)
            if ((state.code shr 6) and 3L == code + 1L && since in 0..doubleTapMillis) return modifierState(armed - key, state.locked + key)
            val next = if (key in armed) modifierState(armed - key, state.locked) else modifierState(armed + key, state.locked)
            return ModifierState(next.code or ((code + 1L) shl 6) or (upMillis shl 8))
        }
        return if (key in state.latched) modifierState(armed - key, state.locked - key) else modifierState(armed + key, state.locked)
    }

    override fun used(state: ModifierState): ModifierState {
        usedFrom += state
        return modifierState(locked = state.locked)
    }

    override fun intervened(state: ModifierState) = modifierState(state.latched - state.locked, state.locked)

    override fun only(state: ModifierState, keys: Set<String>): ModifierState =
        modifierState((state.latched - state.locked) intersect keys, state.locked intersect keys)
}
