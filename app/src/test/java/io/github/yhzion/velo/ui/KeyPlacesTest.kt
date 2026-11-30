package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a key stands across the key bar that shows, for the side its sound comes from (#385): [keyPlace], [KeyPlaces]. */
class KeyPlacesTest {
    @Test fun aKeysPlaceIsItsCentreAcrossTheBar() {
        assertEquals(0.5f, keyPlace(centre = 540f, scrolled = 0, width = 1080, rtl = false), 1e-6f)
        assertEquals(0.05f, keyPlace(centre = 54f, scrolled = 0, width = 1080, rtl = false), 1e-6f)
        assertEquals(0.95f, keyPlace(centre = 1026f, scrolled = 0, width = 1080, rtl = false), 1e-6f)
    }

    @Test fun aScrolledBarCountsFromWhatItShows() {
        // The row is wider than the bar and scrolled 400 px: the key at 940 px of the row is in the middle of the bar.
        assertEquals(0.5f, keyPlace(centre = 940f, scrolled = 400, width = 1080, rtl = false), 1e-6f)
        // A key scrolled out of sight is at the edge it left by.
        assertEquals(0f, keyPlace(centre = 100f, scrolled = 400, width = 1080, rtl = false), 1e-6f)
        assertEquals(1f, keyPlace(centre = 2000f, scrolled = 400, width = 1080, rtl = false), 1e-6f)
    }

    @Test fun aRowThatRunsRightToLeftIsMirrored() {
        // The first key of the row stands at the right.
        assertEquals(0.95f, keyPlace(centre = 54f, scrolled = 0, width = 1080, rtl = true), 1e-6f)
        assertEquals(0.5f, keyPlace(centre = 540f, scrolled = 0, width = 1080, rtl = true), 1e-6f)
        // Scrolled 400 px towards its end, the key at 940 px of the row is in the middle, and one further on is to its left.
        assertEquals(0.5f, keyPlace(centre = 940f, scrolled = 400, width = 1080, rtl = true), 1e-6f)
        assertEquals(0.25f, keyPlace(centre = 1210f, scrolled = 400, width = 1080, rtl = true), 1e-6f)
    }

    @Test fun withNothingKnownAKeyIsInTheMiddle() {
        assertEquals(0.5f, keyPlace(centre = null, scrolled = 0, width = 1080, rtl = false), 0f)
        assertEquals(0.5f, keyPlace(centre = 100f, scrolled = 0, width = 0, rtl = false), 0f)
        assertEquals(0.5f, keyPlace(centre = 100f, scrolled = 0, width = -5, rtl = true), 0f)
    }

    @Test fun theBarsKeysAreAskedAsTheBarStandsNow() {
        val places = KeyPlaces()
        // Before any bar was laid out: the middle.
        assertEquals(0.5f, places.of("Tab"), 0f)

        var scrolled = 0
        places.laid(mapOf("Esc" to 100f, "Tab" to 500f), width = 1000, rtl = false) { scrolled }
        assertEquals(0.1f, places.of("Esc"), 1e-6f)
        assertEquals(0.5f, places.of("Tab"), 1e-6f)
        // A key the bar does not show.
        assertEquals(0.5f, places.of("F13"), 0f)
        // The scroll is read as the key is asked for, not as the bar was laid out.
        scrolled = 200
        assertEquals(0.3f, places.of("Tab"), 1e-6f)

        // Laid out again (a rotation, another layout): the old places are gone.
        places.laid(mapOf("Tab" to 250f), width = 500, rtl = true) { 0 }
        assertEquals(0.5f, places.of("Tab"), 1e-6f)
        assertEquals(0.5f, places.of("Esc"), 0f)
    }
}
