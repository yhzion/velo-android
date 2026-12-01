package io.github.yhzion.velo

import android.content.SharedPreferences
import android.view.KeyEvent.*
import io.github.yhzion.velo.ui.KEY_CODES
import io.github.yhzion.velo.ui.barKeyChar
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val MAX_MACROS = 32
internal const val MAX_MACRO_STEPS = 32
internal const val MAX_MACRO_LABEL_LENGTH = 24
internal const val MAX_MACRO_SOURCE_LENGTH = 2048
// Compact JSON doubles at most quotes, backslashes and step LFs (other controls are invalid).
// With the fixed 42-character id, fields and delimiters: 32 * (2 * (2048 + 24) + 80) + 2 < 160 Ki.
private const val MAX_MACROS_JSON_LENGTH = 160 * 1024
internal const val MACROS_PREF = "keyMacros"

/** Layouts carry only [id]. Renaming a key or changing its steps never moves it on either bar. */
@Serializable
internal data class KeyMacro(val id: String, val label: String, val source: String)

internal sealed interface MacroStep {
    data class Text(val text: String) : MacroStep
    data class Key(val code: Int, val meta: Int, val unicode: Int) : MacroStep
    /** Unlike the physical Enter key, these always send exactly one chosen byte. */
    enum class Control(val bytes: String) : MacroStep { LF("\n"), CR("\r") }
}

internal fun newMacroId(): String = "Macro.${UUID.randomUUID()}"
private val macroId = Regex("""Macro\.[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}""")

/** No terminal controls, line separators, lone surrogate halves, or characters invalid in prefs XML. */
private fun printableLine(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        if (Character.isISOControl(cp) || cp in 0xd800..0xdfff || cp in 0x2028..0x2029 || cp in 0xfffe..0xffff) return false
        i += Character.charCount(cp)
    }
    return true
}

internal fun validMacroLabel(label: String): Boolean =
    label.length <= MAX_MACRO_LABEL_LENGTH && label.isNotBlank() && printableLine(label)

/** One LF-separated `key <chord>` or `text <literal>` per line. Nothing is trimmed, expanded or sent implicitly. */
internal fun parseMacro(source: String): List<MacroStep>? {
    if (source.length !in 1..MAX_MACRO_SOURCE_LENGTH) return null
    return buildList {
        for (line in source.splitToSequence('\n')) {
            if (size == MAX_MACRO_STEPS) return null
            when {
                line == "key LF" -> add(MacroStep.Control.LF)
                line == "key CR" -> add(MacroStep.Control.CR)
                line.startsWith("key ") -> add(parseChord(line.substring(4)) ?: return null)
                line.startsWith("text ") -> {
                    val text = line.substring(5)
                    if (text.isEmpty() || !printableLine(text)) return null
                    add(MacroStep.Text(text))
                }
                else -> return null
            }
        }
    }
}

private val namedKeys = KEY_CODES.mapKeys { it.key.lowercase() } + ("del" to KEYCODE_FORWARD_DEL)

private fun parseChord(chord: String): MacroStep.Key? {
    // Only ASCII key names. In particular, do not case-fold a Unicode letter into an ASCII key.
    if (chord.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '+' }) return null
    // These are key names, not typed text: B names the same physical key as b. Only Shift arms Shift.
    val parts = chord.lowercase().split('+', limit = 5)
    if (parts.size > 4) return null
    var meta = 0
    for (i in 0 until parts.lastIndex) {
        val bit = when (parts[i]) {
            "ctrl" -> META_CTRL_ON
            "alt" -> META_ALT_ON
            "shift" -> META_SHIFT_ON
            else -> return null
        }
        if (meta and bit != 0) return null
        meta = meta or bit
    }
    val key = parts.last()
    val c = key.singleOrNull() ?: return namedKeys[key]?.let { code ->
        MacroStep.Key(code, if (key == "backtab") meta or META_SHIFT_ON else meta, barKeyChar(code))
    }
    val shifted = meta and META_SHIFT_ON != 0
    val ctrl = meta and META_CTRL_ON != 0
    // Pane.encodeKey sets consumed Shift only for keys with printable text; a Ctrl chord uses
    // the physical key and modifiers, not printable text (native/src/term/test_pane.zig).
    return when (c) {
        in 'a'..'z' -> MacroStep.Key(KEYCODE_A + (c - 'a'), meta, if (ctrl) 0 else if (shifted) c.uppercaseChar().code else c.code)
        in '0'..'9' -> {
            val digit = c - '0'
            MacroStep.Key(KEYCODE_0 + digit, meta, if (ctrl) 0 else if (shifted) ")!@#$%^&*("[digit].code else c.code)
        }
        else -> null
    }
}

/** A malformed or ambiguous definition set must never acquire a meaning by partially decoding it. */
internal fun readMacros(prefs: SharedPreferences): List<KeyMacro> {
    val raw = try { prefs.getString(MACROS_PREF, null) } catch (_: ClassCastException) { null } ?: return emptyList()
    if (raw.length > MAX_MACROS_JSON_LENGTH) return emptyList()
    val macros = try { Json.decodeFromString<List<KeyMacro>>(raw) } catch (_: SerializationException) { return emptyList() }
    if (macros.size > MAX_MACROS) return emptyList()
    val ids = HashSet<String>()
    return if (macros.all { macroId.matches(it.id) && ids.add(it.id) && validMacroLabel(it.label) && parseMacro(it.source) != null }) macros
    else emptyList()
}
