package io.github.yhzion.velo.ui

import androidx.compose.ui.geometry.Offset
import io.github.yhzion.velo.core.FloatingLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
