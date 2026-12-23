package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.ShownText
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Interface › Closing › Confirm before closing (#1333): Automatic until the person picks another, beside Undo
 * Close lasts. Each pick is kept on this phone and no core hears it: the phone asks, not the server.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi")
class ConfirmCloseSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun option(choice: ConfirmClose) = compose.onNodeWithTag("workspace-confirm-close-${choice.saved}-option")
    private fun shown(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config
        .let { it.getOrNull(ShownText) ?: it[SemanticsProperties.Text].single().text }
    private fun open(choice: ConfirmClose) {
        compose.onNodeWithTag("workspace-confirm-close-menu").performScrollTo()
            .assertContentDescriptionEquals("Confirm before closing: ${choice.label}. $caption").performClick()
        compose.waitForIdle()
    }

    /** What Automatic spares, and that no close comes back without Undo Close: Never does not ask about those either. */
    private val caption = "Automatic closes idle shells at once. Without Undo Close, a close is final."

    @Test fun theRowOffersRexsChoicesAndKeepsEachPickOnThisPhone() {
        val pushed = mutableListOf<Pair<String, Any>>()
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value }
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Workspace))
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("workspace-confirm-close-row").performScrollTo()
        assertEquals("Confirm before closing", shown("workspace-confirm-close-label"))
        assertEquals(caption, shown("workspace-confirm-close-caption"))
        // It comes before Undo Close lasts, in one group: whether a close asks, then how long it can be undone.
        val undo = compose.onNodeWithTag("workspace-undo-close-row").getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithTag("workspace-confirm-close-row").getUnclippedBoundsInRoot().bottom <= undo.top)
        assertEquals("Closing", shown("workspace-undo-header"))

        assertEquals(ConfirmClose.Automatic, fake.settings.confirmClose)
        open(ConfirmClose.Automatic)
        for (choice in listOf(ConfirmClose.Never, ConfirmClose.Always, ConfirmClose.Automatic)) {
            option(choice).performScrollTo().assertContentDescriptionEquals(choice.label).performClick()
            compose.waitForIdle()
            assertEquals(choice, fake.settings.confirmClose)
            open(choice)
            for (other in ConfirmClose.entries) if (other == choice) option(other).assertIsSelected() else option(other).assertIsNotSelected()
        }
        // From the top: Never, Automatic, Always.
        val tops = ConfirmClose.entries.map { option(it).getUnclippedBoundsInRoot().top }
        assertEquals(listOf("Never", "Automatic", "Always"), ConfirmClose.entries.map { it.label })
        assertTrue(tops.toString(), tops.zipWithNext().all { (above, below) -> above < below })
        assertEquals(emptyList<Pair<String, Any>>(), pushed)
    }

    /** A narrow phone with the largest text: the name, the line under it and the choice each have their place, and the choice keeps every letter. */
    @Test fun nothingIsCutOnANarrowPhoneWithDoubledText() {
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            fake = remember { FakeSettingsHost(context) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                SettingsShellFrame(fake, fake, 320, rememberSettingsSession(SettingsRoute(SettingsCategory.Workspace)))
            }
        }
        for (choice in ConfirmClose.entries) {
            compose.runOnIdle { fake.settings.saveConfirmClose(choice) }
            compose.onNodeWithTag("workspace-confirm-close-menu").performScrollTo()
            val (row, label, below, menu) = listOf("row", "label", "caption", "menu").map { compose.bounds("workspace-confirm-close-$it") }
            assertTrue("$choice: $label over $below", label.bottom <= below.top)
            for (part in listOf(label, below, menu)) assertTrue("$choice: $part in $row", part.left >= row.left && part.right <= row.right && part.top >= row.top && part.bottom <= row.bottom)
            for (text in listOf(label, below)) assertTrue("$choice: $text and $menu", text.right <= menu.left || text.bottom <= menu.top)
            compose.onNodeWithTag("workspace-confirm-close-menu").assertHeightIsAtLeast(48.dp)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(choice.label) and hasAnyAncestor(hasTestTag("workspace-confirm-close-menu")), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val value = layouts.single()
            assertTrue("$choice is cut", value.multiParagraph.maxIntrinsicWidth <= value.size.width && value.getLineEnd(0, visibleEnd = true) == choice.label.length)
            assertEquals("$choice is on one line", 1, value.lineCount)
        }
    }
}
