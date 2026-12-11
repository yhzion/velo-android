package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.updates.ChangeKind
import io.github.yhzion.velo.updates.ChangeSection
import io.github.yhzion.velo.updates.ReleaseChanges
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Updates › What's new (#892): a long list is drawn as [WHATS_NEW_COLLAPSED_ITEMS] items with a control that
 * reveals the rest in place, so the card's Download update button is not pushed below a whole changelog; a list
 * that fits is drawn whole, with no control.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class WhatsNewCollapseTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** [sizes] items per release, in the feed's order (the first is the newest); each release gets a heading when there are several. */
    private fun changes(vararg sizes: Int): List<ReleaseChanges> = sizes.mapIndexed { release, size ->
        ReleaseChanges(
            if (sizes.size > 1) "${2 + release}.0.0" else null,
            listOf(ChangeSection(ChangeKind.Added, (1..size).map { "item ${release + 1}.$it" })),
        )
    }

    private fun draw(changes: List<ReleaseChanges>) {
        compose.setContent { VeloTheme { WhatsNew(changes) } }
    }

    @Test fun aLongListShowsFourItemsAndAControlThatRevealsTheRest() {
        draw(changes(5, 4))
        compose.onNodeWithTag("whats-new-item-4").assertExists()
        compose.onNodeWithTag("whats-new-item-5").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-all").assertExists()
        compose.onNodeWithText("Show all 9 changes").assertExists()
        compose.onNodeWithTag("whats-new-skipped-note").assertDoesNotExist()
        // The second release's heading is not drawn while none of its items are.
        compose.onNodeWithText("3.0.0").assertDoesNotExist()

        compose.onNodeWithTag("whats-new-show-all").performClick()
        compose.onNodeWithTag("whats-new-item-9").assertExists()
        compose.onNodeWithTag("whats-new-show-all").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-less").assertExists()
        compose.onNodeWithText("Show less").assertExists()
        compose.onNodeWithText("3.0.0").assertExists()
        compose.onNodeWithTag("whats-new-skipped-note").assertExists()

        compose.onNodeWithTag("whats-new-show-less").performClick()
        compose.onNodeWithTag("whats-new-item-5").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-all").assertExists()
    }

    @Test fun aPreviewThatRunsOutInALaterReleaseKeepsNoEmptyHeadings() {
        val feed = listOf(
            ReleaseChanges("2.4", listOf(ChangeSection(ChangeKind.Added, listOf("a".repeat(100), "b".repeat(100), "c".repeat(100))))),
            ReleaseChanges("2.3", listOf(ChangeSection(ChangeKind.Added, listOf("d".repeat(500))))),
            ReleaseChanges("2.2", listOf(ChangeSection(ChangeKind.Fixed, listOf("e")))),
        )
        assertEquals(9, changes(5, 4).sumOf { r -> r.sections.sumOf { it.items.size } })
        assertEquals(4, WHATS_NEW_COLLAPSED_ITEMS)
        assertEquals(4, previewReleases(changes(5, 4)).sumOf { it.sections.sumOf { s -> s.items.size } })
        assertEquals(4, previewReleases(changes(2, 2)).sumOf { it.sections.sumOf { s -> s.items.size } })
        val plan = previewReleases(feed)
        assertEquals(listOf("2.4"), plan.map { it.heading })
        assertEquals(3, plan.sumOf { release -> release.sections.sumOf { it.items.size } })
    }

    @Test fun fourLongItemsGetAPreviewAndAControl() {
        val long = "A change that fills a line or more on a narrow phone, long enough that four of these would push the button off the screen."
        draw(listOf(ReleaseChanges(null, listOf(ChangeSection(ChangeKind.Added, (1..4).map { "$long $it" })))))
        compose.onNodeWithTag("whats-new-item-1").assertExists()
        compose.onNodeWithTag("whats-new-item-4").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-all").assertExists()
        compose.onNodeWithText("Show all 4 changes").assertExists()
        compose.onNodeWithTag("whats-new-show-all").performClick()
        compose.onNodeWithTag("whats-new-item-4").assertExists()
        compose.onNodeWithText("$long 4").assertExists()
    }

    @Test fun aSectionWhoseItemsAreAllHiddenDrawsNoTitle() {
        draw(listOf(ReleaseChanges(null, listOf(
            ChangeSection(ChangeKind.Added, listOf("one", "two", "three", "four")),
            ChangeSection(ChangeKind.Fixed, listOf("five", "six")),
        ))))
        compose.onNodeWithTag("whats-new-section-new").assertExists()
        compose.onNodeWithTag("whats-new-section-fixed").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-all").performClick()
        compose.onNodeWithTag("whats-new-section-fixed").assertExists()
    }

    @Test fun aListThatFitsIsDrawnWholeWithoutAControl() {
        draw(changes(2, 2))
        compose.onNodeWithTag("whats-new-item-4").assertExists()
        compose.onNodeWithTag("whats-new-show-all").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-show-less").assertDoesNotExist()
        compose.onNodeWithTag("whats-new-skipped-note").assertExists()
    }
}
