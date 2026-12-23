package io.github.yhzion.velo.ui

import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/**
 * What is typed right after New Tab (#1351): the state names the new tab a frame before the workspace has drawn it,
 * and a key that comes between the two belongs to the new tab, as it does a frame later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TypeIntoNewTabTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView

    private fun tab(id: String, pane: String) = WindowInfo(id, label = id, layout = LayoutNode(block = pane))
    private fun state(window: String, focused: String?, vararg tabs: WindowInfo, session: String = "s") =
        UiState(status = "connected", server = "studio", session = session, window = window, focused = focused, windows = tabs.toList(),
            sessions = listOf(SessionInfo(session, session, tabs.map { TabInfo(it.id, label = it.id, panes = 1, active = it.id == window) })))
    private val before = state("old", "old-pane", tab("old", "old-pane"))
    private val after = state("new", "new-pane", tab("old", "old-pane"), tab("new", "new-pane"))

    @After fun close() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
        ShadowVeloCore.heldPane = null
        ShadowVeloCore.wentOn = null
    }

    private fun workspace() {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.saveHaptics(false)
        app.addRemote("Studio", "https://studio.example.ts.net")
        conn = checkNotNull(app.active)
        conn.publish(before)
        val geometry = FakePaneMoveRules().apply {
            rectsBy = { a -> a.window.layout?.blocks().orEmpty().map { PaneRect(it, 0f, 0f, a.width, a.height) } }
        }
        compose.setContent {
            val context = LocalContext.current
            val editor = remember { TerminalInputView(context).also { input = it } }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalRemoteTapRules provides FakeRemoteTapRules(), LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(),
                LocalHapticOutput provides RecordingHapticOutput(), LocalModifierLockRules provides FakeModifierLockRules(),
                LocalPaneMoveRules provides geometry, LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(remember { OverlayLayer() }) {
                        Box {
                            AndroidView({ editor }, Modifier.size(1.dp))
                            Workspace(app, conn, editor, FoldInfo(), null, remember { PaneNotificationLaunches() },
                                settingsOpen = false, onSettings = {}, onTailscale = {})
                        }
                    }
                }
            }
        }
        settle()
        compose.runOnIdle {
            input.onActivityResumed()
            input.requestFocus()
            assertTrue(input.acceptsFocusedInput)
            assertEquals("old-pane", input.target())
        }
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    /** Runs [type] with [state] arrived and nothing drawn of it yet, then lets the workspace draw it. */
    private fun beforeItIsDrawn(state: UiState, type: () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            conn.publish(state)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("the state has arrived", state.window, conn.state.window)
            type()
        }
        compose.mainClock.autoAdvance = true
        settle()
    }

    private fun press(code: Int) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
        assertTrue(input.dispatchHardwareKey(KeyEvent(it, code), input.acceptsFocusedInput))
    }

    @Test fun whatTheKeyboardCommitsGoesToTheNewTabInOrder() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        beforeItIsDrawn(after) {
            assertTrue(editor.commitText("a", 1))
            assertTrue(editor.commitText("b", 1))
        }
        compose.runOnUiThread { assertTrue(editor.commitText("c", 1)) }
        assertEquals(listOf("new-pane" to "a", "new-pane" to "b", "new-pane" to "c"), ShadowVeloCore.texts)
    }

    @Test fun aHardwareKeyGoesToTheNewTab() {
        workspace()
        beforeItIsDrawn(after) { press(KeyEvent.KEYCODE_ESCAPE) }
        assertEquals(listOf("new-pane", "new-pane"), ShadowVeloCore.keys.map { it.first })
    }

    @Test fun aNewSessionGetsWhatIsTypedToo() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        beforeItIsDrawn(state("first", "first-pane", tab("first", "first-pane"), session = "t")) {
            assertTrue(editor.commitText("a", 1))
            press(KeyEvent.KEYCODE_ENTER)
        }
        assertEquals(listOf("first-pane" to "a"), ShadowVeloCore.texts)
        assertEquals(listOf("first-pane", "first-pane"), ShadowVeloCore.keys.map { it.first })
    }

    /** A new session is shown a moment before its first pane is known: the core holds what is typed until then (#1362). */
    @Test fun aSyllableGoesOnThroughANewSessionThatHasNoPaneYet() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()).also { assertTrue(it.setComposingText("하", 1)) } }
        ShadowVeloCore.heldPane = "old-pane"
        compose.runOnUiThread { conn.publish(UiState(status = "connected", server = "studio", session = "t", sessions = listOf(SessionInfo("t", "t")))) }
        settle()
        compose.runOnUiThread {
            assertTrue(editor.setComposingText("한", 1))
            assertTrue(editor.commitText("한", 1))
            press(KeyEvent.KEYCODE_ENTER)
            assertTrue(editor.setComposingText("그", 1))
        }
        ShadowVeloCore.heldPane = null
        ShadowVeloCore.wentOn = "old-pane" to "first-pane"
        beforeItIsDrawn(state("first", "first-pane", tab("first", "first-pane"), session = "t")) { assertTrue(editor.commitText("글", 1)) }
        assertEquals(listOf("old-pane" to "한", "first-pane" to "글"), ShadowVeloCore.texts)
        assertEquals(listOf("old-pane", "old-pane"), ShadowVeloCore.keys.map { it.first })
    }

    @Test fun behindTheSidebarASessionWithNoPaneYetGetsNothing() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        ShadowVeloCore.heldPane = "old-pane"
        beforeItIsDrawn(UiState(status = "connected", server = "studio", session = "t", sessions = listOf(SessionInfo("t", "t")))) {}
        compose.runOnUiThread {
            assertFalse(editor.commitText("a", 1))
            assertFalse("a hardware key is the sidebar's", input.acceptsFocusedInput)
        }
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    /** The core still holds what is typed for the new tab as the overview opens over its pane (#1372). */
    @Test fun behindTheOverviewANewTabGetsNothing() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        ShadowVeloCore.heldPane = "old-pane"
        beforeItIsDrawn(after) {}
        compose.runOnUiThread { assertTrue("the tab takes it while it is on screen", input.acceptsFocusedInput) }
        compose.onNodeWithTag("rail-overview").performClick()
        settle()
        compose.runOnUiThread {
            assertFalse(editor.commitText("a", 1))
            assertFalse("a hardware key is the overview's", input.acceptsFocusedInput)
        }
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    @Test fun aSyllableBegunInTheOldTabStaysThere() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()).also { assertTrue(it.setComposingText("ㅎ", 1)) } }
        beforeItIsDrawn(after) { assertFalse(editor.commitText("하", 1)) }
        assertEquals(listOf("old-pane" to "ㅎ"), ShadowVeloCore.texts)
        // The keyboard starts afresh, in the new tab.
        compose.runOnUiThread { assertTrue(input.onCreateInputConnection(EditorInfo()).commitText("나", 1)) }
        assertEquals(listOf("old-pane" to "ㅎ", "new-pane" to "나"), ShadowVeloCore.texts)
    }

    @Test fun aTabWithNoPaneYetTakesNothingAndNeitherDoesTheOldOne() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        for (none in listOf(state("new", null, tab("old", "old-pane"), WindowInfo("new")), state("gone", "old-pane", tab("old", "old-pane")))) {
            beforeItIsDrawn(none) {
                assertFalse(editor.commitText("a", 1))
                assertFalse(input.dispatchHardwareKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE), input.acceptsFocusedInput))
            }
            compose.runOnUiThread { conn.publish(before) }
            settle()
        }
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
        assertTrue(ShadowVeloCore.keys.isEmpty())
    }

    /** The sidebar and a menu cover the panes without a command: the word the pane shows is sent as they open (#1365). */
    @Test fun aWordGoesToItsPaneAsTheSidebarOpens() {
        workspace()
        compose.runOnUiThread { assertTrue(input.onCreateInputConnection(EditorInfo()).setComposingText("한글", 1)) }
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        assertEquals(listOf("old-pane" to "한글"), ShadowVeloCore.texts)
    }

    @Test fun aWordIsNotSentToAPaneWhoseConnectionIsDown() {
        workspace()
        compose.runOnUiThread { assertTrue(input.onCreateInputConnection(EditorInfo()).setComposingText("한글", 1)) }
        beforeItIsDrawn(before.copy(status = "connecting")) {}
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }

    @Test fun behindTheSidebarTheNewTabGetsNothing() {
        workspace()
        val editor = compose.runOnUiThread { input.onCreateInputConnection(EditorInfo()) }
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        beforeItIsDrawn(after) { assertFalse(editor.commitText("a", 1)) }
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts)
    }
}
