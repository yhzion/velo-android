package io.github.yhzion.velo.ui

import android.app.Activity
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * What the keyboard composes while a new tab, pane or session opens (#1362): the syllable begun before the person asked
 * for it is the pane's before, and one begun after goes on in the new pane as if nothing had changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TerminalNewPaneCompositionTest {
    private val controller = Robolectric.buildActivity(Activity::class.java)
    private lateinit var host: HostConnection
    private lateinit var input: TerminalInputView
    private lateinit var ime: InputConnection
    private var pane = "old"

    @Before fun bindPane() {
        val activity = controller.setup().get()
        input = TerminalInputView(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(input) })
        host = fakeConnection(activity, UiState(session = "session", focused = pane))
        shadowOf(Looper.getMainLooper()).idle()
        input.connection = host
        input.target = { pane }
        input.workspaceAcceptsInput = true
        input.refreshEditorTarget()
        input.requestFocus()
        controller.windowFocusChanged(true)
        input.onActivityResumed()
        ime = checkNotNull(input.onCreateInputConnection(EditorInfo()))
        forget()
    }

    @After fun unbind() {
        input.disconnectInput()
        host.destroy()
        controller.close()
        forget()
    }

    private fun forget() {
        ShadowVeloCore.texts.clear()
        ShadowVeloCore.preedits.clear()
        ShadowVeloCore.wentOn = null
    }

    /** The state names the new pane, which the core says got what was typed for it, or which the person picked. */
    private fun shows(block: String, asked: Boolean) {
        ShadowVeloCore.wentOn = if (asked) pane to block else null
        pane = block
        input.refreshEditorTarget()
    }

    @Test fun aSyllableGoesOnInTheNewPane() {
        ime.setComposingText("하", 1)
        shows("new", asked = true)
        assertEquals(listOf("old" to "하", "old" to "", "new" to "하"), ShadowVeloCore.preedits)
        // The same connection: the keyboard was not made to start over, and what it composed is still before its cursor.
        assertTrue(ime.setComposingText("한", 1))
        assertEquals("한", ime.getTextBeforeCursor(10, 0).toString())
        ime.commitText("한", 1)
        assertEquals(listOf("new" to "한"), ShadowVeloCore.texts)
        assertEquals("new" to "", ShadowVeloCore.preedits.last())
    }

    @Test fun theCharacterBeforeTheCursorIsStillThereInTheNewPane() {
        ime.commitText("한", 1)
        shows("new", asked = true)
        assertEquals("한", ime.getTextBeforeCursor(10, 0).toString())
    }

    @Test fun aSyllableIsDroppedInAPaneThePersonPicked() {
        ime.setComposingText("하", 1)
        shows("beside", asked = false)
        assertEquals("old" to "", ShadowVeloCore.preedits.last())
        // The keyboard was made to start over: what it still sends by the connection before goes nowhere.
        ime.commitText("한", 1)
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    @Test fun whatIsComposedAsANewPaneIsAskedForIsThePaneBefores() {
        for ((op, args) in listOf(
            "newWindow" to emptyArray(), "newSession" to emptyArray(),
            "split" to arrayOf<Pair<String, Any?>>("block" to "old", "dir" to "right"), "newFloating" to arrayOf<Pair<String, Any?>>("block" to "old"),
        )) {
            ShadowVeloCore.texts.clear()
            ime.setComposingText("한", 1)
            ShadowVeloCore.onCommand = { assertEquals("sent before $op, which holds what comes after", listOf("old" to "한"), ShadowVeloCore.texts) }
            try { host.op(op, *args) } finally { ShadowVeloCore.onCommand = null }
            assertEquals(op, listOf("old" to "한"), ShadowVeloCore.texts)
            ime = checkNotNull(input.onCreateInputConnection(EditorInfo()))
        }
    }

    @Test fun anotherCommandLeavesTheCompositionAlone() {
        ime.setComposingText("한", 1)
        host.op("zoom", "block" to "old")
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
        ime.commitText("한", 1)
        assertEquals(listOf("old" to "한"), ShadowVeloCore.texts)
    }

    @Test fun theCharacterBeforeTheCursorIsForgottenAsANewPaneIsAskedFor() {
        ime.commitText("ㅎ", 1)
        assertEquals("ㅎ", ime.getTextBeforeCursor(10, 0).toString())
        host.op("newWindow")
        // It is in the pane before: a keyboard that took it back into its composition would erase it in the new one.
        assertEquals("", ime.getTextBeforeCursor(10, 0).toString())
    }

    @Test fun onlyTheRemoteOnScreenFinishesTheTyping() {
        assertNotNull(host.finishTyping)
        val other = fakeConnection(controller.get(), UiState(server = "other", session = "session", focused = "pane"))
        input.connection = other
        assertNull(host.finishTyping)
        assertNotNull(other.finishTyping)
        input.disconnectInput()
        assertNull(other.finishTyping)
        other.destroy()
    }
}
