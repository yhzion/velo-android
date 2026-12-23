package io.github.yhzion.velo.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.CoreEnv
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.HardwareKeyRoute
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.MainActivity
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.hardwareKeyRoute
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Hardware dead-key composition through [TerminalInputView.dispatchHardwareKey] with real AOSP
 * [KeyEvent.getDeadChar], and proof that Android delivers hardware keys to the IME before
 * [MainActivity.dispatchKeyEvent] (#910). Also what the core is told of a character that comes with a
 * modifier: one typed with AltGr (#1327), and one the soft keyboard commits while the key bar's Ctrl or
 * Alt is armed (#1326). Which key and which modifiers the program gets is the core's rule (`Keys.zig`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class HardwareDeadKeyTest {
    private data class SentKey(val block: String, val keyCode: Int, val meta: Int, val unicode: Int, val action: Int)

    private class RecordingConnection(context: Context) : HostConnection(
        url = "https://dead-keys.example.ts.net",
        env = CoreEnv(
            caDirs = emptyArray(),
            pxPerSp = 1f,
            density = context.resources.displayMetrics.density,
            rasterizer = GlyphRasterizer(context.assets),
            settings = Settings(context.getSharedPreferences("dead-keys", Context.MODE_PRIVATE)),
            store = HostStore(context.getSharedPreferences("dead-keys", Context.MODE_PRIVATE)),
        ),
        initiallyParked = false,
        onConnectivityChanged = {},
    ) {
        val sentKeys = mutableListOf<SentKey>()
        val sentTexts = mutableListOf<Pair<String, String>>()

        /** What each of [sentKeys] types with Ctrl, Alt and Meta let go, as the core is told it. */
        val plainChars = mutableListOf<Int>()

        override fun key(block: String, keyCode: Int, meta: Int, unicode: Int, action: Int, plain: Int) {
            plainChars += plain
            sentKeys += SentKey(block, keyCode, meta, unicode, action)
        }

        override fun sendText(block: String, text: String): Boolean {
            sentTexts += block to text
            return true
        }
    }

    /** A physical [KeyEvent] whose character map yields [unicode] for [KeyEvent.getUnicodeChar]. */
    private class MappedKeyEvent(
        action: Int,
        code: Int,
        meta: Int,
        private val unicodeForMeta: (Int) -> Int,
        repeat: Int = 0,
    ) : KeyEvent(100L, 100L, action, code, repeat, meta, /* deviceId = */ 7, /* scancode = */ 0) {
        override fun getUnicodeChar(): Int = unicodeForMeta(metaState)
        override fun getUnicodeChar(metaState: Int): Int = unicodeForMeta(metaState)
    }

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val conns = mutableListOf<RecordingConnection>()

    @After fun tearDown() {
        conns.forEach { it.destroy() }
    }

    private fun setupView(block: String = "pane-1"): Pair<TerminalInputView, RecordingConnection> {
        val conn = RecordingConnection(context).also {
            conns += it
            it.publish(UiState(server = "dead-keys", status = "connected"))
            shadowOf(Looper.getMainLooper()).idle()
        }
        val view = TerminalInputView(context).apply {
            connection = conn
            target = { block }
            workspaceAcceptsInput = true
            onActivityResumed()
            refreshEditorTarget()
        }
        return view to conn
    }

    private fun keyEvent(action: Int, code: Int, meta: Int = 0, unicode: Int = 0, repeat: Int = 0): KeyEvent =
        MappedKeyEvent(action, code, meta, { unicode }, repeat)

    @Test fun aHeldKeyRepeatsOnlyOnItsOriginalPaneAndReleasesThereAfterASwitch() {
        val (view, conn) = setupView()
        val down = KeyEvent.KEYCODE_DPAD_DOWN
        for (count in 0..2) {
            assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, down, repeat = count), true))
        }
        view.target = { "pane-2" }
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, down, repeat = 3), true))
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, down), false))
        assertEquals(listOf(0, 2, 2, 1).map { SentKey("pane-1", down, 0, 0, it) }, conn.sentKeys)
    }

    @Test fun aHeldKeyForwardedByTheEditorAlsoRepeats() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val (view, conn) = setupView()
        controller.get().setContentView(view)
        controller.windowFocusChanged(true)
        view.requestFocus()
        shadowOf(Looper.getMainLooper()).idle()
        val editor = view.onCreateInputConnection(EditorInfo())
        val code = KeyEvent.KEYCODE_A
        assertTrue(editor.sendKeyEvent(keyEvent(KeyEvent.ACTION_DOWN, code, unicode = 'a'.code)))
        assertTrue(editor.sendKeyEvent(keyEvent(KeyEvent.ACTION_DOWN, code, unicode = 'a'.code, repeat = 1)))
        assertTrue(editor.sendKeyEvent(keyEvent(KeyEvent.ACTION_UP, code, unicode = 'a'.code)))
        assertEquals(listOf(0, 2, 1), conn.sentKeys.map { it.action })
    }

    @Test fun aCharacterTypedWithAltGrGoesWithTheSideOfAltOnEveryEvent() {
        val (view, conn) = setupView()
        // AZERTY: AltGr+0 is @, and 0 alone is à. The core tells AltGr from Alt by the side and the character.
        val altGr = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        val zero: (Int) -> Int = { m -> if (m and KeyEvent.META_ALT_RIGHT_ON != 0) '@'.code else 'à'.code }
        fun send(action: Int, meta: Int, repeat: Int = 0) =
            assertTrue(view.dispatchHardwareKey(MappedKeyEvent(action, KeyEvent.KEYCODE_0, meta, zero, repeat), true))
        send(KeyEvent.ACTION_DOWN, altGr)
        send(KeyEvent.ACTION_DOWN, altGr, repeat = 1)
        send(KeyEvent.ACTION_UP, altGr)
        // AltGr let go before the key: the release has no Alt to tell.
        send(KeyEvent.ACTION_DOWN, altGr)
        send(KeyEvent.ACTION_UP, 0)
        assertEquals(
            listOf(Triple(altGr, '@', 0), Triple(altGr, '@', 2), Triple(altGr, '@', 1), Triple(altGr, '@', 0), Triple(0, 'à', 1))
                .map { (meta, char, action) -> SentKey("pane-1", KeyEvent.KEYCODE_0, meta, char.code, action) },
            conn.sentKeys,
        )

        // AltGr+2 is a dead tilde there. It goes with its Alt too, and makes ñ of the n after it.
        conn.sentKeys.clear()
        val deadTilde = KeyCharacterMap.COMBINING_ACCENT or 0x02DC
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_2, altGr, deadTilde), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_2, altGr, deadTilde), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_N, 0, 'n'.code), true)
        assertEquals(
            listOf(
                SentKey("pane-1", KeyEvent.KEYCODE_2, altGr, deadTilde, KeyEvent.ACTION_DOWN),
                SentKey("pane-1", KeyEvent.KEYCODE_2, altGr, deadTilde, KeyEvent.ACTION_UP),
                SentKey("pane-1", KeyEvent.KEYCODE_N, 0, 'ñ'.code, KeyEvent.ACTION_DOWN),
            ),
            conn.sentKeys,
        )
    }

    private fun setupFocusedView(): Pair<TerminalInputView, RecordingConnection> {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val (view, conn) = setupView()
        controller.get().setContentView(view)
        controller.windowFocusChanged(true)
        view.requestFocus()
        shadowOf(Looper.getMainLooper()).idle()
        return view to conn
    }

    /** The press and the release a character typed without a key goes as. */
    private fun typedKey(code: Int, meta: Int, unicode: Int) =
        listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { SentKey("pane-1", code, meta, unicode, it) }

    @Test fun aCharacterTypedWithAltGrThroughTheEditorGoesWithTheSideOfAltOnEveryEvent() {
        val (view, conn) = setupFocusedView()
        val editor = view.onCreateInputConnection(EditorInfo())
        val altGr = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
        val zero: (Int) -> Int = { m -> if (m and KeyEvent.META_ALT_RIGHT_ON != 0) '@'.code else 'à'.code }
        for ((action, repeat) in listOf(KeyEvent.ACTION_DOWN to 0, KeyEvent.ACTION_DOWN to 1, KeyEvent.ACTION_UP to 0)) {
            assertTrue(editor.sendKeyEvent(MappedKeyEvent(action, KeyEvent.KEYCODE_0, altGr, zero, repeat)))
        }
        assertEquals(listOf(0, 2, 1).map { SentKey("pane-1", KeyEvent.KEYCODE_0, altGr, '@'.code, it) }, conn.sentKeys)
    }

    @Test fun shiftArmedWithASoftKeyboardCharacterGoesWithTheShiftedOne() {
        val (view, conn) = setupFocusedView()
        val editor = view.onCreateInputConnection(EditorInfo())
        for (armed in listOf(setOf("Shift"), setOf("Ctrl", "Shift"))) for ((text, shifted) in listOf("[" to '{', "é" to 'É')) {
            conn.sentKeys.clear()
            view.stickyMeta = stickyMeta(armed)
            assertTrue(editor.commitText(text, 1))
            assertEquals("$armed with $text", typedKey(0, stickyMeta(armed), shifted.code), conn.sentKeys)
        }
        assertTrue(conn.sentTexts.isEmpty())
    }

    @Test fun aCharacterTheKeyboardComposesGoesWithTheArmedModifierOnce() {
        val (view, conn) = setupFocusedView()
        for (modifier in listOf("Ctrl", "Alt")) for (text in listOf("é", "Ế", "с", "λ", "[", "/")) {
            conn.sentKeys.clear()
            conn.sentTexts.clear()
            val meta = stickyMeta(setOf(modifier))
            val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
            view.stickyMeta = meta
            assertTrue(editor.setComposingText(text, 1))
            val sent = typedKey(0, meta, text.codePointAt(0))
            assertEquals("$modifier with $text", sent, conn.sentKeys)
            assertEquals("the modifier is used up", 0, view.stickyMeta)
            // The keyboard ends the composition it still holds: that editor is closed, and nothing goes again.
            editor.commitText(text, 1)
            editor.finishComposingText()
            assertEquals(sent, conn.sentKeys)
            assertTrue("$modifier with $text", conn.sentTexts.isEmpty())
            // The next text starts afresh.
            val next = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
            assertEquals("", next.editable.toString())
            next.commitText("x", 1)
            assertEquals(listOf("pane-1" to "x"), conn.sentTexts)
        }
    }

    @Test fun whatIsNoTypedCharacterIsComposedWhileAModifierIsArmed() {
        val (view, conn) = setupFocusedView()
        // What an input method may still convert or join: letters of other scripts, signs, full-width characters, the
        // Chunjiin dot, a mark alone. Several characters are text, and half of a character is none.
        val composed = listOf("한", "か", "々", "ー", "〆", "→", "ｋ", "１", "Ⅰ", "·", "ㆍ", "\u0301", "ª", "ʰ", "µ", "ա", "😀", "\n", "éa", "\uD83D")
        for (text in composed) {
            val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
            conn.sentKeys.clear()
            view.stickyMeta = stickyMeta(setOf("Ctrl"))
            assertTrue(editor.setComposingText(text, 1))
            assertTrue(text, conn.sentKeys.isEmpty())
            assertEquals(text, editor.editable.toString())
            editor.setComposingText("", 1)
        }
        conn.sentKeys.clear()
        // Shift alone takes no composed key.
        val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
        view.stickyMeta = stickyMeta(setOf("Shift"))
        assertTrue(editor.setComposingText("é", 1))
        assertTrue(conn.sentKeys.isEmpty())
    }

    @Test fun aConversionOfTheInputMethodStaysItsCompositionWhileAModifierIsArmed() {
        val (view, conn) = setupFocusedView()
        val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
        view.stickyMeta = stickyMeta(setOf("Ctrl"))
        for (text in listOf("か", "→", "⇒")) {
            assertTrue(editor.setComposingText(text, 1))
            assertEquals(text, editor.editable.toString())
        }
        // An arrow is text as it is composed, and the next candidate takes its place: no key with Ctrl.
        assertEquals(listOf("pane-1" to "→", "pane-1" to "⇒"), conn.sentTexts)
        assertEquals(typedKey(KeyEvent.KEYCODE_DEL, 0, 0), conn.sentKeys)
    }

    @Test fun aCharacterThatReplacesOneTheRemoteHasIsNoKeyOfTheArmedModifier() {
        val ctrl = stickyMeta(setOf("Ctrl"))
        val replacements = mapOf<String, (TerminalEditor) -> Unit>(
            "composed" to { it.setComposingText("é", 1) }, "committed" to { it.commitText("é", 1) })
        for ((how, replace) in replacements) {
            val (view, conn) = setupFocusedView()
            val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
            assertTrue(editor.commitText("e", 1))
            // The keyboard takes the e back into its composition and makes é of it.
            view.stickyMeta = ctrl
            assertTrue(editor.setComposingRegion(0, 1))
            replace(editor)
            // Ctrl+Backspace deletes a word in many programs: the Backspace that makes room is the editor's own.
            assertEquals(how, typedKey(KeyEvent.KEYCODE_DEL, 0, 0), conn.sentKeys)
            assertEquals(how, listOf("pane-1" to "e", "pane-1" to "é"), conn.sentTexts)
            assertEquals("$how: Ctrl waits for a key", ctrl, view.stickyMeta)
        }
    }

    @Test fun aBackspaceThePersonTypesKeepsTheArmedModifier() {
        val ctrl = stickyMeta(setOf("Ctrl"))
        val backspaces = mapOf<String, (TerminalEditor) -> Unit>(
            "deleted" to { it.deleteSurroundingText(1, 0) },
            "taken back and deleted" to { it.setComposingRegion(0, 1); it.deleteSurroundingText(1, 0) },
            "taken back and composed as nothing" to { it.setComposingRegion(0, 1); it.setComposingText("", 1) },
            "taken back and committed as nothing" to { it.setComposingRegion(0, 1); it.commitText("", 1) })
        for ((how, backspace) in backspaces) {
            val (view, conn) = setupFocusedView()
            val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
            assertTrue(editor.commitText("e", 1))
            view.stickyMeta = ctrl
            backspace(editor)
            assertEquals(how, typedKey(KeyEvent.KEYCODE_DEL, ctrl, 0), conn.sentKeys)
            assertEquals(how, 0, view.stickyMeta)
        }
    }

    @Test fun aCharacterTypedWhileAModifierIsArmedGoesWithIt() {
        val (view, conn) = setupFocusedView()
        val editor = view.onCreateInputConnection(EditorInfo())
        val typed = mapOf<String, (String) -> Unit>("soft keyboard" to { editor.commitText(it, 1) }, "key bar" to view::sendText)
        // Android names no key for these: they go with key code 0, and the core finds the key. A letter brings its own.
        val codes = mapOf(" " to 0, "[" to 0, "/" to 0, "?" to 0, "é" to 0, "［" to 0, "１" to 0, "한" to 0, "\n" to 0, "c" to KeyEvent.KEYCODE_C)
        for ((from, type) in typed) for (modifier in listOf("Ctrl", "Alt")) for ((text, code) in codes) {
            val meta = stickyMeta(setOf(modifier))
            conn.sentKeys.clear()
            view.stickyMeta = meta
            type(text)
            assertEquals(
                "$modifier with \"$text\" from the $from",
                typedKey(code, meta, text[0].code),
                conn.sentKeys,
            )
        }
        assertTrue("none went as text, without its modifier", conn.sentTexts.isEmpty())

        // Several characters at once are text, as before.
        conn.sentKeys.clear()
        view.stickyMeta = stickyMeta(setOf("Ctrl"))
        editor.commitText("ls", 1)
        assertEquals(listOf("pane-1" to "ls"), conn.sentTexts)
        assertTrue(conn.sentKeys.isEmpty())
    }

    /**
     * A key as Android's own map lookup answers it (AOSP `KeyCharacterMap::matchesMetaState`): none with Ctrl or Meta,
     * [alt] with either Alt, else [plain] or, with Shift, [shifted]. Robolectric has no key map file, so the test gives
     * the lines of AOSP's Generic.kcm, the map of a keyboard with no layout picked.
     */
    private fun genericKey(action: Int, code: Int, meta: Int, plain: Char, shifted: Char, alt: Int = 0, repeat: Int = 0): KeyEvent =
        MappedKeyEvent(action, code, meta, { m ->
            when {
                m and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK) != 0 -> 0
                m and KeyEvent.META_ALT_MASK != 0 -> alt
                m and KeyEvent.META_SHIFT_ON != 0 -> shifted.code
                else -> plain.code
            }
        }, repeat)

    private val leftAlt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
    private val rightAlt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON

    @Test fun aCtrlChordBringsTheCharacterItsKeyTypesWithoutCtrl() {
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val steps = listOf(KeyEvent.ACTION_DOWN to 0, KeyEvent.ACTION_DOWN to 1, KeyEvent.ACTION_UP to 0)
        val chords = listOf(
            Triple(KeyEvent.KEYCODE_LEFT_BRACKET, ctrl, '[') to '{', Triple(KeyEvent.KEYCODE_I, ctrl, 'i') to 'I',
            Triple(KeyEvent.KEYCODE_2, ctrl or shift, '2') to '@', Triple(KeyEvent.KEYCODE_C, ctrl or shift, 'c') to 'C',
            Triple(KeyEvent.KEYCODE_M, ctrl or leftAlt, 'm') to 'M',
        )
        for ((key, shifted) in chords) {
            val (code, meta, plain) = key
            val expected = if (meta and KeyEvent.META_SHIFT_ON != 0) shifted.code else plain.code
            val (view, conn) = setupFocusedView()
            val editor = view.onCreateInputConnection(EditorInfo())
            for ((action, repeat) in steps) assertTrue(view.dispatchHardwareKey(genericKey(action, code, meta, plain, shifted, repeat = repeat), true))
            // An input method that hands the key back sends it through the editor.
            for ((action, repeat) in steps) assertTrue(editor.sendKeyEvent(genericKey(action, code, meta, plain, shifted, repeat = repeat)))
            assertEquals(List(2) { listOf(0, 2, 1) }.flatten().map { SentKey("pane-1", code, meta, 0, it) }, conn.sentKeys)
            assertEquals("$shifted", List(6) { expected }, conn.plainChars)
        }

        // Ctrl of the key bar with a hardware key; and a key with no such modifier brings none.
        val (view, conn) = setupView()
        view.stickyMeta = stickyMeta(setOf("Ctrl"))
        for (i in 0..1) view.dispatchHardwareKey(genericKey(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_LEFT_BRACKET, 0, '[', '{'), true)
        assertEquals(listOf(0, '['.code), conn.sentKeys.map { it.unicode })
        assertEquals(listOf('['.code, 0), conn.plainChars)
    }

    @Test fun leftAltStartsNoAccentAndItsReleaseIsTheKeys() {
        val accents = listOf(
            Triple(KeyEvent.KEYCODE_E, 'e', 0x00B4), Triple(KeyEvent.KEYCODE_I, 'i', 0x02C6), Triple(KeyEvent.KEYCODE_N, 'n', 0x02DC),
            Triple(KeyEvent.KEYCODE_U, 'u', 0x00A8), Triple(KeyEvent.KEYCODE_GRAVE, '`', 0x02CB),
        )
        for ((code, char, accent) in accents) {
            val dead = KeyCharacterMap.COMBINING_ACCENT or accent
            val (view, conn) = setupView()
            fun send(action: Int, meta: Int) =
                assertTrue(view.dispatchHardwareKey(genericKey(action, code, meta, char, char.uppercaseChar(), dead), true))
            fun typeA() = view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true)

            send(KeyEvent.ACTION_DOWN, leftAlt)
            // Alt let go before the key: the release is the letter's, as the press was, and not the accent's.
            send(KeyEvent.ACTION_UP, 0)
            typeA()
            assertEquals(listOf(leftAlt, 0, 0), conn.sentKeys.map { it.meta })
            assertEquals(listOf(char.code, 'a'.code), conn.sentKeys.drop(1).map { it.unicode })
            assertEquals("the core knows the key's own character", char.code, conn.plainChars.first())

            // Right Alt makes the accent, on the release too, and so do both.
            for (meta in listOf(rightAlt, leftAlt or rightAlt)) {
                conn.sentKeys.clear()
                conn.plainChars.clear()
                send(KeyEvent.ACTION_DOWN, meta)
                send(KeyEvent.ACTION_UP, 0)
                typeA()
                assertEquals(listOf(dead, dead), conn.sentKeys.take(2).map { it.unicode })
                assertEquals(KeyEvent.getDeadChar(accent, 'a'.code).takeIf { it != 0 } ?: 'a'.code, conn.sentKeys.last().unicode)
                assertEquals("a pinned character is the one", listOf(0, 0, 0), conn.plainChars)
            }
        }
    }

    @Test fun shiftSixThenATypesACircumflexAndKeepsDeadKeyOnRelease() {
        val (view, conn) = setupView()
        val deadCircumflex = KeyCharacterMap.COMBINING_ACCENT or 0x02C6
        // U.S. International Shift+6 reports COMBINING_ACCENT | 0x02C6 while Shift is held,
        // and '6' if Shift is released before the 6 key lifts.
        val sixMap: (Int) -> Int = { m -> if (m and KeyEvent.META_SHIFT_ON != 0) deadCircumflex else '6'.code }
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON), true))
        assertTrue(view.dispatchHardwareKey(MappedKeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_6, KeyEvent.META_SHIFT_ON, sixMap), true))
        // Releasing Shift before releasing 6 still delivers the dead accent on 6's ACTION_UP.
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT), true))
        assertTrue(view.dispatchHardwareKey(MappedKeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_6, 0, sixMap), true))
        // Pressing 'a' composes with the pending circumflex via AOSP KeyEvent.getDeadChar -> 'â'.
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true))
        assertTrue(view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, 'a'.code), true))

        assertEquals(
            listOf(
                SentKey("pane-1", KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, 0, KeyEvent.ACTION_DOWN),
                SentKey("pane-1", KeyEvent.KEYCODE_6, KeyEvent.META_SHIFT_ON, deadCircumflex, KeyEvent.ACTION_DOWN),
                SentKey("pane-1", KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0, KeyEvent.ACTION_UP),
                SentKey("pane-1", KeyEvent.KEYCODE_6, 0, deadCircumflex, KeyEvent.ACTION_UP),
                SentKey("pane-1", KeyEvent.KEYCODE_A, 0, 'â'.code, KeyEvent.ACTION_DOWN),
                SentKey("pane-1", KeyEvent.KEYCODE_A, 0, 'â'.code, KeyEvent.ACTION_UP),
            ),
            conn.sentKeys,
        )
        assertTrue(conn.sentTexts.isEmpty())
    }

    @Test fun deadCircumflexThenShiftATypesUppercaseACircumflex() {
        val (view, conn) = setupView()
        val deadCircumflex = KeyCharacterMap.COMBINING_ACCENT or 0x02C6

        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_6, KeyEvent.META_SHIFT_ON, deadCircumflex), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_6, KeyEvent.META_SHIFT_ON, deadCircumflex), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, 0), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, KeyEvent.META_SHIFT_ON, 'A'.code), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, KeyEvent.META_SHIFT_ON, 'A'.code), true)

        assertEquals('Â'.code, conn.sentKeys.first { it.keyCode == KeyEvent.KEYCODE_A && it.action == KeyEvent.ACTION_DOWN }.unicode)
    }

    @Test fun escapeArrowsReturnAndDeleteClearAPendingDeadAccentAndReachTheTerminal() {
        val (view, conn) = setupView()
        val deadAcute = KeyCharacterMap.COMBINING_ACCENT or 0x00B4
        val navKeys = listOf(
            KeyEvent.KEYCODE_ESCAPE to 0,
            KeyEvent.KEYCODE_DPAD_LEFT to 0,
            KeyEvent.KEYCODE_DPAD_RIGHT to 0,
            KeyEvent.KEYCODE_DPAD_UP to 0,
            KeyEvent.KEYCODE_DPAD_DOWN to 0,
            KeyEvent.KEYCODE_ENTER to '\n'.code,
            KeyEvent.KEYCODE_DEL to 0,
            KeyEvent.KEYCODE_FORWARD_DEL to 0,
        )

        for ((code, unicode) in navKeys) {
            conn.sentKeys.clear()
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, code, 0, unicode), true)
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, code, 0, unicode), true)
            // After the nav key cleared the dead accent, 'a' stays plain 'a' (not 'á').
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true)
            view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, 'a'.code), true)

            val navSent = conn.sentKeys.first { it.keyCode == code && it.action == KeyEvent.ACTION_DOWN }
            assertEquals("nav key $code", unicode, navSent.unicode)
            val aSent = conn.sentKeys.first { it.keyCode == KeyEvent.KEYCODE_A && it.action == KeyEvent.ACTION_DOWN }
            assertEquals("letter after nav key $code", 'a'.code, aSent.unicode)
        }
    }

    @Test fun imeTextAndPaneChangesClearAPendingDeadAccentSoNothingComposesTwice() {
        val (view, conn) = setupView()
        val deadAcute = KeyCharacterMap.COMBINING_ACCENT or 0x00B4

        // Text sent through the IME path clears a pending hardware dead accent.
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
        view.sendText("á")
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true)
        assertEquals('a'.code, conn.sentKeys.last().unicode)

        // Switching the bound pane clears a pending hardware dead accent.
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
        view.target = { "pane-2" }
        view.refreshEditorTarget()
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true)
        assertEquals("pane-2", conn.sentKeys.last().block)
        assertEquals('a'.code, conn.sentKeys.last().unicode)

        // Losing window focus (e.g. a focusable accent dialog) clears a pending hardware dead accent.
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_APOSTROPHE, 0, deadAcute), true)
        view.onWindowFocusChanged(false)
        view.onWindowFocusChanged(true)
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 'a'.code), true)
        assertEquals('a'.code, conn.sentKeys.last().unicode)
    }

    @Test fun veloDoesNotInterceptHardwareKeysBeforeAndroidImeInputStage() {
        // Android's ViewRootImpl dispatches hardware keys through ViewPreImeInputStage -> ImeInputStage
        // -> ViewPostImeInputStage (MainActivity.dispatchKeyEvent). Because neither TerminalInputView nor
        // MainActivity intercepts keys pre-IME, an active IME receives Escape, arrows, Return and Delete
        // first during composition and consumes them before MainActivity.dispatchKeyEvent ever runs.
        assertEquals(
            View::class.java,
            TerminalInputView::class.java.getMethod("dispatchKeyEventPreIme", KeyEvent::class.java).declaringClass,
        )
        assertEquals(
            View::class.java,
            TerminalInputView::class.java.getMethod("onKeyPreIme", Int::class.javaPrimitiveType, KeyEvent::class.java).declaringClass,
        )
        assertTrue(
            MainActivity::class.java.declaredMethods.none { it.name == "dispatchKeyEventPreIme" || it.name == "onKeyPreIme" },
        )

        // When a focusable accent popup or Dialog (e.g. CharacterPickerDialog) takes window focus,
        // TerminalInputView loses focused input and hardwareKeyRoute switches from Forward to PassOn.
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val (view, _) = setupView()
        controller.get().setContentView(view)
        controller.windowFocusChanged(true)
        view.requestFocus()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(view.acceptsFocusedInput)
        assertEquals(
            HardwareKeyRoute.Forward,
            hardwareKeyRoute(
                fromHardware = true,
                systemKey = false,
                terminalOwnsFocus = view.acceptsFocusedInput,
                panesPaused = false,
                otherEditorFocused = false,
            ),
        )
        controller.windowFocusChanged(false)
        assertFalse(view.acceptsFocusedInput)
        assertEquals(
            HardwareKeyRoute.PassOn,
            hardwareKeyRoute(
                fromHardware = true,
                systemKey = false,
                terminalOwnsFocus = view.acceptsFocusedInput,
                panesPaused = false,
                otherEditorFocused = false,
            ),
        )
    }

    @Test fun postImeCompositionFlushesOnNonModifierAndStaysIntactOnModifier() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val (view, conn) = setupView()
        controller.get().setContentView(view)
        controller.windowFocusChanged(true)
        view.requestFocus()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(view.acceptsFocusedInput)

        // Create an editor connection with an active Hangul composition.
        val editor = view.onCreateInputConnection(EditorInfo()) as TerminalEditor
        assertTrue(editor.setComposingText("하", 1))
        assertTrue(conn.sentTexts.isEmpty())

        // A hardware Shift does not flush the composition.
        assertFalse(keyFlushesComposition(modifier = KeyEvent.isModifierKey(KeyEvent.KEYCODE_SHIFT_LEFT)))
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_ON, 0), true)
        assertEquals("하", editor.editable.toString())
        assertTrue(conn.sentTexts.isEmpty())

        // Once the IME declines Escape in ImeInputStage and it reaches dispatchHardwareKey post-IME,
        // Velo flushes "하" first and then forwards Escape to the terminal.
        assertTrue(keyFlushesComposition(modifier = KeyEvent.isModifierKey(KeyEvent.KEYCODE_ESCAPE)))
        view.dispatchHardwareKey(keyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0, 0), true)
        assertEquals(listOf("pane-1" to "하"), conn.sentTexts)
        assertEquals(KeyEvent.KEYCODE_ESCAPE, conn.sentKeys.last().keyCode)
    }
}
