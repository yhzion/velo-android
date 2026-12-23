package io.github.yhzion.velo.ui

import android.view.KeyEvent
import android.view.KeyCharacterMap

/**
 * Rules for the text the soft keyboard is still composing for the terminal (a Hangul syllable
 * that the next jamo may change), where a key meets it. [TerminalEditor] holds that text and
 * [TerminalInputView] sends it; these functions only decide.
 */

/** The jamo of the two-set Korean layout by the Latin letter on the same key, without Shift. */
private val TWO_SET_KEYS = mapOf(
    'ㅂ' to 'q', 'ㅈ' to 'w', 'ㄷ' to 'e', 'ㄱ' to 'r', 'ㅅ' to 't', 'ㅛ' to 'y', 'ㅕ' to 'u', 'ㅑ' to 'i', 'ㅐ' to 'o', 'ㅔ' to 'p',
    'ㅁ' to 'a', 'ㄴ' to 's', 'ㅇ' to 'd', 'ㄹ' to 'f', 'ㅎ' to 'g', 'ㅗ' to 'h', 'ㅓ' to 'j', 'ㅏ' to 'k', 'ㅣ' to 'l',
    'ㅋ' to 'z', 'ㅌ' to 'x', 'ㅊ' to 'c', 'ㅍ' to 'v', 'ㅠ' to 'b', 'ㅜ' to 'n', 'ㅡ' to 'm',
)

/**
 * The Latin letter on the key of [text] on the two-set Korean layout, when [text] is exactly one
 * Hangul compatibility jamo that the layout types without Shift; null for anything else.
 */
fun twoSetLatinKey(text: String): Char? = if (text.length == 1) TWO_SET_KEYS[text[0]] else null

/**
 * Whether the modifiers armed on the key bar ([stickyMeta]) take the key of a text the keyboard
 * composes instead of the text: Ctrl or Alt does, so the letter or the jamo becomes a key
 * chord. Shift alone does not: it is also the key bar's Shift for Tab and the arrows, and a
 * jamo typed after it stays the start of a syllable.
 */
fun takesComposedKey(stickyMeta: Int): Boolean = stickyMeta and (KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON) != 0

/**
 * The key of [text] when it is one ASCII letter the keyboard composed as its own key, lower-case
 * as a key of the layout is; null for anything else. The armed modifier takes the key, not the
 * letter, so its case is gone with it.
 */
private fun asciiLetter(text: String): Char? =
    if (text.length == 1 && (text[0] in 'a'..'z' || text[0] in 'A'..'Z')) text[0].lowercaseChar() else null

/**
 * The Latin key to send with the armed modifiers ([stickyMeta]) in place of the composing
 * [text]: the key of its place when [text] is one jamo of the two-set Korean layout
 * ([twoSetLatinKey]) or the letter itself when it is one ASCII letter ([asciiLetter]), while
 * the modifiers take keys ([takesComposedKey]). Ctrl with the Korean C key is Ctrl+C, and so is the c a
 * predicting keyboard composes. Null when [text] is composed as usual: a letter with no armed
 * Ctrl or Alt, every text with Shift alone, and a word of many letters, which is text.
 */
fun armedLatinKey(text: String, stickyMeta: Int): Char? =
    if (takesComposedKey(stickyMeta)) twoSetLatinKey(text) ?: asciiLetter(text) else null

/**
 * What to send with the armed modifiers ([stickyMeta]) in place of the composing [text]: its Latin key
 * ([armedLatinKey]), or [text] itself when it is one other character that no input method converts
 * ([typedAsItIs]), such as é, с or [ (#1326). Null when it is composed as usual.
 */
fun armedKeyText(text: String, stickyMeta: Int): String? {
    armedLatinKey(text, stickyMeta)?.let { return it.toString() }
    return text.takeIf { takesComposedKey(stickyMeta) && it.length == 1 && typedAsItIs(it[0]) }
}

/**
 * A character a key types and no input method converts into another: ASCII, and a capital or small
 * letter of Latin, Greek or Cyrillic. Not a mark, a sign such as · or →, or a full-width letter: a
 * keyboard may still be working on those. All such letters come before U+2000, and Latin after it is
 * full-width letters, ligatures and signs.
 */
