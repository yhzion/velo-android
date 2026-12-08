package io.github.yhzion.velo.ui

import android.app.Application
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.LocalPaneMoveRules
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.paletteRowTag
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * New Tab with… (#672) through the workspace that wires it: the tab menu of the sidebar and the palette read the active
 * remote's saved entries from the app's store, and choosing one sends the core the `newWindow` intent with it. The menus'
 * lists alone are [NewTabWithMenuTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class NewTabWithWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null

    private val state = UiState(status = "connected", server = "studio", session = "s", window = "w1", focused = "a",
        sessions = listOf(SessionInfo("s", "main", listOf(TabInfo("w1", label = "build")))),
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The workspace of one connected remote, with [starts] saved for it before it is drawn. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(vararg starts: TabStart) {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(),
            FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.addRemote("studio", "https://studio.example.ts.net")
        val remote = app.saved.single()
        for (start in starts) assertTrue(app.store.addTabStart(remote.id, start))
        val conn: HostConnection = checkNotNull(app.active)
        conn.publish(state)
        compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalRemoteTapRules provides FakeRemoteTapRules(),
                LocalPaneMoveRules provides fakeEvenPaneRects(),
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(app, conn, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
        ShadowVeloCore.commands.clear()
    }

    private fun openSidebar() {
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
    }

    /** Opens the sidebar and the tab row's long-press menu. */
    private fun openTabMenu() {
        openSidebar()
        compose.onAllNodes(SemanticsMatcher("a tab row") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("tab-row-") == true } and
            SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).onFirst().performSemanticsAction(SemanticsActions.OnLongClick)
        settle()
    }

    /** Opens the palette from the sidebar and types [query]. */
    private fun openPalette(query: String) {
        openSidebar()
        compose.onNodeWithTag("command-palette-button").performClick()
        settle()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(query)
        settle()
    }

    private fun exists(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun newWindows() = ShadowVeloCore.commands.filter { "\"op\":\"newWindow\"" in it }

    @Test fun theTabMenuStartsTheChosenShellInTheTabsSession() {
        workspace(TabStart("Fish", TabStart.Kind.Shell, "fish"), TabStart("Dev server", TabStart.Kind.Command, "npm run dev"))
        openTabMenu()
        compose.onNodeWithText(NewTabWithCommand).performClick()
        settle()
        compose.onNodeWithText("Fish").performClick()
        settle()
        assertEquals(listOf("""{"op":"newWindow","tag":1,"session":"s","shell":"fish"}"""), newWindows())
    }

    @Test fun thePaletteStartsTheChosenCommandInTheSelectedSession() {
        workspace(TabStart("Fish", TabStart.Kind.Shell, "fish"), TabStart("Dev server", TabStart.Kind.Command, "npm run dev"))
        openPalette("New Tab with")
        compose.onNodeWithText("New Tab with: Dev server").performClick()
        settle()
        assertEquals(listOf("""{"op":"newWindow","tag":1,"command":"npm run dev"}"""), newWindows())
    }

    @Test fun withNoEntrySavedTheTabMenuHasNoNewTabWith() {
        workspace()
        openTabMenu()
        assertTrue("the tab menu is open", exists("Rename…"))
        assertFalse(exists(NewTabWithCommand))
    }

    @Test fun withNoEntrySavedThePaletteHasNoNewTabWith() {
        workspace()
        openPalette("New Tab")
        compose.onNodeWithTag(paletteRowTag("New Tab")).assertExists()
        assertTrue(compose.onAllNodes(hasText("New Tab with", substring = true)).fetchSemanticsNodes().isEmpty())
    }
}
