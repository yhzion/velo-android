package io.github.yhzion.velo.ui

import androidx.compose.ui.geometry.Size
import io.github.yhzion.velo.core.FloatingLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The size a floating layer keeps while it is not the state's ([FloatSizes]), which pane carries the grip, and what is said of a size (#571). */
class FloatSizesTest {
    private val server = LayerBox(0.15f, 0.15f, 0.7f, 0.7f)
    private val its = Size(0.7f, 0.7f)

    @Test fun aLayerIsDrawnAtTheStatesSizeUntilAFingerHoldsIt() {
        val sizes = FloatSizes()
        assertEquals(its, sizes.of("layer:f", server))
        sizes.follow("layer:f", Size(0.5f, 0.4f))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
        // Another layer is as large as the state has it.
        assertEquals(its, sizes.of("layer:g", server))
        // The finger's size holds whatever the state does meanwhile.
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server.copy(w = 0.3f)))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
        sizes.forget("layer:f")
        assertEquals(its, sizes.of("layer:f", server))
    }

    @Test fun aSentSizeHoldsWhileTheStateHasTheBoxItLeft() {
        val sizes = FloatSizes()
        val sent = sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
        // The wait of an older size does not take a newer one away.
        val again = sizes.sent("layer:f", Size(0.35f, 0.85f), server)
        sizes.forget("layer:f", sent)
        assertEquals(Size(0.35f, 0.85f), sizes.of("layer:f", server))
        sizes.forget("layer:f", again)
        assertEquals(its, sizes.of("layer:f", server))
    }

    @Test fun aSentSizeIsOverOnceTheStateHasItsLayerAtAnotherBox() {
        fun drawn(box: LayerBox, layer: String = "layer:f") = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = layer))
        val sizes = FloatSizes()
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        // The state still has the box the size left: the size holds.
        sizes.seen(drawn(server))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
        // The state resized the layer, to what the core fitted or to what another client gave it: that is drawn.
        assertEquals(Size(0.6f, 0.3f), sizes.of("layer:f", server.copy(w = 0.6f, h = 0.3f)))
        // And when the box it left is the state's again, another client's doing, the size is not drawn again.
        sizes.seen(drawn(server.copy(w = 0.6f, h = 0.3f)))
        assertEquals(its, sizes.of("layer:f", server))
        // So for a layer that is drawn no more, and for one whose box is another layer's now.
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        sizes.seen(emptyList())
        assertEquals(its, sizes.of("layer:f", server))
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        sizes.seen(drawn(server, layer = "layer:g"))
        assertEquals(its, sizes.of("layer:f", server))
        // A layer of two panes is at its box in each of them.
        val box = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        val two = listOf(FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box), FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box))
        sizes.sent("layer:s", Size(0.6f, 0.7f), two[0].layerBox)
        sizes.seen(two)
        assertEquals(Size(0.6f, 0.7f), sizes.of("layer:s", two[1].layerBox))
        // A size a finger holds is the finger's, whatever the state draws.
        sizes.follow("layer:f", Size(0.5f, 0.4f))
        sizes.seen(emptyList())
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
    }

    @Test fun aSentSizeWaitsOnTheSizeAloneAndNotOnThePlace() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val sizes = FloatSizes()
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        // The state moved the layer as large as it was (this device's move, answered first): the size is still on its way.
        val moved = server.copy(x = 0.05f, y = 0.25f)
        sizes.seen(drawn(moved))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", moved))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server))
    }

    @Test fun anEarlierSizesAnswerIsOnTheWayToALaterOne() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val sizes = FloatSizes()
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        sizes.sent("layer:f", Size(0.6f, 0.5f), server)
        // The state shows the first, as the core tidied it: the second stays.
        val first = server.copy(w = 0.50004f, h = 0.39996f)
        sizes.seen(drawn(first))
        assertEquals(Size(0.6f, 0.5f), sizes.of("layer:f", first))
        // A size that is none of them ends the wait at once.
        val other = server.copy(w = 0.5f + 2 * FloatNear, h = 0.4f)
        assertEquals(Size(other.w, other.h), sizes.of("layer:f", other))
        sizes.seen(drawn(other))
        assertEquals(its, sizes.of("layer:f", server))
    }

    @Test fun aSizeIsAwaitedWhileTheStateHasNotShownIt() {
        val sizes = FloatSizes()
        assertFalse(sizes.awaited("layer:f", server))
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        assertTrue(sizes.awaited("layer:f", server))
        sizes.follow("layer:f", Size(0.7f, 0.7f))
        assertTrue(sizes.awaited("layer:f", server))
        assertFalse(sizes.awaited("layer:f", server.copy(w = 0.5f, h = 0.4f)))
        sizes.forget("layer:f")
        assertFalse(sizes.awaited("layer:f", server))
    }

    /** A size and the way back from it are both on their way: the state's size, sent twice, is the first of the two. */
    @Test fun aSizeSentTwiceCountsAsTheFirstOfTheTwoWhileTheStateHasIt() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val sizes = FloatSizes()
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        sizes.sent("layer:f", its, server)
        // A finger takes the grip and lets it go at the size the state has: the first size may still come, so this is a request.
        sizes.follow("layer:f", its)
        assertTrue(sizes.awaited("layer:f", server))
        sizes.sent("layer:f", its, server)
        // The state moves the layer as large as it is, another request's answer: it is still at the first of the two.
        sizes.seen(drawn(server.copy(x = 0.05f)))
        // The state passes the first size on its way back: the layer stays as large as it was let go.
        val first = server.copy(x = 0.05f, w = 0.5f, h = 0.4f)
        sizes.seen(drawn(first))
        assertEquals(its, sizes.of("layer:f", first))
        sizes.seen(drawn(server))
        assertEquals(its, sizes.of("layer:f", server))
    }

    /** Each side of a size is compared: a state that changed one alone has another size. */
    @Test fun aSentSizeIsOverWhenTheStateChangesOneSideAlone() {
        for (other in listOf(server.copy(w = 0.3f), server.copy(h = 0.3f))) {
            val sizes = FloatSizes()
            sizes.sent("layer:f", Size(0.5f, 0.4f), server)
            assertEquals(Size(other.w, other.h), sizes.of("layer:f", other))
        }
    }

    /** Another client resized the layer while a finger held it: what was sent before is not what the state passes any more. */
    @Test fun aSizeLetGoAfterAnotherClientsResizeWaitsThroughThatSizeAlone() {
        val sizes = FloatSizes()
        sizes.sent("layer:f", Size(0.5f, 0.4f), server)
        sizes.follow("layer:f", Size(0.6f, 0.5f))
        val theirs = server.copy(w = 0.3f, h = 0.3f)
        sizes.sent("layer:f", Size(0.6f, 0.5f), theirs)
        assertEquals(Size(0.6f, 0.5f), sizes.of("layer:f", theirs))
        // Back at the size the first one left, or at the first one: another client's doing again, and the state's is drawn.
        assertEquals(its, sizes.of("layer:f", server))
        assertEquals(Size(0.5f, 0.4f), sizes.of("layer:f", server.copy(w = 0.5f, h = 0.4f)))
    }

    @Test fun theGripIsOnTheLastPaneOfTheLayerThatHasThePaneThatTakesTheKeys() {
        val f = FloatingLayer("f", 0.15f, 0.15f, 0.7f, 0.7f, layer = "layer:f")
        val box = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        val x = FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box)
        val y = FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box)
        val floats = listOf(f, x, y)
        assertTrue(carriesGrip(floats, f, "f"))
        // Not while another pane takes the keys, a tiled one or one of another layer, or none does (a preview).
        assertFalse(carriesGrip(floats, f, "a"))
        assertFalse(carriesGrip(floats, f, "x"))
        assertFalse(carriesGrip(floats, f, null))
        // A layer with a split has one grip, on its last pane, whichever of its panes takes the keys.
        assertTrue(carriesGrip(floats, y, "x"))
        assertTrue(carriesGrip(floats, y, "y"))
        assertFalse(carriesGrip(floats, x, "x"))
        assertFalse(carriesGrip(floats, x, "y"))
        // A layer the server gave no id cannot be named to it.
        val nameless = f.copy(layer = "")
        assertFalse(carriesGrip(listOf(nameless), nameless, "f"))
    }

    @Test fun aPanesOwnBoxIsItsPlaceAndSize() {
        val half = FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = listOf(0.1f, 0.2f, 0.8f, 0.4f))
        assertEquals(LayerBox(0.5f, 0.2f, 0.4f, 0.4f), half.paneBox)
        assertEquals(LayerBox(0.1f, 0.2f, 0.8f, 0.4f), half.layerBox)
    }

    @Test fun aSizeIsSaidAsItsShareOfThePaneArea() {
        assertEquals("70% wide, 70% tall", floatSizeSaid(its))
        assertEquals("35% wide, 85% tall", floatSizeSaid(Size(0.35f, 0.85f)))
        assertEquals("33% wide, 100% tall", floatSizeSaid(Size(1f / 3f, 1f)))
    }
}
