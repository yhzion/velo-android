package io.github.yhzion.velo.ui

import androidx.compose.ui.geometry.Offset
import io.github.yhzion.velo.core.FloatingLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** The place a floating layer keeps while it is not the state's ([FloatMoves]), its box, and the names of the nine places (#567). */
class FloatMovesTest {
    private val server = LayerBox(0.15f, 0.15f, 0.7f, 0.7f)
    private val there = Offset(0.15f, 0.15f)

    @Test fun aLayerIsDrawnAtTheStatesPlaceUntilAFingerHoldsIt() {
        val moves = FloatMoves()
        assertEquals(there, moves.at("layer:f", server))
        moves.follow("layer:f", Offset(0.2f, 0.1f))
        assertEquals(Offset(0.2f, 0.1f), moves.at("layer:f", server))
        // Another layer is where the state has it.
        assertEquals(there, moves.at("layer:g", server))
        // The finger's place holds whatever the state does meanwhile.
        assertEquals(Offset(0.2f, 0.1f), moves.at("layer:f", server.copy(x = 0.5f)))
        moves.forget("layer:f")
        assertEquals(there, moves.at("layer:f", server))
    }

    @Test fun aSentPlaceHoldsWhileTheStateHasTheBoxItLeft() {
        val moves = FloatMoves()
        val sent = moves.sent("layer:f", Offset(0f, 0.3f), server)
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", server))
        // The state moved the layer, to where the core fitted it or where another client put it: that is drawn.
        val now = server.copy(x = 0f, y = 0.3f)
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", now))
        assertEquals(Offset(0.4f, 0.1f), moves.at("layer:f", server.copy(x = 0.4f, y = 0.1f)))
        // The wait of an older place does not take a newer one away.
        val again = moves.sent("layer:f", Offset(0.3f, 0f), server)
        moves.forget("layer:f", sent)
        assertEquals(Offset(0.3f, 0f), moves.at("layer:f", server))
        moves.forget("layer:f", again)
        assertEquals(there, moves.at("layer:f", server))
    }

