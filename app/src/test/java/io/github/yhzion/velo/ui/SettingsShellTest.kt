package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import io.github.yhzion.velo.TerminalFont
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

    private fun show(at: Int, route: SettingsRoute, remotes: List<Remote> = listOf(lab), fontList: List<TerminalFont>? = null, scale: Float = 1f) {
        width = at
        start = route
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context).apply { saved = remotes; fontList?.let { fonts = it } } }
            val host = remember { probing(fake) }
            session = rememberSettingsSession(start, generation)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                SettingsShellFrame(host, fake, width, session, start = start, generation = generation)
            }
        }
        compose.waitForIdle()
    }

    /** The text field of a dialog's part named [prefix] (`<prefix>-field`). */
    private fun field(prefix: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("$prefix-field")))

    /** The scroll of the open page that holds the row [tag]. */
    private fun scrollOf(tag: String) = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag(tag)),
    )

    /** The colour at the top of the node [tag], three quarters across: its backdrop, which a row's mark fills. */
    private fun backdrop(tag: String): Color {
        val image = compose.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        return image[image.width * 3 / 4, 2]
    }

    private fun title() = compose.onNodeWithTag("settings-page-title")
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().let {
        Rect(it.left.value, it.top.value, it.right.value, it.bottom.value)
    }
    private fun pageScroll() = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag(if (session.level == SettingsLevel.Highlight) "appearance-highlight-swatches" else "appearance-content")),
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
        // At ordinary text size the entire page now fits without scrolling.
        show(UnfoldedWidth, SettingsRoute(), scale = 2f)
        pageScroll().performScrollToNode(hasTestTag("appearance-cursor-row"))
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
    private fun jump(word: String, page: String, row: String, setting: String = row.removeSuffix("-row")) {
        compose.runOnIdle {
            session.toCategories()
            session.query = ""
        }
        compose.searchInput().performTextInput(word)
        compose.waitForIdle()
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("settings-search-results")))[0].performClick()
        // Before the row's mark has faded: the page is open and the setting is still being shown.
        title().assertTextEquals(page)
        assertEquals(word, setting, session.shown.tag)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.onNodeWithTag(row, useUnmergedTree = true).assertIsDisplayed()
        // Only the row's own showing disarms the setting: it was drawn, brought into view and marked.
        assertNull(word, session.shown.tag)
        compose.mainClock.autoAdvance = true
    }

    @Test fun eachSearchResultGoesToItsPageAndShowsItsRow() {
        show(FoldedWidth, SettingsRoute())
        jump("undo", "Workspace", "workspace-undo-close-row")
        jump("joystick", "Key bar", "keyboard-joystick-delay-row")
        jump("clipboard", "Remotes", "remotes-program-copy-row")
        jump("cursor", "Cursor", "appearance-cursor-style-row")
        jump("proxy", "Lab", "remote-details-advanced-row")
        jump("send logs", "Tailscale", "tailscale-send-logs-row")
        // Before the node logs in, the control server is a field under Advanced: that row stands for it.
        jump("headscale", "Tailscale", "tailscale-advanced-row", setting = CONTROL_SERVER)
        // The same setting found again is shown again.
        jump("undo", "Workspace", "workspace-undo-close-row")
    }

    @Test fun aRemotesSettingWithNoSshRemoteGoesToAddRemoteBelowALongList() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes), remotes = (1..30).map { Remote("w$it", "Web $it", "https://web$it.example") })
        // The list is long enough that Add Remote is below what the page shows from its top.
        compose.onNodeWithTag("remotes-add-remote-row", useUnmergedTree = true).assertIsNotDisplayed()
        jump("proxy", "Remotes", "remotes-add-remote-row", setting = "remotes-add-remote-row")
    }

    @Test fun aCopyCommandFoundMarksItsOwnRowAndAboutOpenedAtItsTopMarksNone() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.About))
        val plain = backdrop("about-source-row")
        assertEquals(plain, backdrop("about-copy-version"))
        assertEquals(plain, backdrop("about-copy-debug"))

        compose.runOnIdle { session.toCategories() }
        compose.searchInput().performTextInput("copy debug")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-hit-copy-debug-info").performClick()
        title().assertTextEquals("About")
        // While the mark is full: the debug row has it, the version row not.
        assertNotEquals(plain, backdrop("about-copy-debug"))
        assertEquals(plain, backdrop("about-copy-version"))
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        assertEquals(plain, backdrop("about-copy-debug"))
        compose.mainClock.autoAdvance = true
    }

    @Test fun theSameFindPickedAgainWhileItsRowIsStillMarkedBringsItBackIntoView() {
        show(UnfoldedWidth, SettingsRoute())
        compose.searchInput().performTextInput("joystick")
        compose.waitForIdle()
        val row = compose.onNodeWithTag("keyboard-joystick-delay-row", useUnmergedTree = true)
        compose.onNodeWithTag("settings-search-hit-joystick").performClick()
        title().assertTextEquals("Key bar")
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(1_500)
        compose.mainClock.autoAdvance = true
        // Scrolled away by hand while the row is still marked.
        scrollOf("keyboard-joystick-delay-row").performScrollToNode(hasTestTag("keyboard-layout-row"))
        row.assertIsNotDisplayed()
        val first = session.shown

        compose.onNodeWithTag("settings-search-hit-joystick").performClick()
        assertTrue("a new ask", first !== session.shown)
        compose.mainClock.autoAdvance = false
        // Past the moment the first ask would have ended: the second is still showing the row, in view again.
        compose.mainClock.advanceTimeBy(1_700)
        row.assertIsDisplayed()
        assertEquals("keyboard-joystick-delay", session.shown.tag)
        compose.mainClock.advanceTimeBy(2_000)
        assertNull(session.shown.tag)
        compose.mainClock.autoAdvance = true
    }

    @Test fun aPageFoundBySearchOpensAtItsTopWhileMovingByHandKeepsWhereItWas() {
        show(UnfoldedWidth, SettingsRoute(), scale = 2f)
        compose.searchInput().performTextInput("highlight")
        compose.waitForIdle()
        val hit = compose.onNodeWithTag("settings-search-hit-highlight-color")
        hit.performClick()
        title().assertTextEquals("Highlight color")
        compose.onNodeWithTag("appearance-highlight-custom").performClick()
        pageScroll().performScrollToNode(hasTestTag("highlight-hex-field"))
        compose.waitForIdle()
        val down = scrolled()
        assertTrue(down > 0f)

        compose.runOnIdle { session.select(SettingsCategory.Keyboard) }
        compose.runOnIdle { session.openLevel(SettingsLevel.Highlight) }
        compose.waitForIdle()
        assertEquals("opened by hand: where it was", down, scrolled(), 1f)
        hit.performClick()
        compose.waitForIdle()
        assertEquals("found again while open: its top", 0f, scrolled(), 0.5f)

        pageScroll().performScrollToNode(hasTestTag("highlight-hex-field"))
        compose.runOnIdle { session.select(SettingsCategory.Keyboard) }
        hit.performClick()
        compose.waitForIdle()
        assertEquals("found from another page: its top", 0f, scrolled(), 0.5f)
    }

    @Test fun theFontPageFoundBySearchOpensAtTheTopOfItsList() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font))
        val list = compose.onNodeWithTag("font-picker-content")
        fun scrolledList() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        repeat(3) { list.performTouchInput { swipeUp() } }
        compose.waitForIdle()
        assertTrue("the list scrolls", scrolledList() > 0f)
        compose.searchInput().performTextInput("font")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-hit-font").performClick()
        compose.waitForIdle()
        assertEquals(0f, scrolledList(), 0.5f)
    }

    @Test fun textStyleFoundWhileTheFontListIsScrolledPastItsMenuBringsTheMenuBackAndMarksIt() {
        // Enough fonts that the list scrolls its first item, which holds the menu, out of what it composes.
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Appearance, SettingsLevel.Font),
            fontList = TerminalFont.bundled + (1..40).map { TerminalFont("test-mono-$it", "Test Mono $it", true) })
        val list = compose.onNodeWithTag("font-picker-content")
        repeat(8) { list.performTouchInput { swipeUp() } }
        compose.waitForIdle()
        // The list's first item, which holds the menu, is no longer composed.
        compose.onNodeWithTag("font-slot-menu").assertDoesNotExist()
        compose.searchInput().performTextInput("text style")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-hit-text-style").performClick()
        compose.waitForIdle()
        assertEquals("font-slot", session.shown.tag)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_500)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("font-slot-menu").assertIsDisplayed()
        // Only the menu's own showing disarms the ask: it was drawn, brought into view and marked.
        assertNull(session.shown.tag)
    }

    @Test fun aSavedRemoteFoundAgainWhileItIsOpenKeepsWhatItsPageHolds() {
        show(UnfoldedWidth, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = "r1"))
        repeat(3) { compose.onNodeWithTag("probe").performClick() }
        compose.searchInput().performTextInput("lab")
        compose.waitForIdle()
        compose.onNodeWithTag("settings-search-hit-remote@r1").performClick()
        compose.waitForIdle()
        assertNull("the top was shown", session.top)
        compose.onNodeWithTag("probe").assertTextEquals("taps 3")
        assertEquals("made once, never disposed", 1 to 0, made to gone)
    }

    @Test fun aLinkWaitsWhileADialogIsOpenAndLeavesWhatIsWrittenInIt() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes))
        compose.onNodeWithTag("remotes-add-remote-row").performScrollTo().performClick()
        field("add-remote-label").performTextInput("Studio")
        field("add-remote-address").performTextInput("https://studio.example")

        start = rexSettingsRoute(RexLink.Settings(listOf("keyboard", "key-bar")))
        generation = 1
        compose.waitForIdle()
        title().assertTextEquals("Remotes")
        field("add-remote-label").assert(hasText("Studio"))
        field("add-remote-address").assert(hasText("https://studio.example"))

        // What was written is not dropped by Cancel alone: it asks first, and the link still waits for that question too.
        compose.onNodeWithTag("add-remote-cancel").performClick()
        compose.waitForIdle()
        title().assertTextEquals("Remotes")
        compose.onNodeWithTag("add-remote-discard-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertDoesNotExist()
        title().assertTextEquals("Key bar")
    }

    @Test fun aLinkThatWaitedForADialogGoesOnceWhatWasWrittenIsAdded() {
        show(FoldedWidth, SettingsRoute(SettingsCategory.Remotes))
        compose.onNodeWithTag("remotes-add-remote-row").performScrollTo().performClick()
        field("add-remote-address").performTextInput("https://studio.example")
        start = rexSettingsRoute(RexLink.Settings(listOf("keyboard", "key-bar")))
        generation = 1
        compose.waitForIdle()
        title().assertTextEquals("Remotes")

        compose.onNodeWithTag("add-remote-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertDoesNotExist()
        title().assertTextEquals("Key bar")
        assertEquals(1, session.generation)
    }
}
