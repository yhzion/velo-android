package io.github.yhzion.velo.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiStateTest {
    /** A state as the core writes it (#506): `session:o` is not shown, so its tab says how it places its panes. */
    private val text = ScalarFixtures.state(mapOf(
        "status" to "connected", "server" to "rex", "account" to "me",
        "session" to "session:me", "window" to "window:m", "focused" to "block:m",
        "sessions" to Json.parseToJsonElement("""[
          {"id":"session:me","label":"me","tabs":[{"id":"window:m","label":"m","panes":1,"terminalBlocks":["block:m"],"active":true,
           "minimized":false,"block":"block:m","title":"m","program":"zsh","cwd":"~","activity":"idle"}]},
          {"id":"session:o","label":"o","tabs":[
           {"id":"window:s","label":"split","panes":4,"terminalBlocks":["block:f","block:a","block:c","block:w"],"active":true,
            "minimized":false,"block":"block:a","title":"a","program":"zsh","cwd":"~","activity":"idle","others":[null,null,null],
            "layout":{"dir":"row","ratio":0.25,"first":{"block":"block:c"},
             "second":{"dir":"column","ratio":0.5,"first":{"block":"block:a"},"second":{"block":"block:f"}}},
            "zoomed":"block:a","floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5}]},
           {"id":"window:e","label":"empty","panes":0,"terminalBlocks":[],"active":false,"minimized":false,
            "title":"","program":"","cwd":"","activity":"idle","layout":null,"zoomed":null,"floating":[]}]}]
        """.trimIndent()),
        "windows" to Json.parseToJsonElement("""[{"id":"window:m","label":"m","layout":{"block":"block:m"},"zoomed":null,"minimized":false,"floating":[]}]"""),
        "blocks" to Json.parseToJsonElement("""{"block:m":{"title":"m","program":"zsh","cwd":"~","activity":"idle"}}"""),
    ))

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

    /** A floating pane names its layer, and its layer's box when that is not its own (#567); both are left out by an older core. */
    @Test fun aFloatingPanesLayerAndBoxDecode() {
        val with = text.replace(""""floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5}]""",
            """"floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5,"layer":"layer:s","box":[0.125,0.25,0.75,0.5]},""" +
                """{"block":"block:v","x":0.1,"y":0.1,"w":0.5,"h":0.5,"layer":"layer:f"}]""")
        assertEquals(listOf(
            FloatingLayer("block:w", 0.125f, 0.25f, 0.5f, 0.5f, layer = "layer:s", box = listOf(0.125f, 0.25f, 0.75f, 0.5f)),
            FloatingLayer("block:v", 0.1f, 0.1f, 0.5f, 0.5f, layer = "layer:f"),
        ), UiState.decode(with).sessions[1].tabs!![0].floating)
        val without = UiState.decode(text).sessions[1].tabs!![0].floating.single()
        assertEquals("", without.layer)
        assertNull(without.box)
    }

    /** A floating layer with a split has its layout (#572); a state without it, an older core's or one with no such layer, has none. */
    @Test fun aFloatingLayersLayoutDecodes() {
        val with = text.replace(""""floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5}]""",
            """"floating":[{"block":"block:w","x":0.125,"y":0.25,"w":0.5,"h":0.5}],""" +
                """"floatingLayouts":[{"layer":"layer:s","layout":{"dir":"row","ratio":0.3,"first":{"block":"block:w"},"second":{"block":"block:v"}}}]""")
        assertEquals(listOf(FloatingLayout("layer:s", LayoutNode(dir = "row", ratio = 0.3f, first = LayoutNode(block = "block:w"), second = LayoutNode(block = "block:v")))),
            UiState.decode(with).sessions[1].tabs!![0].floatingLayouts)
        assertEquals(emptyList<FloatingLayout>(), UiState.decode(text).sessions[1].tabs!![0].floatingLayouts)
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

    /** A delivery may carry a top-level key no field of the state has: the core sent `url`, `hosts` and
     *  `hostsHash` until #359 removed them, and the wire decoder must keep taking such a state (`UiState.wireJson`
     *  ignores unknown keys, #873). */
    @Test fun aStateCarryingAnExtraTopLevelKeyStillDecodes() {
        val withExtra = text.replaceFirst("{", """{"url":"rex://127.0.0.1",""")
        val delivered = checkNotNull(StateAccumulator { error("unexpected resync") }.accept(1, true, withExtra))
        assertEquals(UiState.decode(text).sessions, delivered.state.sessions)
        assertEquals(UiState.decode(text).blocks, delivered.state.blocks)
        assertEquals("block:m", delivered.state.focused)
    }
}
