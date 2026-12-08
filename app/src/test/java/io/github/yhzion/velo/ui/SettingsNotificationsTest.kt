package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A Tab move that has to scroll a control of Notifications settings in still says where focus went (#220): Compose UI
 * 1.13.0 sends no TYPE_VIEW_FOCUSED for a node wholly outside the page's view when it takes focus (its change-event
 * walk skips a node it kept no copy of, and an off-screen node is kept none), so TalkBack would say nothing for that
 * move. The page's [ScrollFocusSpeech] line says the row's name once the scroll shows it, while a move that needs no
 * scroll is left to Compose, which speaks it, so nothing is said twice. The canary of the Compose defect itself is
 * [io.github.yhzion.velo.OffscreenFocusEventTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class],
    instrumentedPackages = [CorePackage])
class SettingsNotificationsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private lateinit var host: FakeSettingsHost
    private lateinit var focus: FocusManager
    private lateinit var inputMode: InputModeManager
    private val scroll = ScrollState(0)
    private val page = PageScroll(scroll)

    /** What a screen reader says for each stop the moves can reach: its row's name, as the page would say it. */
    private fun names(): Map<String, String> {
        val names = mutableMapOf(
            "notifications-background-row" to "Show background notifications",
            "notifications-allow" to "Allow notifications",
            "notifications-android-settings" to "Open Android settings",
            "notifications-sounds-row" to "Play activity sounds",
            "notifications-volume-slider" to "Activity sound volume",
            "notifications-stay-connected-row" to "Stay connected in the background",
            "notifications-battery-row" to "Allow background running",
        )
        for (kind in PaneAlertKind.entries) {
            val id = alertTagId(kind)
            names["alert-$id-notification-row"] = if (kind == PaneAlertKind.Terminal) kind.label else "Background notification, ${kind.label}"
            names["alert-$id-sound-row"] = "Activity sound, ${kind.label}"
            if (host.settings.plays(kind)) names["alert-$id-sound-menu"] = "Sound: ${host.settings.soundFor(kind).name}"
        }
        return names
    }

    /** The line the live region carries, without the trailing marker that makes the same words a change again. */
    private fun said(): String = compose.onNodeWithTag("notifications-focus-speech", useUnmergedTree = true)
        .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }.trimEnd('\u200B')

    /** The test tag of the one input-focused stop. */
    private fun focusedTag(): String? = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
        .fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.TestTag)

    @Test fun `a move that has to scroll is said once, and one that needs no scroll is left to Compose`() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.setContent {
            host = remember { FakeSettingsHost(InstrumentationRegistry.getInstrumentation().targetContext) }
            focus = LocalFocusManager.current
            inputMode = LocalInputModeManager.current
            VeloTheme(UiSize.Medium) {
                Column(Modifier.fillMaxWidth().height(320.dp).pageScroll(page)) {
                    CompositionLocalProvider(LocalPageScroll provides page) { NotificationSettings(host) }
                }
            }
        }
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag("notifications-background-row").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("the first row has the focus", "notifications-background-row", focusedTag())
        val names = names()
        var lastSaid = said()
        assertEquals("nothing is said before any move", "", lastSaid)
        var scrolled = 0
        assertNotNull("the page has a view", page.view)
        val view = page.view!!.boundsInRoot()
        for (move in 1..12) {
            // Where every stop lies before the move, to know whether the one focus lands on was wholly off the page.
            val stops = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true)
                .fetchSemanticsNodes().associate { it.config.getOrNull(SemanticsProperties.TestTag) to (it.positionInRoot.y to it.size.height) }
            assertTrue("move $move moves", compose.runOnIdle { focus.moveFocus(FocusDirection.Next) })
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            val tag = focusedTag()
            assertNotNull("move $move leaves a stop focused", tag)
            val expected = names[tag]
            assertNotNull("move $move focused an unknown stop $tag", expected)
            val wasOff = stops[tag]?.let { (y, h) -> y >= view.bottom || y + h <= view.top } ?: true
            if (wasOff) {
                scrolled++
                assertEquals("move $move left $tag off the page and talks it in", expected, said())
                lastSaid = said()
            } else {
                assertEquals("move $move needs no scroll and is left to Compose", lastSaid, said())
            }
        }
        assertTrue("moves onto a stop off the page: $scrolled", scrolled >= 3)
    }
}