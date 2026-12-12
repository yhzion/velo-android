package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.core.Remote
import androidx.compose.ui.test.onChildAt
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.NavigationRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The settings' shell (#918): one page kept as the screen folds and unfolds, the six categories in both layouts (G2,
 * G3, G4), links that come while the settings are open, a license that is gone, and search results that go to their row.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
class SettingsShellTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val lab = Remote("r1", "Lab", "ssh://me@lab.example")
    private lateinit var session: SettingsSession
    private var width by mutableStateOf(FoldedWidth)
    private var start by mutableStateOf(SettingsRoute())
    private var generation by mutableIntStateOf(0)
    private var made = 0
    private var gone = 0

    /** The fake's settings, with details for a saved remote that remember taps and count how often they were made. */
    private fun probing(fake: FakeSettingsHost) = object : SettingsHost by fake {
        @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
            var taps by remember { mutableIntStateOf(0) }
            DisposableEffect(Unit) {
                made++
                onDispose { gone++ }
            }
            Text("taps $taps", Modifier.testTag("probe").clickable { taps++ })
            NavigationRow("Advanced", {}, tag = "remote-details-advanced")
        }
    }

    private fun show(at: Int, route: SettingsRoute) {
        width = at
        start = route
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context).apply { saved = listOf(lab) } }
            val host = remember { probing(fake) }
            session = rememberSettingsSession(start, generation)
            SettingsShellFrame(host, fake, width, session, start = start, generation = generation)
        }
        compose.waitForIdle()
    }

    private fun title() = compose.onNodeWithTag("settings-page-title")
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().let {
        Rect(it.left.value, it.top.value, it.right.value, it.bottom.value)
    }
    private fun pageScroll() = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag("appearance-content")),
    )
    private fun scrolled() = pageScroll().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun foldingAndUnfoldingKeepsTheOpenPageWhatItRemembersAndTheSearch() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "r1"))
        title().assertTextEquals("Lab")
        repeat(3) { compose.onNodeWithTag("probe").performClick() }
        compose.onNodeWithTag("probe").assertTextEquals("taps 3")

        width = UnfoldedWidth
        compose.waitForIdle()
        compose.onNodeWithTag("settings-sheet").assertExists()
        compose.onNodeWithTag("settings-back").assertTextContains("Remotes")
        compose.onNodeWithTag("probe").assertTextEquals("taps 3")
        compose.searchInput().performTextInput("proxy")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-hit-proxy@r1").assertIsDisplayed()

        width = FoldedWidth
        compose.waitForIdle()
        compose.onNodeWithTag("settings-sheet").assertDoesNotExist()
        title().assertTextEquals("Lab")
        compose.onNodeWithTag("probe").assertTextEquals("taps 3")
        assertEquals("made once, never disposed", 1 to 0, made to gone)

        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        title().assertTextEquals("Settings")
        compose.onNodeWithTag("settings-search-hit-proxy@r1").assertIsDisplayed()
    }

    @Test fun foldingKeepsWhereThePageIsScrolledAndThePageItShowed() {
        show(UnfoldedWidth, SettingsRoute())
        pageScroll().performScrollToNode(hasTestTag("appearance-cursor-smooth-row"))
        compose.waitForIdle()
        val unfolded = scrolled()
        assertTrue(unfolded > 0f)

        width = FoldedWidth
        compose.waitForIdle()
        // Unfolded, Appearance was shown though none was chosen: folded, it goes on being shown, where it was.
        title().assertTextEquals("Appearance")
        assertEquals(unfolded, scrolled(), 1f)
        width = UnfoldedWidth
        compose.waitForIdle()
        assertEquals(unfolded, scrolled(), 1f)
    }

    @Test fun aLinkThatComesWhileTheSettingsAreOpenGoesToItsPageAndTheSameLinkAgainToo() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Appearance))
        start = rexSettingsRoute(RexLink.Settings(listOf("keyboard", "key-bar")))
        generation = 1
        compose.waitForIdle()
        title().assertTextEquals("Key bar")
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        title().assertTextEquals("Keyboard")

        generation = 2
        compose.waitForIdle()
        title().assertTextEquals("Key bar")
    }

    @Test fun aLicenseNoLongerListedFallsBackToTheListUnderItsOwnName() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.About, SettingsLevel.License, license = "gone"))
        title().assertTextEquals("Open source licenses")
        compose.onNodeWithTag("settings-back").performClick()
        compose.waitForIdle()
        title().assertTextEquals("About")
    }

    @Test fun aSavedRemoteThatIsGoneFallsBackToTheRemotes() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "nobody"))
        title().assertTextEquals("Remotes")
        compose.onNodeWithTag("probe").assertDoesNotExist()
    }

    @Test fun theFoldedCategoriesAreSixSeparateCardsUnderTheSearch() {
        show(FoldedWidth, SettingsRoute())
        val ids = SettingsCategory.entries.map { it.id }
        assertEquals(listOf("appearance", "workspace", "keyboard", "notifications", "remotes", "about"), ids)
        val cards = ids.map { bounds("settings-nav-$it") }
        assertTrue(bounds("settings-search").bottom <= cards.first().top)
        for ((upper, lower) in cards.zipWithNext()) assertEquals(8f, lower.top - upper.bottom, 0.5f)
        compose.onNodeWithTag("settings-nav-workspace-summary", useUnmergedTree = true).assertTextEquals("Overview, rail, closing tabs, screen on")
    }

    @Test fun theUnfoldedSidebarKeepsItsWidthOneLineRowsTheSearchOnTopAndTheBreadcrumb() {
        show(UnfoldedWidth, SettingsRoute())
        val column = bounds("settings-nav-column")
        assertEquals(236f, column.width, 1.01f)
        val rows = SettingsCategory.entries.map { bounds("settings-nav-${it.id}") }
        val heights = rows.map { it.height }
        assertTrue("one line each: $heights", heights.max() - heights.min() < 0.5f)
        compose.onNodeWithTag("settings-nav-appearance-summary", useUnmergedTree = true).assertDoesNotExist()
        val search = bounds("settings-search")
        assertTrue(search.left >= column.left && search.right <= column.right && search.bottom <= rows.first().top)

        compose.onNodeWithTag("appearance-font-row").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings-back").assertTextContains("Appearance")
        assertTrue(bounds("settings-back").bottom <= bounds("settings-page-title").top)
    }

    @Test fun theOpenCategoryBesideItsPageHasTheAccentBarAtItsStart() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Workspace))
        fun barPixel(id: String): Color {
            val image = compose.onNodeWithTag("settings-nav-$id").captureToImage().toPixelMap()
            val density = image.width / bounds("settings-nav-$id").width
            return image[((SelectedBarInset + SelectedBarWidth / 2).value * density).toInt(), image.height / 2]
        }
        assertEquals(Color(0xFF63A2F6), barPixel("workspace"))
        assertNotEquals(Color(0xFF63A2F6), barPixel("appearance"))
    }

    /** Searches [word] on the folded categories, picks the first find, and proves its row was brought into view and marked. */
    private fun jump(word: String, page: String, row: String) {
        compose.runOnIdle {
            session.toCategories()
            session.query = ""
        }
        compose.searchInput().performTextInput(word)
        compose.waitForIdle()
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("settings-search-results")))[0].performClick()
        // Before the row's mark has faded: the page is open and the setting is still being shown.
        title().assertTextEquals(page)
        assertEquals(word, row.removeSuffix("-row"), session.shown.tag)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.onNodeWithTag(row, useUnmergedTree = true).assertIsDisplayed()
        // Only the row's own showing disarms the setting: it was drawn, brought into view and marked.
        assertNull(word, session.shown.tag)
        compose.mainClock.autoAdvance = true
    }

    @Test fun eachSearchResultGoesToItsPageAndShowsItsRow() {
        show(FoldedWidth, SettingsRoute())
        jump("undo", "Workspace", "appearance-undo-close-row")
        jump("joystick", "Key bar", "keyboard-joystick-delay-row")
        jump("clipboard", "Remotes", "remotes-program-copy-row")
        jump("cursor", "Cursor", "appearance-cursor-style-row")
        jump("proxy", "Lab", "remote-details-advanced-row")
        // The same setting found again is shown again.
        jump("undo", "Workspace", "appearance-undo-close-row")
    }
}