private fun typedAsItIs(char: Char): Boolean = when {
    char in ' '..'~' -> true
    char >= '\u2000' -> false
    Character.getType(char) != Character.UPPERCASE_LETTER.toInt() && Character.getType(char) != Character.LOWERCASE_LETTER.toInt() -> false
    else -> when (Character.UnicodeScript.of(char.code)) {
        Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC -> true
        else -> false
    }
}

/**
 * How the remote follows a composition that is now [text] when it already has [taken]: what it
 * was sent of that composition. That is the character before the cursor that the keyboard took
 * back into it (Samsung Keyboard does so with a digit or a letter before the next jamo, #282), or
 * the letters it got as they were typed (#18). The pair is the number of characters to erase
 * first and the text to send after: [taken] is erased back to where it and [text] part
 * ([commonFront]), and the rest of [text] is sent. Autocorrect at a space (teh to "the ") erases
 * two and sends "he ".
 */
fun remoteEdit(text: String, taken: String): Pair<Int, String> {
    val front = commonFront(text, taken)
    return taken.codePointCount(front, taken.length) to text.substring(front)
}

/**
 * The length of the front [a] and [b] share, in UTF-16 units, ending between two code points: two
 * emoji that share their high surrogate are different characters, and a Backspace erases a whole one.
 */
fun commonFront(a: CharSequence, b: CharSequence): Int {
    var index = 0
    while (index < a.length && index < b.length) {
        val point = Character.codePointAt(a, index)
        if (point != Character.codePointAt(b, index)) break
        index += Character.charCount(point)
    }
    return index
}

/**
 * Whether the composition [preedit], of which the remote has [sent] (its front), goes to the
 * remote as it is typed instead of when it ends (#18). Latin letters compose nothing: Samsung
 * Keyboard composes an English word only for its suggestions, and holding the word until the
 * space keeps the remote's completion (Claude Code's / and @, a shell's menu) from seeing it.
 * True while all of these hold:
 * - It is typing: at most one character past [sent]. A jump of many (a suggestion taken, a voice
 *   transcript that grows) waits for the commit, which may still change it.
 * - Nothing in it composes in place ([composesInPlace]): a Hangul syllable changes as it is typed.
 * - No control character: a composition with a line break ends as a paste ([keyboardTextIsPaste]).
 * - No half of a character: a keyboard that deletes one UTF-16 unit of an emoji leaves a surrogate alone.
 * - [latinFinal]: the keyboard does not turn Latin letters into other characters
 *   ([keyboardLatinIsFinal]). Asked last, and only then: the keyboard is asked across processes.
 */
fun streamsTerminalComposition(preedit: String, sent: String, latinFinal: () -> Boolean): Boolean {
    if (!preedit.startsWith(sent) || preedit.codePointCount(sent.length, preedit.length) > 1) return false
    // Nothing is left to send: the keyboard need not be asked.
    if (preedit.length == sent.length) return true
    var index = 0
    while (index < preedit.length) {
        val point = preedit.codePointAt(index)
        if (Character.isISOControl(point) || point in Char.MIN_SURROGATE.code..Char.MAX_SURROGATE.code ||
            composesInPlace(point)) return false
        index += Character.charCount(point)
    }
    return latinFinal()
}

/**
 * A character a keyboard composes and may still change: Hangul (jamo of every block, syllables,
 * halfwidth), kana, CJK ideographs and the bopomofo of a Chinese Zhuyin keyboard.
 */
private fun composesInPlace(point: Int): Boolean = when (Character.UnicodeScript.of(point)) {
    Character.UnicodeScript.HANGUL, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HAN, Character.UnicodeScript.BOPOMOFO -> true
    else -> false
}

/** Languages whose keyboards compose Latin letters into other characters: pinyin into hanzi, romaji into kana. */
private val LATIN_COMPOSING_LANGUAGES = setOf("zh", "ja", "yue")

/**
 * Whether the Latin letters of a keyboard whose current subtype has [languageTag] (a BCP 47 tag,
 * or an old locale string such as zh_CN) are the text they show: not for Chinese or Japanese,
 * whose keyboards compose the letters of a word into other characters. A keyboard that names no
 * language streams them.
 */
fun keyboardLatinIsFinal(languageTag: String?): Boolean =
    languageTag.orEmpty().substringBefore('-').substringBefore('_').lowercase() !in LATIN_COMPOSING_LANGUAGES

/**
 * Whether the press of a hardware key that is about to be forwarded sends the composition first:
 * every key but a [modifier]. Shift alone types nothing, and with a hardware keyboard it is held
 * between two jamo of one syllable (to type a doubled final consonant): ending the composition there
 * would split the syllable.
 */
