package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManualUnreadVisitTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun reconnectingInTheDisplayedWorkspaceDoesNotRevisitItsTabOrPane() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val state = UiState(status = "connected", server = "velo", session = "s", window = "w", focused = "one",
            windows = listOf(WindowInfo("w", layout = LayoutNode(block = "one"))))
        val conn = fakeConnection(context, state)
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        val manual = conn.activityReadState.manual
        val tab = TabRow("s", "w", "Shell", "", null, "", 1, false, "idle", "", true)
        val pane = tab.copy(pane = true, block = "one")
        var settingsOpen by mutableStateOf(false)
        try {
            compose.setContent {
                val ctx = LocalContext.current
                CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        Workspace(app, conn, remember { TerminalInputView(ctx) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = settingsOpen, onSettings = {}, onTailscale = {})
                    }
                }
            }
            val wire = Json { encodeDefaults = true }
            compose.runOnIdle {
                manual.mark(UnreadTarget("s", "w"))
                manual.mark(UnreadTarget("s", "w", "one"))
                conn.onState(2, true, wire.encodeToString(UiState.serializer(), state.copy(status = "reconnecting")))
            }
            compose.runOnIdle {
                assertEquals("reconnecting", conn.steady.status)
                conn.onState(3, true, wire.encodeToString(UiState.serializer(), state))
            }
            compose.runOnIdle {
                assertEquals("connected", conn.steady.status)
                assertTrue(manual.includes(tab))
                assertTrue(manual.includes(pane))
                settingsOpen = true
            }
            compose.runOnIdle { settingsOpen = false }
            compose.runOnIdle {
                assertFalse(manual.includes(tab))
                assertFalse(manual.includes(pane))
            }
        } finally {
            conn.destroy()
            app.destroy()
        }
    }

    @Test fun visibleRemindersWaitForAnotherVisitAndHiddenPanesWaitForTheirOwnVisit() {
        val read = ActivityReadState()
        val tab = UnreadTarget("s", "w")
        val row = TabRow("s", "w", "Shell", "", null, "", 2, false, "idle", "", false,
            block = "one", terminalBlocks = listOf("one", "two"))
        fun badge(block: String) = read.activity(row.copy(pane = true, block = block, terminalBlocks = listOf(block)), true).badge
        var window by mutableStateOf("w")
        var panes by mutableStateOf(listOf("one"))
        compose.setContent { ManualUnreadVisits(read.manual, "s", window, panes) }
        compose.runOnIdle {
            read.manual.mark(tab)
            read.manual.mark(tab.copy(block = "one"))
            read.manual.mark(tab.copy(block = "two")) // hidden behind a zoom
            panes = listOf("two", "one")
        }
        compose.runOnIdle {
            assertNull(badge("two"))
            assertEquals(TabIndicator.Unread, badge("one"))
            panes = listOf("two")
        }
        compose.runOnIdle { panes = listOf("one") }
        compose.runOnIdle {
            assertNull(badge("one"))
            assertEquals(TabIndicator.Unread, read.activity(row, true).badge) // never left the tab
            window = "other"
        }
        compose.runOnIdle {
            read.manual.mark(tab.copy(block = "two"))
            assertEquals(TabIndicator.Unread, badge("two"))
            window = "w"
        }
        compose.runOnIdle {
            assertNull(read.activity(row.copy(terminalBlocks = listOf("one")), true).badge)
            assertEquals(TabIndicator.Unread, badge("two"))
            panes = listOf("two")
        }
        compose.runOnIdle { assertNull(read.activity(row, true).badge) }
    }
}
