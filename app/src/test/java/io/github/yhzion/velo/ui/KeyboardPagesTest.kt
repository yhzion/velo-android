package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.KeyCapColors
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyboardPagesTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val host = FakeSettingsHost(RuntimeEnvironment.getApplication())
    private val s = host.settings
    private val width = mutableStateOf(FoldedWidth)
    private lateinit var session: SettingsSession
    private fun show(fontScale: Float = 1f) {
        compose.setContent {
            session = rememberSettingsSession(SettingsRoute(SettingsCategory.Keyboard))
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                SettingsShellFrame(host, host, width.value, session, layered = false)
            }
        }
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    @Test fun theOverviewFitsTheCoverAndEachSummaryOpensItsOwnPage() {
        s.saveKeyBar(listOf("Esc"))
        show()
        val height = node("keyboard-content").getUnclippedBoundsInRoot().height
        println("Keyboard at 393dp Medium: $height")
        assertTrue("$height", height <= 600.dp)
        node("keyboard-keep-open-label").assertTextEquals("Open keyboard when a session connects")
        node("keyboard-keep-open-caption").assertTextEquals("The keyboard opens once per connection. You can still close it.")
        node("keyboard-macros-nav-value").assertTextEquals("None")
        node("keyboard-tap-gestures-nav-value").assertTextEquals("Off")
        node("keyboard-key-feel-nav-value").assertTextEquals("Haptics · Medium · Pebbles in hand")
        for (id in listOf("key-bar", "macros", "key-feel", "tap-gestures")) {
            val value = compose.textLayout("keyboard-$id-nav-value")
            assertEquals(1, value.lineCount)
            assertTrue("$id: ${value.multiParagraph.maxIntrinsicWidth} px in ${value.size.width} px",
                !value.isLineEllipsized(0) && value.multiParagraph.maxIntrinsicWidth <= value.size.width)
        }
        compose.runOnIdle {
            s.saveMacro(null, "M", "key Space")
            s.saveHaptics(false)
            s.saveKeySounds(false)
            s.saveTapGestures(true)
            s.saveDoubleTapKey(TapKey.Tab)
            s.saveTripleTapKey(TapKey.Enter)
        }
        node("keyboard-key-bar-nav-value").assertTextEquals("One row · 1 key")
        node("keyboard-macros-nav-value").assertTextEquals("1 saved")
        node("keyboard-key-feel-nav-value").assertTextEquals("Off")
        node("keyboard-tap-gestures-nav-value").assertTextEquals("2x Tab · 3x Enter")
        assertTrue(!compose.textLayout("keyboard-tap-gestures-nav-value").isLineEllipsized(0))
        for ((id, target) in mapOf("key-bar" to "bar-surface-row", "macros" to "create-macro-row",
            "key-feel" to "try-hint", "tap-gestures" to "enter-warning")) {
            node("keyboard-$target").assertDoesNotExist()
            node("keyboard-$id-nav-row").assertIsDisplayed().performClick()
            node("keyboard-$target").performScrollTo().assertIsDisplayed()
            node("keyboard-keep-open-row").assertDoesNotExist()
            compose.onRoot().pressEscape()
            node("keyboard-keep-open-row").assertIsDisplayed()
        }
    }

    @Test fun largeTextKeepsTheTitleAndOnlyEllipsizesAValueWiderThanItsOwnLine() {
        show(fontScale = 1.3f)
        val tag = "keyboard-key-feel-nav"
        fun titleFits() {
            val title = compose.textLayout("$tag-label")
            assertEquals(1, title.lineCount)
            assertTrue(!title.isLineEllipsized(0) && title.multiParagraph.maxIntrinsicWidth <= title.size.width)
        }
        titleFits()
        compose.runOnIdle { width.value = 320 }
        titleFits()
        val value = compose.textLayout("$tag-value")
        assertTrue(value.multiParagraph.maxIntrinsicWidth > value.size.width && value.isLineEllipsized(0))
        assertTrue(node("$tag-value").getUnclippedBoundsInRoot().top >= node("$tag-label").getUnclippedBoundsInRoot().bottom)
        compose.runOnIdle { width.value = UnfoldedWidth }
        titleFits()
        assertTrue(!compose.textLayout("$tag-value").isLineEllipsized(0))
    }

    @Test fun aMacroStepKeepsItsDraftAcrossBothFolds() {
        show()
        node("keyboard-macros-nav-row").performClick()
        node("keyboard-create-macro-row").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Name")
        compose.onNodeWithText("Add text").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("Draft")
        for (w in listOf(UnfoldedWidth, FoldedWidth)) {
            compose.runOnIdle { width.value = w }
            compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("macro-text-field")), true).assertTextContains("Draft")
        }
        node("macro-step-confirm").performClick()
        node("macro-editor-confirm").performClick()
        compose.runOnIdle { assertEquals("text Draft", s.macros.single().source) }
    }

    @Test fun tapDelayAndAnEmptyPairAreExplainedWhereTheyCanBeChanged() {
        s.saveDoubleTapKey(TapKey.None)
        s.saveTripleTapKey(TapKey.None)
        show()
        node("keyboard-tap-gestures-nav-row").performClick()
        node("keyboard-tap-gestures-caption").assertTextEquals("While tap gestures are on, a single tap waits briefly for another tap.")
        node("keyboard-no-taps").assertDoesNotExist()
        node("keyboard-tap-gestures-row").performClick()
        node("keyboard-no-taps").assertIsDisplayed()
        compose.runOnIdle { s.saveTripleTapKey(TapKey.Enter) }
        node("keyboard-no-taps").assertDoesNotExist()
        node("keyboard-enter-warning").assertIsDisplayed()
    }

    @Test fun changingLayoutOrResettingConsumesSplitBeforeItCanScrollToALaterGrid() {
        s.saveKeyBarGrid("Esc;Tab")
        host.keyLayoutRules.shown = UneditedKeyLayoutRules.halves(listOf("Esc", "Tab"))
        show()
        fun jump() {
            compose.runOnIdle { session.go(SettingsRoute(SettingsCategory.Keyboard, SettingsLevel.KeyBar, setting = SplitAgainRow)) }
            node("keyboard-split-again-button").assertIsDisplayed()
            assertEquals(SplitAgainRow, session.shown.tag)
        }
        jump()
        node("keyboard-layout-one-row").performClick()
        compose.runOnIdle { assertNull(session.shown.tag) }
        jump()
        node("keyboard-split-again-button").performClick()
        node("keyboard-reset-confirm").performClick()
        compose.runOnIdle {
            assertNull(s.keyBarGrid)
            assertNull(session.shown.tag)
            s.saveKeyBarGrid("Tab;Esc")
        }
        node("keyboard-split-again-button").assertExists()
        assertNull(session.shown.tag)
    }

    @Test @Config(qualifiers = "w820dp-h1088dp-420dpi")
    fun aDockableSidebarOnlyChangesTheHintWhenItCanChangeTheLayout() {
        s.saveKeyBar(listOf("Esc", "Tab", "Ctrl", "Alt", "Shift", "Up", "Left", "Down", "Right", "Home", "End", "Backspace"))
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides UneditedKeyLayoutRules(), LocalReorderRules provides FakeReorderRules()) {
                VeloTheme(UiSize.Medium) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { KeyboardSettings(s, host.typingSounds, SettingsLevel.KeyBar) }
                }
            }
        }
        node("keyboard-layout-caption").assertTextEquals("This screen uses one row.")
        compose.runOnIdle { s.saveSidebarDocked(true) }
        node("keyboard-layout-caption").assertTextEquals("This screen uses two rows with the sidebar beside the panes, one row with it closed.")
        node("keyboard-layout-two-rows").performClick()
        node("keyboard-grid-width-note").assertDoesNotExist()
        val beside = node("keyboard-key-grid-strip").fetchSemanticsNode().size.width
        compose.runOnIdle { s.saveSidebarDocked(false) }
        val closed = node("keyboard-key-grid-strip").fetchSemanticsNode().size.width
        assertTrue("Two rows use the narrower bar: $beside vs $closed", beside < closed)
        compose.runOnIdle { s.saveSidebarDocked(true) }
        compose.runOnIdle { s.saveKeyBar(listOf("Esc")) }
        node("keyboard-layout-caption").assertTextEquals("This screen uses one row.")
    }

    @Test fun smallChipsKeepTheirSizeAndTheirOpaqueFaceInsideTheAccentRing() {
        s.saveKeyBar(listOf("Esc"))
        compose.setContent {
            CompositionLocalProvider(LocalKeyLayoutRules provides host.keyLayoutRules, LocalReorderRules provides FakeReorderRules()) {
                VeloTheme(UiSize.Small) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { KeyboardSettings(s, host.typingSounds, SettingsLevel.KeyBar) }
                }
            }
        }
        node("keyboard-joystick-warning").assertExists()
        val chip = node("keyboard-chip-esc").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        val image = compose.onRoot().captureToImage().toPixelMap()
        val bounds = chip.fetchSemanticsNode().boundsInRoot
        val x = bounds.left.toInt()
        val y = bounds.center.y.toInt()
        for (offset in 1..4) assertEquals(Color(0xFF63A2F6), image[x - offset, y])
        val face = chip.captureToImage().toPixelMap()
        compose.runOnIdle { s.saveKeyBar(listOf(ArrowsKey)) }
        node("keyboard-joystick-warning").assertDoesNotExist()
        val plain = chip.captureToImage().toPixelMap()
        for (i in face.width / 4 until face.width * 3 / 4) assertEquals(plain[i, face.height / 2], face[i, face.height / 2])
        for (tone in listOf(KeyCapColors.escape, KeyCapColors.modifier, KeyCapColors.navigation, KeyCapColors.base)) {
            for (color in listOf(tone.faceTop, tone.faceBottom)) {
                val a = color.luminance() + 0.05f
                val b = tone.legend.luminance() + 0.05f
                assertTrue(maxOf(a, b) / minOf(a, b) >= 4.5f)
            }
        }
    }
}
