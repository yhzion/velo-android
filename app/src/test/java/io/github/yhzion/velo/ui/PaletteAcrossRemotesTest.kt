package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PaletteAcrossRemotesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val mac = Remote("remote:mac", "mac", "https://mac.tailnet.example")
    private val workstation = Remote("remote:ws", "workstation", "https://ws.tailnet.example")
    private val pi = Remote("remote:pi", "pi", "https://pi.tailnet.example")
    private val offline = Remote("remote:off", "offline-box", "https://off.tailnet.example")
    private val disconnected = Remote("remote:disc", "parked-box", "https://disc.tailnet.example", disconnected = true)

    private fun connectedState(
        sessions: List<SessionInfo>,
        session: String? = null,
        windows: List<WindowInfo> = emptyList(),
        window: String? = null,
        blocks: Map<String, BlockInfo> = emptyMap(),
    ) = UiState(
        status = "connected",
        sessions = sessions,
        session = session,
        windows = windows,
        window = window,
        blocks = blocks,
    )

    @Test
    fun typedQueryMatchesTabsSessionsAndNewSessionOnOtherConnectedRemotes() {
        val remotes = listOf(
            PaletteRemote(
                workstation,
                connectedState(
                    sessions = listOf(SessionInfo("session:w1", "local", listOf(TabInfo("window:w1", label = "editor", active = true)))),
                    session = "session:w1",
                    windows = listOf(WindowInfo("window:w1", label = "editor")),
                    window = "window:w1",
                ),
                active = true,
            ),
            PaletteRemote(
                mac,
                connectedState(
                    sessions = listOf(
                        SessionInfo("session:m1", "backend", listOf(
                            TabInfo("window:m1", label = "deploy-api"),
                            TabInfo("window:m2", label = "Window 89abcdef", title = "cargo test"),
                        )),
                        SessionInfo("session:m2", "deploy-ops", listOf(TabInfo("window:m3", program = "/bin/zsh"))),
                    ),
                ),
                active = false,
            ),
        )

        val deployMatches = acrossRemoteCommands(remotes, "  DEPLOY ")
        assertEquals(
            listOf(
                MenuItem(PaletteAction.GoToTab(mac, "session:m1", "window:m1"), "Go to Tab: deploy-api · mac"),
                MenuItem(PaletteAction.GoToSession(mac, "session:m2"), "Go to Session: deploy-ops · mac"),
            ),
            deployMatches,
        )

        // Derived tab title (auto server label ignored) and program fallback both match.
        assertEquals(
            listOf(MenuItem(PaletteAction.GoToTab(mac, "session:m1", "window:m2"), "Go to Tab: cargo test · mac")),
            acrossRemoteCommands(remotes, "cargo"),
        )
        assertEquals(
            listOf(MenuItem(PaletteAction.GoToTab(mac, "session:m2", "window:m3"), "Go to Tab: zsh · mac")),
            acrossRemoteCommands(remotes, "zsh"),
        )

        // New Session on › <remote> matches when typing the command or remote name.
        assertEquals(
            listOf(
                MenuItem(PaletteAction.NewSessionOn(workstation), "New Session on › workstation"),
                MenuItem(PaletteAction.NewSessionOn(mac), "New Session on › mac"),
            ),
            acrossRemoteCommands(remotes, "new session on"),
        )
    }

    @Test
    fun blankQueryReturnsEmptyListSoEmptyPaletteStaysUnchanged() {
        val remotes = listOf(
            PaletteRemote(
                mac,
                connectedState(listOf(SessionInfo("session:m1", "api", listOf(TabInfo("window:m1", label = "deploy"))))),
            ),
        )
        assertTrue(acrossRemoteCommands(remotes, "").isEmpty())
        assertTrue(acrossRemoteCommands(remotes, "   \t\n  ").isEmpty())
        assertTrue(acrossRemoteCommands(remotes, "deploy", limit = 0).isEmpty())
    }

    @Test
    fun remotesThatAreNotConnectedAddNothing() {
        val stateWithMatch = UiState(
            status = "connected",
            sessions = listOf(SessionInfo("session:1", "deploy-session", listOf(TabInfo("window:1", label = "deploy-tab")))),
        )
        val remotes = listOf(
            PaletteRemote(offline, stateWithMatch.copy(status = "offline")),
            PaletteRemote(offline.copy(id = "remote:rec"), stateWithMatch.copy(status = "reconnecting")),
            PaletteRemote(offline.copy(id = "remote:err"), stateWithMatch.copy(status = "error")),
            PaletteRemote(offline.copy(id = "remote:idle"), stateWithMatch.copy(status = "idle")),
            // Explicit connected = false overrides status, and user-disconnected remote is excluded even if connected = true.
            PaletteRemote(offline.copy(id = "remote:flag"), stateWithMatch, connected = false),
            PaletteRemote(disconnected, stateWithMatch, connected = true),
            PaletteRemote(mac, stateWithMatch, active = false),
        )

        val matches = acrossRemoteCommands(remotes, "deploy")
        assertEquals(
            listOf(
                PaletteAction.GoToSession(mac, "session:1"),
                PaletteAction.GoToTab(mac, "session:1", "window:1"),
            ),
            matches.map { it.action },
        )
        assertEquals(listOf(PaletteAction.NewSessionOn(mac)), newSessionOnRemotes(remotes).map { it.action })
    }

    @Test
    fun capHoldsWhenARemoteHasManyMatchingTabs() {
        val manyTabs = (1..60).map { i -> TabInfo("window:$i", label = "worker-$i") }
        val remotes = listOf(
            PaletteRemote(mac, connectedState(listOf(SessionInfo("session:m1", "pool", manyTabs)))),
        )

        val defaultCapped = acrossRemoteCommands(remotes, "worker")
        assertEquals(ACROSS_REMOTE_PALETTE_LIMIT, defaultCapped.size)
        assertEquals("Go to Tab: worker-1 · mac", defaultCapped.first().label)
        assertEquals("Go to Tab: worker-$ACROSS_REMOTE_PALETTE_LIMIT · mac", defaultCapped.last().label)

        val smallCap = acrossRemoteCommands(remotes, "worker", limit = 3)
        assertEquals(3, smallCap.size)
        assertEquals(listOf("window:1", "window:2", "window:3"), smallCap.map { (it.action as PaletteAction.GoToTab).tab })
    }

    @Test
    fun activeRemoteComesFirstThenOtherConnectedRemotesInSidebarOrder() {
        // Sidebar order is mac, workstation (active), pi.
        val remotes = listOf(
            PaletteRemote(
                mac,
                connectedState(listOf(SessionInfo("session:m1", "ops", listOf(TabInfo("window:m1", label = "deploy"))))),
                active = false,
            ),
            PaletteRemote(
                workstation,
                connectedState(
                    sessions = listOf(
                        SessionInfo("session:w1", "current", listOf(
                            TabInfo("window:w1", label = "deploy-shown", active = true),
                            TabInfo("window:w2", label = "deploy-same-session"),
                        )),
                        SessionInfo("session:w2", "other", listOf(TabInfo("window:w3", label = "deploy"))),
                    ),
                    session = "session:w1",
                    windows = listOf(
                        WindowInfo("window:w1", label = "deploy-shown"),
                        WindowInfo("window:w2", label = "deploy-same-session"),
                    ),
                    window = "window:w1",
                ),
                active = true,
            ),
            PaletteRemote(
                pi,
                connectedState(listOf(SessionInfo("session:p1", "ops", listOf(TabInfo("window:p1", label = "deploy"))))),
                active = false,
            ),
        )

        val matches = acrossRemoteCommands(remotes, "deploy")
        // Active remote's other-session tab comes first (without duplicating shown tab or active-session windows),
        // then mac, then pi (preserving sidebar order).
        assertEquals(
            listOf(
                PaletteAction.GoToTab(workstation, "session:w2", "window:w3"),
                PaletteAction.GoToTab(mac, "session:m1", "window:m1"),
                PaletteAction.GoToTab(pi, "session:p1", "window:p1"),
            ),
            matches.map { it.action },
        )

        // Second step for New Session on › also puts active remote first, then sidebar order.
        assertEquals(
            listOf(workstation, mac, pi),
            newSessionOnRemotes(remotes).map { it.action.remote },
        )
        assertEquals(
            listOf("workstation", "mac", "pi"),
            newSessionOnRemotes(remotes).map { it.label },
        )
    }

    @Test
    fun activityMessagesAreNotMatchedAndFallbackLabelsAndWindowFallbackWork() {
        val unnamed = Remote("remote:blank", "", "https://blank.tailnet.example")
        val remotes = listOf(
            PaletteRemote(
                mac,
                connectedState(
                    sessions = listOf(
                        SessionInfo(
                            "session:m1",
                            "work",
                            listOf(
                                TabInfo(
                                    "window:m1",
                                    label = "build",
                                    activity = "blocked",
                                    statusSummary = "Need sudo password",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            PaletteRemote(
                unnamed,
                connectedState(
                    sessions = listOf(SessionInfo("session:u1", "", tabs = null)),
                    session = "session:u1",
                    windows = listOf(
                        WindowInfo(
                            "window:u1",
                            layout = LayoutNode(block = "block:u1"),
                        ),
                    ),
                    blocks = mapOf("block:u1" to BlockInfo(title = "fallback-pane")),
                ),
            ),
        )

        // Activity message ("sudo") is not matched because matching uses only the label.
        assertTrue(acrossRemoteCommands(remotes, "sudo").isEmpty())

        // Blank remote and session labels fall back to "Remote" and "Session", and null session.tabs falls back to windows.
        assertEquals(
            listOf(
                MenuItem(PaletteAction.GoToSession(unnamed, "session:u1"), "Go to Session: Session · Remote"),
                MenuItem(PaletteAction.GoToTab(unnamed, "session:u1", "window:u1"), "Go to Tab: fallback-pane · Remote"),
                MenuItem(PaletteAction.NewSessionOn(unnamed), "New Session on › Remote"),
            ),
            acrossRemoteCommands(remotes, "Remote"),
        )
    }

    @Test
    fun matchingTakesPlainDataAndChoosingAnActionDispatchesActivateThenSelect() {
        val remotes = listOf(
            PaletteRemote(
                mac,
                connectedState(listOf(SessionInfo("session:m1", "api", listOf(TabInfo("window:m1", label = "deploy"))))),
            ),
        )

        // A PaletteRemote is a remote and the state Velo already keeps, with no connection in it, so matching has
        // nothing to send a request with. The callbacks below run only once a match is chosen.
        val matched = acrossRemoteCommands(remotes, "deploy")
        val step2 = newSessionOnRemotes(remotes, "mac")
        assertEquals(1, matched.size)
        assertEquals(1, step2.size)

        // Choosing GoToTab activates the remote and selects the session + tab.
        val calls = mutableListOf<String>()
        runAcrossRemoteAction(
            matched.single().action,
            activate = { r -> calls += "activate:${r.id}"; true },
            selectSession = { r, s -> calls += "session:${r.id}:$s" },
            selectTab = { r, s, t -> calls += "tab:${r.id}:$s:$t" },
            newSession = { r -> calls += "newSession:${r.id}" },
        )
        assertEquals(listOf("activate:remote:mac", "tab:remote:mac:session:m1:window:m1"), calls)

        // Choosing GoToSession activates the remote and selects the session.
        calls.clear()
        runAcrossRemoteAction(
            PaletteAction.GoToSession(mac, "session:m1"),
            activate = { r -> calls += "activate:${r.id}"; true },
            selectSession = { r, s -> calls += "session:${r.id}:$s" },
            selectTab = { r, s, t -> calls += "tab:${r.id}:$s:$t" },
            newSession = { r -> calls += "newSession:${r.id}" },
        )
        assertEquals(listOf("activate:remote:mac", "session:remote:mac:session:m1"), calls)

        // Choosing NewSessionOn activates the remote and creates a new session.
        calls.clear()
        runAcrossRemoteAction(
            step2.single().action,
            activate = { r -> calls += "activate:${r.id}"; true },
            selectSession = { r, s -> calls += "session:${r.id}:$s" },
            selectTab = { r, s, t -> calls += "tab:${r.id}:$s:$t" },
            newSession = { r -> calls += "newSession:${r.id}" },
        )
        assertEquals(listOf("activate:remote:mac", "newSession:remote:mac"), calls)

        // If the remote is no longer connected when activated, no session/tab/newSession request is sent.
        calls.clear()
        runAcrossRemoteAction(
            matched.single().action,
            activate = { false },
            selectSession = { _, _ -> calls += "session" },
            selectTab = { _, _, _ -> calls += "tab" },
            newSession = { _ -> calls += "newSession" },
        )
        assertTrue(calls.isEmpty())
    }

    @Test
    fun emptyPaletteListsOnlyExistingCommandsAndTypingFindsOtherRemoteTab() {
        val remotes = listOf(
            PaletteRemote(workstation, connectedState(emptyList()), active = true),
            PaletteRemote(
                mac,
                connectedState(listOf(SessionInfo("session:m1", "api", listOf(TabInfo("window:m1", label = "deploy-prod"))))),
                active = false,
            ),
        )
        val events = mutableListOf<String>()
        var dismissed = false

        compose.setContent {
            val layer = remember { OverlayLayer() }
            var query by remember { mutableStateOf("") }
            val across = acrossRemoteCommands(remotes, query)
            val baseCommands = listOf(
                PaletteCommand("New Session") { events += "new-session" },
                PaletteCommand("Settings…") { events += "settings" },
            ) + across.map { item ->
                PaletteCommand(item.label, item.enabled, item.note) {
                    val action = item.action
                    if (action is PaletteAction.GoToTab) {
                        events += "go:${action.remote.id}:${action.session}:${action.tab}"
                    }
                }
            }
            VeloTheme {
                OverlayLayerBox(layer, Modifier.fillMaxSize()) {
                    CommandPalette(
                        query = query,
                        onQueryChange = { query = it },
                        commands = baseCommands,
                        connectedRemotes = remotes,
                        onNewSessionOn = { events += "new:${it.id}" },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }

        // Empty palette shows only today's base commands — no across-remote tab and no New Session on ›.
        compose.onNodeWithText("New Session").assertIsDisplayed()
        compose.onNodeWithText("Settings…").assertIsDisplayed()
        compose.onNodeWithText("Go to Tab: deploy-prod · mac").assertDoesNotExist()
        compose.onNodeWithText(NewSessionOnCommand).assertDoesNotExist()

        // Typing part of another remote's tab name lists it, with zero requests sent while typing.
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput("deploy")
        compose.onNodeWithText("Go to Tab: deploy-prod · mac").assertIsDisplayed()
        assertTrue(events.isEmpty())
        assertFalse(dismissed)

        // Choosing it closes the palette and switches remote, session and tab.
        compose.onNodeWithText("Go to Tab: deploy-prod · mac").performClick()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertEquals(listOf("go:remote:mac:session:m1:window:m1"), events)
        }
    }

    @Test
    fun newSessionOnOpensSecondStepAndCreatesSessionOnChosenRemote() {
        val remotes = listOf(
            PaletteRemote(mac, connectedState(emptyList()), active = false),
            PaletteRemote(workstation, connectedState(emptyList()), active = true),
            PaletteRemote(offline, UiState(status = "offline"), active = false),
        )
        val createdOn = mutableListOf<Remote>()
        var dismissed = false

        compose.setContent {
            val layer = remember { OverlayLayer() }
            var query by remember { mutableStateOf("") }
            val across = acrossRemoteCommands(remotes, query)
            val commands = listOf(PaletteCommand("New Session") {}) + across.map { item ->
                PaletteCommand(item.label, item.enabled, item.note) {
                    if (item.action is PaletteAction.NewSessionOn) createdOn += item.action.remote
                }
            }
            VeloTheme {
                OverlayLayerBox(layer, Modifier.fillMaxSize()) {
                    CommandPalette(
                        query = query,
                        onQueryChange = { query = it },
                        commands = commands,
                        connectedRemotes = remotes,
                        onNewSessionOn = { createdOn += it },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }

        // Typing "new session on" shows "New Session on ›" first; pressing Go opens Step 2 without dismissing.
        val step1Field = compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette"))
        step1Field.performTextInput("new session on")
        compose.onNodeWithText(NewSessionOnCommand).assertIsDisplayed()
        step1Field.performImeAction()

        compose.runOnIdle {
            assertFalse(dismissed)
            assertTrue(createdOn.isEmpty())
        }
        // Step 2 lists connected remotes (active workstation and mac) and omits offline-box.
        compose.onNodeWithText("workstation").assertIsDisplayed()
        compose.onNodeWithText("mac").assertIsDisplayed()
        compose.onNodeWithText("offline-box").assertDoesNotExist()

        // Filter to mac using Step 2's field (placeholder "New Session on ›") and pick it.
        compose.onNode(hasSetTextAction() and hasContentDescription(NewSessionOnCommand)).performTextInput("mac")
        compose.onNodeWithText("workstation").assertDoesNotExist()
        compose.onNodeWithTag("palette-row-mac").performClick()

        compose.runOnIdle {
            assertTrue(dismissed)
            assertEquals(listOf(mac), createdOn)
        }
    }
}
