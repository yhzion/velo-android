package io.github.yhzion.velo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiStateTest {
    /** A state as the core writes it (#506): `session:o` is not shown, so its tab says how it places its panes. */
    private val text = """
        {"status":"connected","server":"rex","account":"me","canTransferWindow":false,"serverVersion":null,"controlApiRevision":null,"session":"session:me","window":"window:m",
         "focused":"block:m","forwards":[],
         "sessions":[
          {"id":"session:me","label":"me","tabs":[{"id":"window:m","label":"m","panes":1,"terminalBlocks":["block:m"],"active":true,
           "minimized":false,"block":"block:m","title":"m","program":"zsh","cwd":"~","activity":"idle"}]},
          {"id":"session:o","label":"o","tabs":[
           {"id":"window:s","label":"split","panes":4,"terminalBlocks":["block:f","block:a","block:c","block:w"],"active":true,
            "minimized":false,"block":"block:a","title":"a","program":"zsh","cwd":"~","activity":"idle","others":[null,null,null],
            "layout":{"dir":"row","ratio":0.25,"first":{"block":"block:c"},
             "second":{"dir":"column","ratio":0.5,"first":{"block":"block:a"},"second":{"block":"block:f"}}},
            "zoomed":"block:a","floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5}]},
           {"id":"window:e","label":"empty","panes":0,"terminalBlocks":[],"active":false,"minimized":false,
            "title":"","program":"","cwd":"","activity":"idle","layout":null,"zoomed":null,"floating":[]}]}],
         "windows":[{"id":"window:m","label":"m","layout":{"block":"block:m"},"zoomed":null,"minimized":false,"floating":[]}],
         "blocks":{"block:m":{"title":"m","program":"zsh","cwd":"~","activity":"idle"}}}
    """.trimIndent()

    @Test fun aSessionTabsLayoutDecodes() {
        val tab = UiState.decode(text).sessions[1].tabs!![0]
        assertEquals(
            LayoutNode(
                dir = "row", ratio = 0.25f, first = LayoutNode(block = "block:c"),
                second = LayoutNode(dir = "column", ratio = 0.5f, first = LayoutNode(block = "block:a"), second = LayoutNode(block = "block:f")),
            ),
            tab.layout,
        )
        assertEquals(listOf("block:c", "block:a", "block:f"), tab.layout!!.blocks())
        assertEquals("block:a", tab.zoomed)
        assertEquals(listOf(FloatingLayer("block:w", 0.125f, 0.25f, 0.5f, 0.5f)), tab.floating)
    }

    @Test fun aTabWithoutPanesAndATabOfTheShownSessionHaveNone() {
        val state = UiState.decode(text)
        for (tab in listOf(state.sessions[1].tabs!![1], state.sessions[0].tabs!![0])) {
            assertNull(tab.layout)
            assertNull(tab.zoomed)
            assertEquals(emptyList<FloatingLayer>(), tab.floating)
        }
    }

    /** The app's state arrives through [StateAccumulator]: the same fields, by the wire decoder. */
    @Test fun theWireDecoderReadsThemToo() {
        val delivered = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, text))
        val tab = delivered.state.sessions[1].tabs!![0]
        assertEquals(UiState.decode(text).sessions[1].tabs!![0], tab)
        assertEquals("block:a", tab.zoomed)
        // The steady copy, which leaves out what changes many times a second, keeps the layout.
        assertEquals(tab.layout, delivered.steady.sessions[1].tabs!![0].layout)
    }
}
