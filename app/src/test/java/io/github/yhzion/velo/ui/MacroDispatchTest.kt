package io.github.yhzion.velo.ui

import android.view.KeyEvent.*
import io.github.yhzion.velo.parseMacro
import org.junit.Assert.assertEquals
import org.junit.Test

class MacroDispatchTest {
    private fun trace(source: String, allowedEvents: Int = Int.MAX_VALUE): List<String> = buildList {
        dispatchMacro(requireNotNull(parseMacro(source)), { size < allowedEvents }, { add("text:$it") },
            { code, meta, unicode, action -> add("$action:$code:$meta:$unicode") })
    }

    @Test fun prefixChordDoesNotModifyFollowingKey() {
        // Pane.encodeKey receives no printable Unicode for a Ctrl-letter; the encoder supplies the control byte.
        assertEquals(listOf("$ACTION_DOWN:$KEYCODE_B:$META_CTRL_ON:0", "$ACTION_UP:$KEYCODE_B:$META_CTRL_ON:0",
            "$ACTION_DOWN:$KEYCODE_M:0:${'m'.code}", "$ACTION_UP:$KEYCODE_M:0:${'m'.code}"), trace("key Ctrl+B\nkey m"))
    }

    @Test fun literalTextNeverGainsEnterOrLosesSpaces() {
        assertEquals(listOf("text:  한글 ;!?  "), trace("text   한글 ;!?  "))
    }

    @Test fun returnAndLineFeedSendExactIndependentBytes() {
        assertEquals(listOf("text:\r", "text:\n", "text:x", "text:\n"), trace("key CR\nkey LF\ntext x\nkey LF"))
    }

    @Test fun mixedEventsStayInSourceOrder() {
        assertEquals(listOf("text:앞", "0:$KEYCODE_M:0:109", "1:$KEYCODE_M:0:109", "text:뒤!"),
            trace("text 앞\nkey m\ntext 뒤!"))
    }

    @Test fun invalidatedTargetNeverReceivesTheRest() {
        val source = "text prefix\nkey m\ntext suffix"
        assertEquals(emptyList<String>(), trace(source, 0))
        assertEquals(listOf("text:prefix"), trace(source, 1))
        assertEquals(listOf("text:prefix", "0:$KEYCODE_M:0:109"), trace(source, 2))
    }
}
