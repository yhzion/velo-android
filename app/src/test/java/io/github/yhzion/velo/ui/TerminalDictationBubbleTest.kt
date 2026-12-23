package io.github.yhzion.velo.ui

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TerminalDictationBubbleTest {
    private val controller = Robolectric.buildActivity(Activity::class.java)
    private lateinit var host: HostConnection
    private lateinit var input: TerminalInputView
    private lateinit var ime: InputConnection
    private var fieldId = -1
    private var changes = 0
    private val transcript = "버블로 받아쓴 문장입니다."
    private val write = "pane" to transcript

    @Before fun bindPane() {
        val activity = controller.setup().get()
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        input = TerminalInputView(activity)
        val parent = object : FrameLayout(activity) {
            override fun requestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean {
                val source = shadowOf(event)
                if (source.sourceRoot === input) {
                    if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) fieldId = source.virtualDescendantId
                    if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && source.virtualDescendantId == fieldId) {
                        assertTrue(event.text.isEmpty())
                        assertNull(event.beforeText)
                        changes++
                    }
                }
                return super.requestSendAccessibilityEvent(child, event)
            }
        }
        parent.addView(input)
        activity.setContentView(parent)
        host = fakeConnection(activity, UiState(status = "connected", session = "session", focused = "pane"))
        shadowOf(Looper.getMainLooper()).idle()
        input.connection = host
        input.target = { "pane" }
        input.workspaceAcceptsInput = true
        input.refreshEditorTarget()
        input.requestFocus()
        controller.windowFocusChanged(true)
        input.onActivityResumed()
        ime = checkNotNull(input.onCreateInputConnection(EditorInfo()))
        assertTrue(field().isFocused && field().isEditable)
        ShadowVeloCore.texts.clear()
    }

    @After fun unbind() {
        input.disconnectInput()
        host.destroy()
        controller.close()
        ShadowVeloCore.texts.clear()
    }

    private fun field() = checkNotNull(input.accessibilityNodeProvider.createAccessibilityNodeInfo(fieldId))

    private fun setFieldText(text: String) = input.accessibilityNodeProvider.performAction(fieldId,
        AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        })

    /** Typeless 2.15.0: absent a text-change event from the target window, retry SET_TEXT only
     * if the same focused field still reports its old, readable value. No wall-clock sleep needed. */
    private fun dictate(deliverEvent: Boolean = true): Boolean {
        val before = field().text?.toString()
        val previous = changes
        // Android delivers AccessibilityInputConnection.commitText to the served editor as this batch.
        ime.beginBatchEdit()
        ime.finishComposingText()
        assertTrue(ime.commitText(transcript, 1, null))
        ime.endBatchEdit()
        if (deliverEvent && changes > previous) return true
        val after = field().text?.toString() ?: return false
        if (before == null || !field().isFocused) return false
        return if (after == before) setFieldText(transcript) else transcript in after
    }

    @Test fun eachUtteranceOverAnotherKeyboardArrivesOnceAndIsConfirmed() {
        repeat(2) { index ->
            val confirmed = dictate()
            assertEquals(List(index + 1) { write }, ShadowVeloCore.texts)
            assertTrue("The bubble did not receive confirmation", confirmed)
            assertEquals(index + 1, changes)
        }
    }

    /** The text a service sets takes the place of what the keyboard composes, which is not sent as its editors close (#1365). */
    @Test fun aSetTextTakesThePlaceOfWhatIsComposed() {
        ime.setComposingText("받", 1)
        assertTrue(setFieldText(transcript))
        assertEquals(listOf(write), ShadowVeloCore.texts)
    }

    @Test fun aMissedEventDoesNotLookLikeAnUnchangedEmptyDocument() {
        dictate(deliverEvent = false)
        assertEquals(listOf(write), ShadowVeloCore.texts)
        assertNull(field().text)
    }

    @Test fun theNodeStillAcceptsAnInsertWhenThereIsNoInputConnectionCommit() {
        assertTrue(setFieldText(transcript))
        assertEquals(listOf(write), ShadowVeloCore.texts)
        assertEquals(1, changes)
        assertFalse(setFieldText("\u001b"))
        assertEquals(1, changes)
    }

    @Test fun theSelectedKeyboardStillCommitsIdenticalTextTwice() {
        repeat(2) { assertTrue(ime.commitText(transcript, 1)) }
        assertEquals(listOf(write, write), ShadowVeloCore.texts)
    }

    @Test fun multilineDictationIsNotAcknowledgedUntilThePasteIsSent() {
        val lines = "첫 줄\n다음 줄"
        // No confirmation handler: the core refuses the paste.
        assertTrue(ime.commitText(lines, 1))
        assertEquals(0, changes)
        assertTrue(ShadowVeloCore.texts.isEmpty())

        lateinit var asked: KeyboardPaste
        input.onPasteQuestion = { asked = it }
        assertTrue(ime.commitText(lines, 1))
        assertEquals(lines, asked.text)
        input.pasteAnswered() // Cancel
        assertEquals(0, changes)
        assertTrue(ShadowVeloCore.texts.isEmpty())

        assertTrue(ime.commitText(lines, 1))
        assertEquals(0, changes)
        input.pasteAnswered()
        input.sendPanePaste(asked.conn, asked.block, asked.text, confirmed = true)
        assertEquals(listOf("pane" to lines), ShadowVeloCore.texts)
        assertEquals(1, changes)

        input.target = { "other" }
        input.refreshEditorTarget()
        input.sendPanePaste(asked.conn, asked.block, asked.text, confirmed = true)
        assertEquals(1, changes) // The field now belongs to another pane.
    }

    @Test fun aDeferredTranscriptIsAcknowledgedOnDeliveryButNotIfDiscarded() {
        controller.windowFocusChanged(false)
        assertTrue(ime.commitText(transcript, 1, null))
        assertTrue(ShadowVeloCore.texts.isEmpty())
        assertEquals(0, changes)
        controller.windowFocusChanged(true)
        assertEquals(listOf(write), ShadowVeloCore.texts)
        assertEquals(1, changes)

        controller.windowFocusChanged(false)
        assertTrue(ime.commitText(transcript, 1, null))
        input.onActivityPaused()
        controller.windowFocusChanged(true)
        input.onActivityResumed()
        assertEquals(listOf(write), ShadowVeloCore.texts)
        assertEquals(1, changes)
    }
}
