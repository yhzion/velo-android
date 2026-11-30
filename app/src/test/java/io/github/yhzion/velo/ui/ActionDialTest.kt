package io.github.yhzion.velo.ui

import org.junit.Assert.*
import org.junit.Test

class ActionDialTest {
    @Test fun duplicatesHaveStableIdsWithoutDisplacingOtherRoles() {
        val keys = listOf("Dial.Next.1", "Esc", "Dial.Next.3", "Dial.Scroll.1")
        assertEquals(listOf("Dial.Next.2","Dial.Scroll.2","Dial.Tabs.1","Dial.Sessions.1"), DialRole.additions(keys))
        assertNull(DialRole.of("Dial.Next.0"))
        assertNull(DialRole.of("Dial.Next.1.extra"))
        assertEquals("Next action dial 3", spokenKeyName("Dial.Next.3"))
    }

    @Test fun revealOnlyTheClippedDialWhenNoCompleteEquivalentIsVisible() {
        val widths = listOf(50, 50, 50)
        assertEquals(20, dialInitialReveal(listOf("Esc", "Up", "Dial.Next.1"), widths, 130))
        assertEquals(0, dialInitialReveal(listOf("Dial.Next.2", "Up", "Dial.Next.1"), widths, 130))
        assertEquals(0, dialInitialReveal(listOf("Esc", "Up", "Dial.Next.1"), widths, 95))
    }

    @Test fun batchedMovesCrossFiveDetentsWithoutFiveDelayedFeedbackEvents() {
        val arc = DialRotation()
        assertEquals(0, arc.sample(null))
        val net = listOf(-165f, -88f, -10f).sumOf(arc::sample)
        assertEquals(5, net)
        assertEquals(0, arc.sample(-10f))
        assertEquals(-1, arc.sample(-48f))
        assertEquals(0, arc.sample(null))
        assertEquals(0, arc.sample(147f))
    }

    @Test fun turningThroughTheAngleBoundaryPreservesDirection() {
        assertEquals(20f, dialAngle(170f, -170f), 0f)
        assertEquals(-20f, dialAngle(-170f, 170f), 0f)
        assertEquals(0f, dialAngle(-90f, -90f), 0f)
    }
}
