package io.github.yhzion.velo.ui

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performTouchInput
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
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A modifier of the workspace's key bar locked by a double tap (#654): the bar asks the core about each tap at the times
 * its finger landed and left, with Android's double-tap timeout, and draws, sends and keeps what the core answers.
 * Double-tapped, Ctrl goes with C and with D, each sent as its key and not typed, stays drawn locked and is said so, and
 * a tap lets it go. The rule is the core's (`ModifierLock.zig`); [FakeModifierLockRules] answers as the core does for these taps.
 * A letter comes as the keyboard commits it ([TerminalInputView.sendText]): with no modifier it would be typed as text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class KeyBarLockTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var input: TerminalInputView

    private val state = UiState(status = "connected", server = "velo", session = "s", focused = "a",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))), window = "w1")

    private val armed = modifierState(armed = setOf("Ctrl"))
    private val locked = modifierState(locked = setOf("Ctrl"))
    private val modifierRules = FakeModifierLockRules(mapOf((ModifierState.None to "Ctrl") to armed, (armed to "Ctrl") to locked))
    /** The time on the clock the touches are told by: what the workspace reads as a finger leaves a key. */
    private var now = 10_000L

    @Before fun forget() {
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    @After fun destroy() {
        app?.destroy()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    private fun workspace(lockRules: ModifierLockRules = modifierRules) {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        // The app's own active connection, over the shadow core: its focused pane takes the keys.
        app.addRemote("velo", "https://velo.example.ts.net")
        val c = checkNotNull(app.active)
        c.publish(state)
        compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
                LocalModifierLockRules provides lockRules, LocalUptimeMillis provides { now },
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(view.context) }.also { input = it }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** The node a screen reader finds for [key]: the cap's room on the bar, which says it. */
    private fun key(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).onParent()

    private fun tap(key: String) {
        compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true).performTouchInput { down(center); up() }
        compose.waitForIdle()
    }

    private fun type(letter: String) {
        compose.runOnIdle { input.sendText(letter) }
        compose.waitForIdle()
    }

    @Test fun aDoubleTappedCtrlGoesWithCAndDAndStaysLockedUntilTapped() {
        workspace()
        val ctrl = stickyMeta(setOf("Ctrl"))
        tap("Ctrl")
        now += 120
        tap("Ctrl")
        // Each tap asked as its finger left and again as the bar sent it, at its times, with Android's timeout.
        assertEquals(listOf(10_000L, 10_000L, 10_120L, 10_120L), modifierRules.asked.map { it.downMillis })
        assertEquals(listOf(10_000L, 10_000L, 10_120L, 10_120L), modifierRules.asked.map { it.upMillis })
        assertEquals(setOf(ViewConfiguration.getDoubleTapTimeout().toLong()), modifierRules.asked.map { it.doubleTapMillis }.toSet())
        assertEquals(listOf(ModifierState.None, ModifierState.None, armed, armed), modifierRules.asked.map { it.state })
        compose.runOnIdle { assertEquals(ctrl, input.stickyMeta) }

        type("c")
        compose.runOnIdle { assertEquals("Ctrl stays for the key after C", ctrl, input.stickyMeta) }
        type("d")
        compose.runOnIdle { assertEquals("and after D", ctrl, input.stickyMeta) }
        // Both went with Ctrl, each as its key: a letter with no modifier would have been typed as text.
        assertEquals(listOf(
            Triple("a", KeyEvent.KEYCODE_C, KeyEvent.ACTION_DOWN), Triple("a", KeyEvent.KEYCODE_C, KeyEvent.ACTION_UP),
            Triple("a", KeyEvent.KEYCODE_D, KeyEvent.ACTION_DOWN), Triple("a", KeyEvent.KEYCODE_D, KeyEvent.ACTION_UP),
        ), ShadowVeloCore.keys.toList())
        assertEquals(emptyList<Pair<String, String>>(), ShadowVeloCore.texts.toList())
        // Each key was a use of the locked Ctrl, which the core kept.
        assertEquals(listOf(locked, locked), modifierRules.usedFrom)
        // Drawn down in the latched blue, and said as locked rather than selected.
        key("Ctrl").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LockedKeyState))

        // A tap lets it go, as the core answers: the next letter is typed alone.
        modifierRules.answers += (locked to "Ctrl") to ModifierState.None
        now += 2_000
        tap("Ctrl")
        compose.runOnIdle { assertEquals(0, input.stickyMeta) }
        key("Ctrl").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        type("e")
        assertEquals(listOf("a" to "e"), ShadowVeloCore.texts.toList())
    }

    @Test fun anArmedCtrlStillGoesWithOneKeyOnly() {
        workspace()
        tap("Ctrl")
        key("Ctrl").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        type("c")
        type("d")
        // C with Ctrl, as its key; D alone, typed.
        assertEquals(listOf(KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_C), ShadowVeloCore.keys.map { it.second })
        assertEquals(listOf("a" to "d"), ShadowVeloCore.texts.toList())
        // D, typed with nothing waiting, is a key too: it makes the next tap of a modifier a first tap.
        assertEquals(listOf(armed, ModifierState.None), modifierRules.usedFrom)
        key("Ctrl").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    }

    /**
     * A key between two taps of Ctrl makes the second a first tap, whether or not a modifier waited for it: a key of the
     * bar, and a letter the keyboard types. The rules here keep the last tap and judge a double tap by its times, as the
     * core does, so a tap soon after a tap that let Ctrl go would lock it with no key between.
     */
    @Test fun aKeyBetweenTwoTapsOfCtrlMakesTheSecondAFirstTap() {
        workspace(FakeModifierLockRules(timed = true))
        val ctrl = stickyMeta(setOf("Ctrl"))
        val past = ViewConfiguration.getDoubleTapTimeout() + 100L
        fun lockedCtrl() = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LockedKeyState)
        fun armedCtrl() = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
            .and(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))

        // Armed, let go after the timeout, and tapped again soon: with no key between, a double tap locks it.
        tap("Ctrl")
        now += past
        tap("Ctrl")
        compose.runOnIdle { assertEquals(0, input.stickyMeta) }
        now += 50
        tap("Ctrl")
        key("Ctrl").assert(lockedCtrl())
        tap("Ctrl")
        compose.runOnIdle { assertEquals(0, input.stickyMeta) }

        // The same taps with Tab between the last two, sent with no modifier: Ctrl is armed, not locked.
        now += past
        tap("Ctrl")
        now += past
        tap("Ctrl")
        tap("Tab")
        now += 50
        tap("Ctrl")
        key("Ctrl").assert(armedCtrl())
        type("c")
        compose.runOnIdle { assertEquals("the armed Ctrl went with C only", 0, input.stickyMeta) }

        // And with a letter the keyboard types between them.
        now += past
        tap("Ctrl")
        now += past
        tap("Ctrl")
        type("e")
        now += 50
        tap("Ctrl")
        key("Ctrl").assert(armedCtrl())
        compose.runOnIdle { assertEquals(ctrl, input.stickyMeta) }
        assertEquals(listOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_C), ShadowVeloCore.keys.filter { it.third == KeyEvent.ACTION_DOWN }.map { it.second })
        assertEquals(listOf("a" to "e"), ShadowVeloCore.texts.toList())
    }
}
