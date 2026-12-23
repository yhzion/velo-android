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
 * What the keyboard composes as the input leaves its pane. While a new tab, pane or session opens (#1362) a syllable begun
 * before the person asked for it is the pane's before, and one begun after goes on in the new pane as if nothing had
 * changed. In every other case it goes to the pane that shows it (#1365).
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
        host = fakeConnection(activity, UiState(status = "connected", session = "session", focused = pane))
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

    @Test fun aSyllableStaysInThePaneBeforeWhenAnotherOneGetsTheFocus() {
        ime.setComposingText("하", 1)
        shows("beside", asked = false)
        assertEquals("old" to "", ShadowVeloCore.preedits.last())
        assertEquals(listOf("old" to "하"), ShadowVeloCore.texts)
        // The keyboard was made to start over: what it still sends by the connection before goes nowhere.
        ime.commitText("한", 1)
        assertEquals(listOf("old" to "하"), ShadowVeloCore.texts)
    }

    /** Samsung Keyboard takes the digit before the cursor back into its composition (#282): the pane has it already. */
    @Test fun onlyWhatThePaneDoesNotHaveYetIsSent() {
        ime.commitText("1", 1)
        ime.setComposingRegion(0, 1)
        ime.setComposingText("1하", 1)
        shows("beside", asked = false)
        assertEquals(listOf("old" to "1", "old" to "하"), ShadowVeloCore.texts)
    }

    @Test fun aWordGoesToItsPaneOnceAsTheAppIsLeft() {
        ime.setComposingText("한글", 1)
        input.onActivityPaused()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
        // Android ends the keyboard's composition as the window loses the focus, and starts its input anew on the way back.
        ime.finishComposingText()
        controller.windowFocusChanged(false)
        controller.windowFocusChanged(true)
        input.onActivityResumed()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun whatIsComposedBehindAnotherWindowIsNotSentAsTheAppIsLeft() {
        controller.windowFocusChanged(false)
        ime.setComposingText("받아쓰는 중", 1)
        input.onActivityPaused()
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    /** A menu with a window of its own takes the focus, and Android ends the keyboard's connection for it. */
    @Test fun aWordGoesToItsPaneOnceAsAndroidEndsTheConnection() = connectionEnds(finishedFirst = false)
    @Test fun aWordGoesToItsPaneOnceAsAndroidEndsTheCompositionAndTheConnection() = connectionEnds(finishedFirst = true)

    private fun connectionEnds(finishedFirst: Boolean) {
        ime.setComposingText("한글", 1)
        controller.windowFocusChanged(false)
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
        if (finishedFirst) ime.finishComposingText()
        ime.closeConnection()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
        controller.windowFocusChanged(true)
        input.refreshEditorTarget()
        shows("beside", asked = false)
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun aWordGoesToItsPaneBeforeACommandChosenInAMenuWithAWindowOfItsOwn() {
        ime.setComposingText("한글", 1)
        controller.windowFocusChanged(false)
        ShadowVeloCore.onCommand = { assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts) }
        try { host.op("newSession") } finally { ShadowVeloCore.onCommand = null }
        ime.closeConnection()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun whatIsComposedBehindAnotherWindowWaitsForTheFocusAndEndsWithTheConnection() {
        ime.setComposingText("받", 1)
        controller.windowFocusChanged(false)
        ime.setComposingText("받아쓴 말", 1)
        ime.finishComposingText()
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
        controller.windowFocusChanged(true)
        assertEquals(listOf("old" to "받아쓴 말"), ShadowVeloCore.texts)

        controller.windowFocusChanged(false)
        ime.setComposingText("끝나지 않은 말", 1)
        ime.closeConnection()
        assertEquals(listOf("old" to "받아쓴 말"), ShadowVeloCore.texts)
    }

    /** The word went to the pane by another way, as an accessibility service's insert: it is not sent again. */
    @Test fun aRetiredWordIsNotSentAsItsEditorsClose() {
        ime.setComposingText("한글", 1)
        input.finishCompositionBeforePaste()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
        ime.closeConnection()
        assertEquals(listOf("old" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun aWordAfterADictationIsStillSentAsTheInputLeaves() {
        controller.windowFocusChanged(false)
        ime.setComposingText("받아쓴", 1)
        ime.commitText("받아쓴 말", 1)
        controller.windowFocusChanged(true)
        ime.setComposingText("한글", 1)
        shows("beside", asked = false)
        assertEquals(listOf("old" to "받아쓴 말", "old" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun composedLinesAreNotSentAsTheInputLeaves() {
        ime.setComposingText("첫 줄\n다음 줄", 1)
        shows("beside", asked = false)
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    @Test fun whatIsComposedAsThePersonGoesElsewhereIsThePaneBefores() {
        for ((op, args) in listOf(
            "selectWindow" to arrayOf<Pair<String, Any?>>("window" to "w"), "focus" to arrayOf<Pair<String, Any?>>("block" to "beside"),
            "newWindow" to emptyArray(), "newSession" to emptyArray(),
            "split" to arrayOf<Pair<String, Any?>>("block" to "old", "dir" to "right"), "newFloating" to arrayOf<Pair<String, Any?>>("block" to "old"),
        )) {
            ShadowVeloCore.texts.clear()
            ime.setComposingText("한", 1)
            ShadowVeloCore.onCommand = { assertEquals("sent before $op, after which the core counts what is typed as for another pane", listOf("old" to "한"), ShadowVeloCore.texts) }
            try { host.op(op, *args) } finally { ShadowVeloCore.onCommand = null }
            assertEquals(op, listOf("old" to "한"), ShadowVeloCore.texts)
            ime = checkNotNull(input.onCreateInputConnection(EditorInfo()))
        }
    }

    @Test fun aWordGoesToThePaneBeforeAsThePersonChoosesAnotherSession() {
        ime.setComposingText("한", 1)
        host.selectSession("other")
        assertEquals(listOf("old" to "한"), ShadowVeloCore.texts)
    }

    @Test fun anotherCommandLeavesTheCompositionAlone() {
        ime.setComposingText("한", 1)
        host.op("scroll", "block" to "old")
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
