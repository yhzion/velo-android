package io.github.yhzion.velo.ui

import android.os.Looper
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.json.Json
import org.robolectric.Shadows.shadowOf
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
class UndoCloseWorkspaceTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test
    @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun successOnLostRemoteRetiresPreviousRemoteEvenWithOnlyTheFinalSnapshot() = remoteHistory(true)

    @Test
    @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun unsuccessfulLostRemotePreservesPreviousRemote() = remoteHistory(false)

    private fun remoteHistory(success: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        val wire = Json { encodeDefaults = true }
        fun deliver(owner: HostConnection, gen: Long, state: UiState, confirmed: Long) {
            owner.onState(gen, true, wire.encodeToString(UiState.serializer(), state.copy(confirmedCloseId = confirmed)))
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            app.addRemote("x", "https://x.example.ts.net")
            val x = checkNotNull(app.active)
            app.addRemote("y", "https://y.example.ts.net")
            app.activate("https://y.example.ts.net")
            val y = checkNotNull(app.active)
            assertNotSame(x, y)
            val offers = app.closeOffers
            val a = checkNotNull(offers.closed(x, 42, "A"))
            val up = UiState(status = "connected")
            deliver(x, 1, up.copy(settledCloseId = 42, undoCloseAvailable = true, undoCloseId = 42), 42)
            assertSame(a, offers.offered(x, x.state.undoCloseId))
            val b = checkNotNull(offers.closed(y, 42, "B"))
            val c = checkNotNull(offers.closed(y, 43, "C"))
            val sent = mutableListOf<String>()
            fun send(owner: HostConnection, id: Long) { sent += "${owner.url}:$id" }
            deliver(y, 1, up, 0)
            offers.undo(a, x.state.undoCloseId, ::send)
            offers.undo(b, y.state.undoCloseId, ::send)
            offers.undo(c, y.state.undoCloseId, ::send)
            assertTrue(sent.isEmpty())
            // A reconnect snapshot overtook the one captured for B's answer while C was pending.
            deliver(y, 3, UiState(status = "reconnecting", settledCloseId = 43), if (success) 42 else 0)
            deliver(y, 2, up.copy(settledCloseId = 43, undoCloseId = 43, undoCloseAvailable = true), 43)
            assertEquals("reconnecting", y.state.status)
            app.activate(x.url)
            assertSame(x, app.active)
            offers.undo(a, x.state.undoCloseId, ::send)
            assertEquals("only a successful later close supersedes A", if (success) emptyList() else listOf("${x.url}:42"), sent)
            assertNull(offers.offered(x, x.state.undoCloseId))
        } finally {
            app.destroy()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun lastSessionOfferStillWorksAfterLeavingAndReenteringWorkspace() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        var workspace by mutableStateOf(true)
        lateinit var input: TerminalInputView
        try {
            app.addRemote("one", "https://one.example.ts.net")
            val conn = checkNotNull(app.active)
            conn.publish(UiState(status = "connected", server = "one", undoCloseAvailable = false))
            compose.setContent {
                val ctx = LocalContext.current
                if (workspace) CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules()) {
                    VeloTheme(UiSize.Medium) {
                        input = remember { TerminalInputView(ctx) }
                        Workspace(app, conn, input, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = { workspace = false })
                    }
                }
            }
            compose.runOnIdle {
                app.closeOffers.closed(conn, 42, "Closed last session")
                conn.publish(UiState(status = "connected", server = "one", undoCloseAvailable = true, undoCloseId = 42, settledCloseId = 42, confirmedCloseId = 42))
                workspace = false
            }
            compose.runOnIdle {
                assertNull(input.onUndoCloseShortcut)
                workspace = true
            }
            compose.runOnIdle {
                assertFalse(input.workspaceAcceptsInput)
                val undo = checkNotNull(input.onUndoCloseShortcut?.invoke())
                undo.second()
                assertEquals(listOf("""{"op":"undoClose","request":42}"""), ShadowVeloCore.commands.filter { "\"op\":\"undoClose\"" in it })
                assertNull(input.onUndoCloseShortcut?.invoke())
            }
        } finally {
            app.destroy()
        }
    }
}