fun keyFlushesComposition(modifier: Boolean): Boolean = !modifier

/**
 * Whether the editors of the terminal hold a composition: [preedit] the keyboard still composes
 * (a character it took back counts, #282, and so do letters the remote got as they were typed,
 * #18: the keyboard would extend them in the next pane), or writes that wait behind a window over the app
 * ([deferredWrites]). When the bound pane changes or gets text from elsewhere, the terminal
 * drops that text and restarts the keyboard's input only if this holds: the restart makes the
 * keyboard forget the composition, so that it does not send it a second time or into another
 * pane. A restart without a composition to retire loses input: an accessibility input method
 * (Typeless) treats a restarted connection as lost and drops its next transcript (#295).
 */
fun holdsTerminalComposition(preedit: CharSequence, deferredWrites: Int): Boolean =
    preedit.isNotEmpty() || deferredWrites > 0

/**
 * Whether [unicode] from `KeyEvent.getUnicodeChar(meta)` is a hardware dead accent: only Android's
 * [KeyCharacterMap.COMBINING_ACCENT] flag marks a dead key (#910). Unflagged combining diacritics
 * in U+0300–U+036F are ordinary layout text, not dead keys.
 */
internal fun isDeadKeyUnicode(unicode: Int): Boolean =
    (unicode and KeyCharacterMap.COMBINING_ACCENT) != 0

/**
 * Whether Alt is held in [meta] and it is not the right one (AltGr). To the program it is a modifier, whatever character
 * or dead accent the key map names for it (#1344).
 */
internal fun leftAltAlone(meta: Int): Boolean =
    meta and (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON) == KeyEvent.META_ALT_ON

/**
 * Tracks a pending hardware dead accent between two presses of [TerminalInputView] (#910).
 *
 * Android declares no `KEYCODE_DEAD_*`: a dead accent key on a physical keyboard delivers its
 * physical key code and sets [KeyCharacterMap.COMBINING_ACCENT] on `KeyEvent.getUnicodeChar(meta)`,
 * with the low 31 bits carrying the spacing accent. When the IME does not intercept the dead key in
 * `ImeInputStage`, Android's `KeyEvent` does not combine it with the next key on its own (`TextView`
 * relies on `QwertyKeyListener` calling [KeyEvent.getDeadChar]). Keeping the pending accent here
 * lets Shift+6 then `a` send the dead circumflex to the core first (for Kitty keyboard protocol;
 * legacy mode emits nothing) and then send `KEYCODE_A` with `unicode = 'â'`, so neither legacy nor
 * Kitty programs see a double accent.
 */
internal class HardwareDeadKey(
    private val combine: (accent: Int, ch: Int) -> Int = KeyEvent::getDeadChar,
) {
    /** Spacing accent from the previous dead-key press (without `COMBINING_ACCENT`), or 0 when none. */
    var pending: Int = 0
        private set

    fun clear() {
        pending = 0
    }

    /**
     * Resolves the `unicode` argument to pass to `VeloCore.key` for a fresh `ACTION_DOWN`
     * (`repeatCount == 0`) with [modifier] (`KeyEvent.isModifierKey`), effective [meta] and raw
     * [unicode] from `KeyEvent.getUnicodeChar(meta)`.
     */
    fun press(modifier: Boolean, meta: Int, unicode: Int): Int {
        // Modifiers (Shift, AltGr, Ctrl) are pressed and released between a dead key and its base
        // letter (for example Shift+6 then Shift+A for Â); never clear the pending accent on them.
        if (modifier) return unicode

        val dead = isDeadKeyUnicode(unicode)
        val value = if (dead) unicode and KeyCharacterMap.COMBINING_ACCENT_MASK else unicode
        val accent = pending

        // Ctrl, Meta, or left Alt (never AltGr, which sets META_ALT_RIGHT_ON) is a terminal chord
        // rather than a letter to combine with the pending accent.
        val chord = (meta and (KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON)) != 0 ||
            leftAltAlone(meta)

        if (accent != 0) {
            pending = 0
            if (!chord && value >= 0x20) {
                val composed = combine(accent, value)
                if (composed != 0) return composed
            }
        }

        if (dead && value > 0 && !leftAltAlone(meta)) {
            pending = value
        }
        return unicode
    }
}
