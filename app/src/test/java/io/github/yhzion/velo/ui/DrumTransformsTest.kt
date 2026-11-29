package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * #361: a drum card's transform is made once for the numbers it was asked at ([DrumTransforms]), and the card's layer, its
 * drawing and its name, which ask in different passes of a frame, share it.
 */
class DrumTransformsTest {
    /** About the Fold8's unfolded pane area, as [OverviewDrumTest] has it. */
    private val drum = drumSpec(2228f, 1593f, labelMin = 270f, labelMax = 562f, labelGap = 50f, margin = 158f, eye = 2925f)
    private val stage = Stage(width = 2228f, height = 1593f, cardGap = 54f, pageGap = 22.5f, labelRoom = 0f, drum = drum)
    private val drums = DrumTransforms(stage, drum)

    @Test
    fun aCardHasTheTransformAndThePlaceTabTransformGivesForItsNumbers() {
        for (anchor in listOf(0, 7, 29)) for (progress in listOf(0f, 0.5f, 1f)) for (scroll in listOf(0f, 0.3f, 2.7f, 28.4f)) {
            for (index in 0 until 30) {
                val at = "index $index anchor $anchor progress $progress scroll $scroll"
                assertEquals(at, tabTransform(index, anchor, progress, scroll, stage), drums.at(index, anchor, progress, scroll))
                assertEquals(at, cardBox(index, anchor, progress, scroll, stage), drums.box(index, anchor, progress, scroll))
            }
        }
    }

    @Test
    fun askingAgainForTheSameNumbersTakesWhatWasMade() {
        // A frame: the card's name is laid out, then its layer and its drawing ask for the card at the same numbers.
        val made = drums.at(4, 3, 1f, 0.7f)
        assertSame(made, drums.at(4, 3, 1f, 0.7f))
        assertSame(made, drums.at(4, 3, 1f, 0.7f))
    }

    @Test
    fun otherNumbersAreMadeAnewNotAnEarlierFrames() {
        drums.at(4, 3, 1f, 0.7f)
        // The wheel turned: the next frame's name, layer and drawing read the new scroll, and share what it makes.
        val turned = drums.at(4, 3, 1f, 0.8f)
        assertEquals(tabTransform(4, 3, 1f, 0.8f, stage), turned)
        assertSame(turned, drums.at(4, 3, 1f, 0.8f))
        // Another place is other numbers too, and so is the overview still opening: its name asks at progress 1 then.
        assertEquals(tabTransform(4, 5, 1f, 0.8f, stage), drums.at(4, 5, 1f, 0.8f))
        assertEquals(tabTransform(4, 3, 0.5f, 0.8f, stage), drums.at(4, 3, 0.5f, 0.8f))
        assertEquals(tabTransform(4, 3, 1f, 0.8f, stage), drums.at(4, 3, 1f, 0.8f))
    }

    @Test
    fun noCardTakesAnotherCardsTransform() {
        // More cards than the stage keeps at once, over two frames: a card whose place another took is made anew.
        for (scroll in listOf(0.7f, 0.9f)) for (index in 0 until 150) drums.at(index, 3, 1f, scroll)
        for (index in 0 until 150) assertEquals(tabTransform(index, 3, 1f, 0.9f, stage), drums.at(index, 3, 1f, 0.9f))
    }
}
