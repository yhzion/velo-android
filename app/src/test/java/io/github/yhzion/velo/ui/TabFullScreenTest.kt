package io.github.yhzion.velo.ui

import android.graphics.PixelFormat
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabFullScreenTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private var app: AppController? = null
    private lateinit var conn: HostConnection
    private lateinit var input: TerminalInputView
    private lateinit var view: View
    private val tabs = listOf(
        WindowInfo("a", label = "Build and serve", layout = LayoutNode(dir = "row",
            first = LayoutNode(block = "build"), second = LayoutNode(block = "serve"))),
        WindowInfo("b", label = "Deploy notes", layout = LayoutNode(block = "notes")),
    )
    private val onA = UiState(status = "connected", server = "studio", session = "s", window = "a", focused = "build",
        windows = tabs, sessions = listOf(SessionInfo("s", "Development", listOf(
            TabInfo("a", label = "Build and serve", panes = 2, active = true, block = "build"),
            TabInfo("b", label = "Deploy notes", panes = 1, block = "notes"),
        ))))
    private val onB = onA.copy(window = "b", focused = "notes")

    @After fun close() {
        app?.destroy()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    private fun workspace(grid: Boolean = true, keyboard: Boolean = false, gesture: Boolean = true, state: UiState = onA,
        capsules: CapsuleCorner? = null) {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { this.app = it }
        app.settings.apply {
            saveOverviewLayout(if (grid) OverviewLayout.Grid else OverviewLayout.Row)
            saveFullScreenKeyboard(keyboard)
            saveFourFingerFullScreen(gesture)
            saveHaptics(false)
            capsules?.let(::saveCapsuleCorner)
        }
        app.addRemote("Studio", "https://studio.example.ts.net")
        conn = checkNotNull(app.active)
        conn.publish(state)
        val geometry = FakePaneMoveRules().apply {
            rectsBy = { a ->
                val blocks = a.window.layout?.blocks().orEmpty()
                blocks.mapIndexed { i, b ->
                    val mid = (a.width - a.gap) / 2f
                    PaneRect(b, if (i == 0) 0f else mid + a.gap, 0f, if (blocks.size == 1 || i > 0) a.width else mid, a.height)
                }
            }
        }
        compose.setContent {
            view = LocalView.current
            val editor = remember { TerminalInputView(view.context).also { input = it } }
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
        compose.runOnIdle { input.onActivityResumed() }
        attachSurfaces()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.keys.clear()
        ShadowVeloCore.texts.clear()
    }

    private fun settle(ms: Long = 700) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun attachSurfaces() = compose.runOnIdle {
        (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach {
            it.surfaceChanged(it.holder, PixelFormat.OPAQUE, it.width, it.height)
        }
    }

    private fun tag(tag: String) = compose.onNodeWithTag(tag)
    private fun label(text: String) = compose.onNodeWithText(text)
    private fun click(tag: String) = tag(tag).performClick()
    private fun enter() { click("rail-enter-full-screen"); settle() }
    private fun overview() {
        click("full-screen-tab-controls")
        label(ShowTabOverview).performClick()
        settle()
    }
    private fun back() { compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }; settle() }
    private fun selectedTabs() = ShadowVeloCore.commands.filter { "\"op\":\"selectWindow\"" in it }
    private fun noLayoutCommands() = assertTrue(ShadowVeloCore.commands.none {
        listOf("zoom", "unzoom", "focus", "resizePane", "minimizeFloating").any { op -> "\"op\":\"$op\"" in it }
    })
    private fun fullScreenTab() {
        tag("rail").assertDoesNotExist()
        tag("full-screen-tab-controls").assertIsDisplayed()
        tag("overview-full-screen-back").assertDoesNotExist()
    }
    private fun fullScreenOverview() {
        tag("rail").assertDoesNotExist()
        tag("full-screen-tab-controls").assertDoesNotExist()
        tag("overview-full-screen-back").assertIsDisplayed()
        tag("overview-full-screen-exit").assertIsDisplayed()
    }

    @Config(qualifiers = "w821dp-h1088dp-360dpi")
    @Test fun theFullScreenGridTakesTapsInTheHiddenCaptionsPlace() {
        workspace()
        compose.runOnIdle { app!!.settings.saveOverviewNewTabCard(true) }
        enter()
        val caption = tag("pane-caption").getBoundsInRoot()
        overview()
        fullScreenOverview()
        tag("pane-caption").assertDoesNotExist()
        val area = tag("pane-area").getBoundsInRoot()
        assertEquals(area.bottom, tag("overview-stage").getBoundsInRoot().bottom)
        // The third card starts the second row and extends past the bottom of the screen.
        val card = compose.onNodeWithContentDescription("New Tab").getBoundsInRoot()
        val y = (caption.top + caption.bottom) / 2
        assertTrue(y > card.top && y < card.bottom)
        compose.onRoot().performTouchInput { click(Offset(((card.left + card.right) / 2).toPx(), y.toPx())) }
        compose.runOnIdle { assertEquals(1, ShadowVeloCore.commands.count { "\"op\":\"newWindow\"" in it }) }
    }

    @Test fun aFullScreenHandleOpensItsPanesMenuAndPinchWorksAfterDismissal() {
        workspace()
        enter()
        val tab = tag("overview-stage").getBoundsInRoot()
        overview()
        click("overview-full-screen-back")
        settle()
        assertEquals(tab, tag("overview-stage").getBoundsInRoot())
        tag("pane-caption").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pane 2 menu").performTouchInput { click(center) }
        settle()
        label("Pane 2").assertIsDisplayed()
        label("Split").assertIsDisplayed()
        compose.onRoot().performTouchInput { click(Offset(1f, 1f)) }
        settle()
        label("Split").assertDoesNotExist()
        tag("rail").assertDoesNotExist()
        compose.runOnIdle { assertTrue(input.workspaceAcceptsInput) }
        spread(out = false)
        tag("rail").assertIsDisplayed()
        label("Split").assertDoesNotExist()
        noLayoutCommands()
    }

    @Test fun theOverviewAndAnotherTabStayFullScreenUntilExplicitExit() {
        workspace()
        val regular = tag("overview-stage").getBoundsInRoot()
        enter()
        fullScreenTab()
        assertTrue(tag("overview-stage").getBoundsInRoot().right > regular.right)
        compose.onNodeWithContentDescription("Resize panes left and right").assertExists()
        noLayoutCommands()
        tag("key-bar").assertDoesNotExist()
        overview()
        fullScreenOverview()
        compose.onNodeWithContentDescription("Deploy notes").performClick()
        assertEquals(1, selectedTabs().size)
        assertTrue(selectedTabs().single().contains("\"window\":\"b\""))
        compose.runOnIdle { conn.publish(onB) }
        settle()
        fullScreenTab()
        tag("pane-caption-title").assertTextContains("Deploy notes", substring = true)
        compose.runOnIdle { assertEquals("notes", input.target()) }
        overview()
        click("overview-full-screen-back")
        settle()
        fullScreenTab()
        overview()
        back()
        fullScreenTab()
        overview()
        click("overview-full-screen-exit")
        settle()
        tag("rail").assertIsDisplayed()
        tag("pane-caption").assertDoesNotExist()
        tag("overview-full-screen-back").assertDoesNotExist()
        compose.onNodeWithContentDescription("Deploy notes").assertIsDisplayed()
        assertEquals(1, selectedTabs().size)
        back()
        tag("pane-caption-title").assertTextContains("Deploy notes", substring = true)
        noLayoutCommands()
    }

    @Test fun exitingFullScreenInRowOverviewKeepsTheBrowsedCardWithoutSelectingIt() {
        workspace(grid = false)
        enter()
        overview()
        val stage = tag("overview-stage")
        assertEquals(tag("pane-area").getBoundsInRoot().bottom, stage.getBoundsInRoot().bottom)
        val before = compose.onNodeWithContentDescription("Deploy notes").getBoundsInRoot()
        stage.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(5000f, 0f) }
        settle()
        val after = compose.onNodeWithContentDescription("Deploy notes").getBoundsInRoot()
        assertTrue("the row should move from A toward B", after.left < before.left)
        assertTrue(selectedTabs().isEmpty())
        click("overview-full-screen-exit")
        settle()
        val resized = compose.onNodeWithContentDescription("Deploy notes").getBoundsInRoot()
        val resizedStage = stage.getBoundsInRoot()
        assertEquals("B remains the front card", (resizedStage.left.value + resizedStage.right.value) / 2f,
            (resized.left.value + resized.right.value) / 2f, 2f)
        assertTrue(selectedTabs().isEmpty())
        back()
        tag("pane-caption-title").assertTextContains("Build and serve", substring = true)
    }

    @Test fun pinchingClosedWithFourFingersInOverviewRestoresChromeWithoutPickingACard() {
        workspace()
        enter()
        overview()
        fullScreenOverview()
        spread(out = false)
        tag("rail").assertIsDisplayed()
        tag("pane-caption").assertDoesNotExist()
        tag("overview-full-screen-exit").assertDoesNotExist()
        assertTrue(selectedTabs().isEmpty())
        back()
        tag("pane-caption-title").assertTextContains("Build and serve", substring = true)
    }

    private fun spread(out: Boolean, cancelled: Boolean = false, fifth: Boolean = false, startOnDivider: Boolean = false) {
        tag("overview-stage").performTouchInput {
            val origin = Offset(width * if (startOnDivider) .44f else .32f, height * .48f)
            val size = minOf(width, height) * .06f
            val offsets = listOf(Offset(1f, -1f), Offset(-1f, -1f), Offset(1f, 1f), Offset(-1f, 1f))
            fun at(i: Int, t: Float) = origin + offsets[i] * (size * if (out) 1f + t else 2f - t)
            for (i in offsets.indices) down(i, at(i, 0f))
            for (step in 1..8) {
                for (i in offsets.indices) updatePointerTo(i, at(i, step / 8f))
                move()
            }
            if (fifth) { down(4, origin); up(4) }
            if (cancelled) cancel() else for (i in offsets.indices.reversed()) up(i)
        }
        settle()
    }

    @Test fun exactlyFourFingerSpreadAndPinchChangeOnlyTheWorkspaceMode() {
        workspace()
        spread(out = true, cancelled = true)
        tag("rail").assertIsDisplayed()
        spread(out = true, fifth = true)
        tag("rail").assertIsDisplayed()
        spread(out = true, startOnDivider = true)
        tag("rail").assertIsDisplayed()
        spread(out = true)
        fullScreenTab()
        spread(out = true)
        fullScreenTab()
        spread(out = false)
        tag("rail").assertIsDisplayed()
        assertTrue(selectedTabs().isEmpty())
        noLayoutCommands()
    }

    private fun drift(out: Boolean) = tag("overview-stage").performTouchInput {
        val origin = Offset(width * .28f, height * .48f)
        val size = minOf(width, height) * .07f
        val shift = Offset(.7f, .6f) * size
        val corners = listOf(Offset(1f, -1f), Offset(-1f, -1f), Offset(1f, 1f), Offset(-1f, 1f))
        fun at(i: Int, t: Float) = origin + shift * t + corners[i] * (size * if (out) 1f + t else 2f - t)
        for (i in corners.indices) {
            down(i, at(i, 0f))
            advanceEventTime(16L)
        }
        for (step in 1..8) {
            for (i in corners.indices) updatePointerTo(i, at(i, step / 8f))
            move()
        }
    }

    @Test fun spreadAndPinchSurviveDriftAndOnlySwitchAfterTheLastLift() {
        workspace()
        val stage = tag("overview-stage")
        drift(out = true)
        stage.performTouchInput { up(3) }
        tag("rail").assertIsDisplayed()
        stage.performTouchInput { for (i in 2 downTo 0) up(i) }
        settle()
        fullScreenTab()
        drift(out = false)
        stage.performTouchInput { up(3) }
        fullScreenTab()
        stage.performTouchInput { for (i in 2 downTo 0) up(i) }
        settle()
        tag("rail").assertIsDisplayed()
        assertTrue(selectedTabs().isEmpty())
        noLayoutCommands()
    }

    @Test fun aNewContactAfterTwoFingersLiftCancelsTheSpread() {
        workspace()
        drift(out = true)
        tag("overview-stage").performTouchInput {
            up(3)
            up(2)
            down(4, center)
            up(4)
            up(1)
            up(0)
        }
        settle()
        tag("rail").assertIsDisplayed()
        assertTrue(selectedTabs().isEmpty())
        noLayoutCommands()
    }

    @Config(qualifiers = "w821dp-h1088dp-420dpi")
    @Test fun spreadWorksBesideTheDockedSidebarAndPinchRestoresIt() {
        workspace()
        compose.runOnIdle { app!!.settings.saveSidebarDocked(false) }
        click("rail-sidebar")
        settle()
        tag("overview-stage").assertDoesNotExist()
        click("sidebar-dock")
        settle()
        tag("sidebar").assertIsDisplayed()
        tag("overview-stage").assertIsDisplayed()
        attachSurfaces()
        spread(out = true)
        fullScreenTab()
        tag("sidebar").assertDoesNotExist()
        spread(out = false)
        tag("rail").assertIsDisplayed()
        tag("sidebar").assertIsDisplayed()
        assertTrue(selectedTabs().isEmpty())
        noLayoutCommands()
    }

    @Test fun disabledSpreadDoesNotRemoveButtonsAndTranslationStillUsesTheExistingSwipe() {
        workspace(gesture = false)
        spread(out = true)
        tag("rail").assertIsDisplayed()
        enter()
        fullScreenTab()
        compose.runOnIdle { app!!.settings.saveFourFingerFullScreen(true) }
        tag("overview-stage").performTouchInput {
            fun at(i: Int, step: Int) = Offset(width * (.82f - .66f * step / 8f), height * (.35f + i * .10f))
            for (i in 0..3) down(i, at(i, 0))
            for (step in 1..8) {
                for (i in 0..3) updatePointerTo(i, at(i, step))
                move()
            }
            for (i in 3 downTo 0) up(i)
        }
        settle()
        assertTrue(selectedTabs().single().contains("\"window\":\"b\""))
        compose.runOnIdle { conn.publish(onB) }
        settle()
        fullScreenTab()
    }

    @Test fun existingTwoFingerPinchAndThreeFingerOverviewWinBeforeAContactJoins() {
        workspace()
        val stage = tag("overview-stage")
        val before = compose.runOnIdle { conn.scaleOf("build") }
        stage.performTouchInput {
            down(0, Offset(width * .25f, height * .38f))
            down(1, Offset(width * .33f, height * .38f))
            for (i in 1..9) {
                advanceEventTime(62)
                updatePointerTo(0, Offset(width * (.25f - .08f * i / 9f), height * .38f))
                updatePointerTo(1, Offset(width * (.33f + .08f * i / 9f), height * .38f))
                move()
            }
        }
        compose.runOnIdle { assertTrue(conn.scaleOf("build") > before) }
        stage.performTouchInput {
            down(2, Offset(width * .23f, height * .52f))
            down(3, Offset(width * .35f, height * .52f))
            for (i in 3 downTo 0) up(i)
        }
        settle()
        tag("rail").assertIsDisplayed()
        enter()
        stage.performTouchInput {
            fun at(i: Int, step: Int) = Offset(width * (.19f + i * .095f), height * (.78f - .54f * step / 8f))
            for (i in 0..2) down(i, at(i, 0))
            for (step in 1..8) {
                for (i in 0..2) updatePointerTo(i, at(i, step))
                move()
            }
            down(3, at(3, 8))
            for (i in 3 downTo 0) up(i)
        }
        settle()
        fullScreenOverview()
        assertTrue(selectedTabs().isEmpty())
    }

    private fun keyboardVisible() = compose.runOnIdle {
        shadowOf(input.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible
    }

    private fun reportKeyboard(up: Boolean) {
        compose.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(view, WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, if (up) 240 else 0))
                .setVisible(WindowInsetsCompat.Type.ime(), up).build())
        }
        settle()
    }

    @Test fun fullScreenHidesTheKeyboardButKeepsCompositionAndRestoresVisibilityOnTheSamePane() {
        workspace()
        click("rail-keyboard")
        assertTrue(keyboardVisible())
        reportKeyboard(true)
        val previous = compose.runOnIdle { input.onCreateInputConnection(EditorInfo()) }
        enter()
        assertFalse(keyboardVisible())
        reportKeyboard(false)
        compose.runOnIdle {
            assertFalse(previous.commitText("stale", 1))
            assertTrue(input.onCheckIsTextEditor())
            val editor = input.onCreateInputConnection(EditorInfo())
            assertTrue(editor.setComposingText("ㅎ", 1))
            assertTrue(editor.setComposingText("한", 1))
            assertTrue(ShadowVeloCore.texts.isEmpty())
            assertTrue(editor.commitText("한", 1))
            assertTrue(editor.finishComposingText())
            input.showTerminalKeyboard()
            assertTrue(input.hasFocus())
            assertTrue(input.dispatchHardwareKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE), true))
            assertTrue(input.dispatchHardwareKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE), true))
        }
        assertEquals(listOf("build" to "한"), ShadowVeloCore.texts)
        assertEquals(listOf(Triple("build", KeyEvent.KEYCODE_ESCAPE, KeyEvent.ACTION_DOWN),
            Triple("build", KeyEvent.KEYCODE_ESCAPE, KeyEvent.ACTION_UP)), ShadowVeloCore.keys)
        attachSurfaces()
        tag("pane-1").performTouchInput { click(center) }
        settle()
        assertFalse(keyboardVisible())
        tag("key-bar").assertDoesNotExist()
        click("full-screen-tab-controls")
        label("Show Keyboard").assertDoesNotExist()
        label(ExitTabFullScreen).performClick()
        settle()
        tag("key-bar").assertIsDisplayed()
        assertTrue(keyboardVisible())
    }

    @Test fun keyboardRestoreDoesNotJumpToAnotherTabOrReturnAfterLeavingAndComingBack() {
        workspace()
        click("rail-keyboard")
        reportKeyboard(true)
        enter()
        reportKeyboard(false)
        compose.runOnIdle { conn.publish(onB) }
        settle()
        compose.runOnIdle { conn.publish(onA) }
        settle()
        fullScreenTab()
        click("full-screen-tab-controls")
        label(ExitTabFullScreen).performClick()
        settle()
        assertFalse(keyboardVisible())
        compose.runOnIdle { assertEquals("build", input.target()) }
    }

    @Test fun allowingTheKeyboardLeavesTheKeyBarAndExplicitKeyboardControlAvailable() {
        workspace(keyboard = true)
        enter()
        assertFalse(keyboardVisible())
        tag("key-bar").assertIsDisplayed()
        click("full-screen-tab-controls")
        label("Show Keyboard").performClick()
        settle()
        assertTrue(keyboardVisible())
        fullScreenTab()
    }

    @Test fun tabControlsTimeOutAndAShortTapBringsThemBackWithoutChangingThePane() {
        workspace()
        enter()
        tag("full-screen-tab-controls").assertIsDisplayed()
        val size = tag("overview-stage").getBoundsInRoot()
        settle(FullScreenControlsDelayMs.toLong() + 200L)
        tag("full-screen-tab-controls").assertDoesNotExist()
        attachSurfaces()
        tag("pane-2").performTouchInput { click(center) }
        settle()
        tag("full-screen-tab-controls").assertIsDisplayed()
        assertEquals(size, tag("overview-stage").getBoundsInRoot())
        val focus = ShadowVeloCore.commands.filter { "\"op\":\"focus\"" in it }
        assertTrue(focus.single().contains("\"block\":\"serve\""))
        assertFalse(keyboardVisible())
    }

    /** Tab A with [n] minimized floating panes whose long titles fill their capsules. */
    private fun minimizedOnA(n: Int): UiState {
        val shelved = (1..n).map { "m$it" }
        val a = tabs[0].copy(minimized = true, floating = shelved.map { FloatingLayer(it) }, minimizedBlocks = shelved,
            minimizedLayers = shelved.map { listOf(it) })
        return onA.copy(windows = listOf(a, tabs[1]),
            blocks = shelved.associateWith { BlockInfo(title = "alice@studio:~/projects/velo-android/$it", program = "/bin/zsh", glyph = "zsh") })
    }

    private fun capsule(n: Int) = tag("minimized-capsule-m$n")

    @Test fun fullScreenKeepsTheCaptionAndEndsTheCapsuleLineWithTheTabControls() {
        workspace(state = minimizedOnA(4), capsules = CapsuleCorner.TopLeft)
        val regular = tag("pane-caption").getBoundsInRoot()
        enter()
        val caption = tag("pane-caption").getBoundsInRoot()
        assertEquals((regular.bottom - regular.top).value, (caption.bottom - caption.top).value, .5f)
        val stage = tag("overview-stage").getBoundsInRoot()
        val controls = tag("full-screen-tab-controls").getBoundsInRoot()
        val first = capsule(1).getBoundsInRoot()
        assertEquals("one line", (first.top + first.bottom).value / 2, (controls.top + controls.bottom).value / 2, .5f)
        assertEquals("as far in as the capsules", (first.left - stage.left).value, (stage.right - controls.right).value, .5f)
        assertTrue("the capsules overflow", capsule(4).getUnclippedBoundsInRoot().right > controls.left)
        for (n in 1..4) assertTrue("capsule $n ends before the tab controls",
            capsule(n).getBoundsInRoot().right.value <= (controls.left - FullScreenControlsGap).value + .5f)
        settle(FullScreenControlsDelayMs.toLong() + 200L)
        tag("full-screen-tab-controls").assertDoesNotExist()
        assertEquals("the capsules stay when the tab controls hide", first, capsule(1).getBoundsInRoot())
    }

    @Test fun capsulesAtTheTopRightEndTheGapBeforeTheTabControls() {
        workspace(state = minimizedOnA(2), capsules = CapsuleCorner.TopRight)
        enter()
        val controls = tag("full-screen-tab-controls").getBoundsInRoot()
        val last = capsule(2).getBoundsInRoot()
        assertEquals((controls.left - FullScreenControlsGap).value, last.right.value, .5f)
        assertEquals((controls.top + controls.bottom).value / 2, (last.top + last.bottom).value / 2, .5f)
    }

    @Test fun anotherTabShowsTheTabControlsAgain() {
        workspace()
        enter()
        settle(FullScreenControlsDelayMs.toLong() + 200L)
        tag("full-screen-tab-controls").assertDoesNotExist()
        compose.runOnIdle { conn.publish(onB) }
        settle()
        tag("full-screen-tab-controls").assertIsDisplayed()
    }

    @Test fun theTabControlsStayWhileTheirMenuIsOpenAndHideAfterItCloses() {
        workspace()
        enter()
        click("full-screen-tab-controls")
        settle(FullScreenControlsDelayMs.toLong() + 200L)
        label(ExitTabFullScreen).assertIsDisplayed()
        tag("full-screen-tab-controls").assertIsDisplayed()
        back()
        label(ExitTabFullScreen).assertDoesNotExist()
        tag("full-screen-tab-controls").assertIsDisplayed()
        settle(FullScreenControlsDelayMs.toLong() + 200L)
        tag("full-screen-tab-controls").assertDoesNotExist()
        tag("rail").assertDoesNotExist()
    }
}