    @Test fun aSentPlaceIsOverOnceTheStateHasItsLayerAtAnotherBox() {
        fun drawn(box: LayerBox, layer: String = "layer:f") = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = layer))
        val moves = FloatMoves()
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        // The state still has the box the place left: the place holds.
        moves.seen(drawn(server))
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", server))
        // The state moved the layer. When that box is the state's again, the place is not drawn again.
        moves.seen(drawn(server.copy(x = 0f, y = 0.3f)))
        assertEquals(there, moves.at("layer:f", server))
        // So for a layer that is drawn no more, and for one whose box is another layer's now.
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        moves.seen(emptyList())
        assertEquals(there, moves.at("layer:f", server))
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        moves.seen(drawn(server, layer = "layer:g"))
        assertEquals(there, moves.at("layer:f", server))
        // A layer of two panes is at its box in each of them.
        val box = listOf(0.1f, 0.2f, 0.8f, 0.4f)
        val two = listOf(FloatingLayer("x", 0.1f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box), FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = box))
        moves.sent("layer:s", Offset(0.2f, 0.5f), two[0].layerBox)
        moves.seen(two)
        assertEquals(Offset(0.2f, 0.5f), moves.at("layer:s", two[1].layerBox))
        // A place a finger holds is the finger's, whatever the state draws.
        moves.follow("layer:f", Offset(0.2f, 0.1f))
        moves.seen(emptyList())
        assertEquals(Offset(0.2f, 0.1f), moves.at("layer:f", server))
    }

    @Test fun aSentPlaceWaitsOnThePlaceAloneAndNotOnTheSize() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val moves = FloatMoves()
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        // The state resized the layer where it was (this device's resize, answered first): the place is still on its way.
        val resized = server.copy(w = 0.5f, h = 0.4f)
        moves.seen(drawn(resized))
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", resized))
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", server))
    }

    @Test fun anEarlierPlacesAnswerIsOnTheWayToALaterOne() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val moves = FloatMoves()
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        moves.sent("layer:f", Offset(0.3f, 0f), server)
        // The state shows the first, as the core tidied it: the second stays.
        val first = server.copy(x = 0.00004f, y = 0.29996f)
        moves.seen(drawn(first))
        assertEquals(Offset(0.3f, 0f), moves.at("layer:f", first))
        // The same through a finger: what was sent before it took the layer is still on its way when it lets go.
        moves.follow("layer:f", Offset(0.2f, 0.2f))
        moves.follow("layer:f", Offset(0.1f, 0.1f))
        moves.sent("layer:f", Offset(0.1f, 0.1f), first)
        val second = server.copy(x = 0.3f, y = 0f)
        moves.seen(drawn(second))
        assertEquals(Offset(0.1f, 0.1f), moves.at("layer:f", second))
        // What the state had before the first of them is passed: back there is another client's doing, and the state's place is drawn.
        assertEquals(there, moves.at("layer:f", server))
        // And a place that is none of them ends the wait at once.
        moves.sent("layer:f", Offset(0.1f, 0.1f), server)
        val other = server.copy(x = 0.15f + 2 * FloatNear)
        assertEquals(Offset(other.x, other.y), moves.at("layer:f", other))
        moves.seen(drawn(other))
        assertEquals(there, moves.at("layer:f", server))
    }

    @Test fun aPlaceIsAwaitedWhileTheStateHasNotShownItOrOneSentAfterIt() {
        val moves = FloatMoves()
        assertEquals(false, moves.awaited("layer:f", server))
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        assertEquals(true, moves.awaited("layer:f", server))
        // Another layer's is its own.
        assertEquals(false, moves.awaited("layer:g", server))
        // A finger takes the layer: the place sent is still on its way.
        moves.follow("layer:f", Offset(0.2f, 0.2f))
        assertEquals(true, moves.awaited("layer:f", server))
        // The state shows it, or something that is none of this device's: nothing is on its way.
        assertEquals(false, moves.awaited("layer:f", server.copy(x = 0f, y = 0.3f)))
        assertEquals(false, moves.awaited("layer:f", server.copy(x = 0.6f, y = 0.6f)))
        // A finger alone awaits nothing, nor does a layer that was forgotten.
        moves.forget("layer:f")
        moves.follow("layer:f", Offset(0.2f, 0.2f))
        assertEquals(false, moves.awaited("layer:f", server))
    }

    /** A place and the way back from it are both on their way: the state's place, sent twice, is the first of the two. */
    @Test fun aPlaceSentTwiceCountsAsTheFirstOfTheTwoWhileTheStateHasIt() {
        fun drawn(box: LayerBox) = listOf(FloatingLayer("f", box.x, box.y, box.w, box.h, layer = "layer:f"))
        val moves = FloatMoves()
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        moves.sent("layer:f", there, server)
        // A finger takes the layer and lets it go where the state has it: the first place may still come, so this is a request.
        moves.follow("layer:f", there)
        assertEquals(true, moves.awaited("layer:f", server))
        moves.sent("layer:f", there, server)
        // The state resizes the layer where it is, another request's answer: it is still at the first of the two.
        moves.seen(drawn(server.copy(w = 0.5f)))
        // The state passes the first place on its way back: the layer stays where it was let go.
        val first = server.copy(x = 0f, y = 0.3f, w = 0.5f)
        moves.seen(drawn(first))
        assertEquals(there, moves.at("layer:f", first))
        moves.seen(drawn(server))
        assertEquals(there, moves.at("layer:f", server))
    }

    /** Each axis of a place is compared: a state that moved the layer along one alone is another place. */
    @Test fun aSentPlaceIsOverWhenTheStateMovesTheLayerAlongOneAxisAlone() {
        for (other in listOf(server.copy(x = 0.4f), server.copy(y = 0.4f))) {
            val moves = FloatMoves()
            moves.sent("layer:f", Offset(0f, 0.3f), server)
            assertEquals(Offset(other.x, other.y), moves.at("layer:f", other))
        }
    }

    /** Another client moved the layer while a finger held it: what was sent before is not what the state passes any more. */
    @Test fun aPlaceLetGoAfterAnotherClientsMoveWaitsThroughThatPlaceAlone() {
        val moves = FloatMoves()
        moves.sent("layer:f", Offset(0f, 0.3f), server)
        moves.follow("layer:f", Offset(0.3f, 0f))
        val theirs = server.copy(x = 0.2f, y = 0.2f)
        moves.sent("layer:f", Offset(0.3f, 0f), theirs)
        assertEquals(Offset(0.3f, 0f), moves.at("layer:f", theirs))
        // Back at the place the first one left, or at the first one: another client's doing again, and the state's is drawn.
        assertEquals(there, moves.at("layer:f", server))
        assertEquals(Offset(0f, 0.3f), moves.at("layer:f", server.copy(x = 0f, y = 0.3f)))
    }

    @Test fun twoPlacesAreOneAsTheCoresRulesHaveIt() {
        val zig = listOf("../native/src/rex/FloatMove.zig", "native/src/rex/FloatMove.zig").map(::File).first { it.isFile }.readText()
        val near = Regex("""pub const near: f64 = ([0-9.e-]+);""").find(zig)!!.groupValues[1].toFloat()
        assertEquals(near, FloatNear)
    }

    @Test fun aLayersBoxIsItsOwnOrThePanesForALayerOfOnePane() {
        assertEquals(server, FloatingLayer("f", 0.15f, 0.15f, 0.7f, 0.7f, layer = "layer:f").layerBox)
        val half = FloatingLayer("y", 0.5f, 0.2f, 0.4f, 0.4f, layer = "layer:s", box = listOf(0.1f, 0.2f, 0.8f, 0.4f))
        assertEquals(LayerBox(0.1f, 0.2f, 0.8f, 0.4f), half.layerBox)
        // A box that is not four numbers is none.
        assertEquals(LayerBox(0.5f, 0.2f, 0.4f, 0.4f), half.copy(box = listOf(0.1f)).layerBox)
    }

    @Test fun eachOfTheNinePlacesHasAName() {
        val names = (0..2).map { row -> (0..2).map { column -> floatPlaceSaid(column, row) } }
        assertEquals(listOf(
            listOf("Top left", "Top", "Top right"),
            listOf("Left", "Middle", "Right"),
            listOf("Bottom left", "Bottom", "Bottom right"),
        ), names)
        assertNull(floatPlaceSaid(null, 1))
        assertNull(floatPlaceSaid(1, null))
        assertNull(floatPlaceSaid(3, 1))
    }
}
