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
 * [MainActivity.dispatchKeyEvent] (#910).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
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

        override fun key(block: String, keyCode: Int, meta: Int, unicode: Int, action: Int) {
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
