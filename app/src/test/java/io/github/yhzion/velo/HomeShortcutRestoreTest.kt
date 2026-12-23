package io.github.yhzion.velo

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A home-screen shortcut's opening through a recreated activity (#545, review of PR #555): the target the user chose
 * for a gone one and the time its attempt has waited are kept, and whether the launch is a shortcut's stays with it.
 *
 * The gate is the real one ([homeShortcutGate]), under `key(launches.generation)` as MainActivity composes it, and
 * the launches cross a [Bundle] as MainActivity's `onSaveInstanceState` and `onCreate` hand them over
 * ([PaneNotificationLaunches.saveTo], [PaneNotificationLaunches.restoreFrom]). MainActivity itself, which loads the
 * core, is not started: that it calls those two is read in its source, not tested.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class HomeShortcutRestoreTest {
    private val compose = createComposeRule()
    // Robolectric resolves the compose rule's host activity only once it is registered.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /**
     * Opens a shortcut to a gone tab, chooses another, and recreates the activity: its launches cross [Bundle] as
     * MainActivity saves them, less what [lose] takes out. Gives the target the gate opens afterwards.
     */
    private fun chosenAfterRecreation(lose: (Bundle) -> Unit = {}): ShortcutInput {
        val (app, remote) = appWithOneRemote(ApplicationProvider.getApplicationContext<Application>())
        try {
            val tester = StateRestorationTester(compose)
            val address = "velo-shortcut://open/${remote.id}/session:a/window:gone"
            val shortcutRules = RecordingShortcutRules({ ShortcutTarget(remote.id, "session:a", "window:gone") }) {
                if (it.target.tab == "window:gone") ShortcutOpening(ShortcutStep.TabGone, listOf(ShortcutChoice("session:a", "window:b")))
                else ShortcutOpening(ShortcutStep.Wait)
            }
            var launches by mutableStateOf(PaneNotificationLaunches())
            // Two launches in this activity: its generation is 2.
            launches.open("velo-shortcut://open/${remote.id}/session:z", kind = LaunchKind.Shortcut)
            launches.open(address, kind = LaunchKind.Shortcut)
            tester.setContent {
                VeloTheme(size = UiSize.Medium) {
                    key(launches.generation) {
                        launches.token?.let { token ->
                            homeShortcutGate(app, token, shortcutRules, leave = { launches.clear() }, reconnect = {}).notice?.invoke()
                        }
                    }
                }
            }
            compose.onNodeWithTag("shortcut-choice-0").performClick()
            compose.waitForIdle()
            assertEquals("window:b", shortcutRules.inputs.last().target.tab)
            // What onSaveInstanceState keeps, and what the new activity's onCreate restores from the same intent.
            val saved = Bundle().also { launches.saveTo(it, received = address) }
            lose(saved)
            compose.runOnIdle {
                launches = PaneNotificationLaunches().apply { restoreFrom(saved, received = address, receivedKind = LaunchKind.Shortcut) }
            }
            tester.emulateSavedInstanceStateRestore()
            compose.waitForIdle()
            return shortcutRules.inputs.last()
        } finally {
            app.destroy()
        }
    }

    @Test fun theChosenTargetAndItsTimeOutliveARecreatedActivity() {
        val restored = chosenAfterRecreation()
        // The same process: the choice, and the first dial it counts (a choice asks for none), as they were.
        assertEquals("window:b", restored.target.tab)
        assertEquals(0L, restored.sinceDial)
    }

    @Test fun withoutItsGenerationARecreatedActivityLosesTheChoice() {
        // The fault the emulator showed (#555 review 5, after the first fix): the shortcut's own target again.
        val restored = chosenAfterRecreation { it.remove("paneNotificationGeneration") }
        assertEquals("window:gone", restored.target.tab)
    }

    @Test fun aRestoredOpeningIsShownUnderItsGenerationAndANewLaunchOpensAbove() {
        val launches = PaneNotificationLaunches()
        launches.open("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Shortcut)
        launches.open("velo-shortcut://open/remote:r1/session:b", kind = LaunchKind.Shortcut)
        val saved = Bundle().also { launches.saveTo(it, received = "velo-shortcut://open/remote:r1/session:b") }
        // The same intent again: what the activity left, under its generation, and not a launch of its own.
        val again = PaneNotificationLaunches().apply { restoreFrom(saved, "velo-shortcut://open/remote:r1/session:b", receivedKind = LaunchKind.Shortcut) }
        assertEquals("velo-shortcut://open/remote:r1/session:b", again.token)
        assertEquals(LaunchKind.Shortcut, again.kind)
        assertEquals(2, again.generation)
        // A new notification over the restored task: it opens, one generation on, as a notification.
        val next = PaneNotificationLaunches().apply { restoreFrom(saved, "token-1", receivedKind = LaunchKind.Pane) }
        assertEquals("token-1", next.token)
        assertEquals(LaunchKind.Pane, next.kind)
        assertEquals(3, next.generation)
        // A cold start: no saved state.
        val cold = PaneNotificationLaunches().apply { restoreFrom(null, "velo-shortcut://open/remote:r1/session:a", receivedKind = LaunchKind.Shortcut) }
        assertEquals(1, cold.generation)
        assertEquals(LaunchKind.Shortcut, cold.kind)
    }

    @Test fun aLaunchWaitingBehindADraftIsSavedWithItsKind() {
        val launches = PaneNotificationLaunches()
        launches.open("token-1")
        launches.draftOpened()
        launches.open("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Shortcut)
        val saved = Bundle().also { launches.saveTo(it, received = "velo-shortcut://open/remote:r1/session:a") }
        val restored = PaneNotificationLaunches().apply { restoreFrom(saved, "velo-shortcut://open/remote:r1/session:a", receivedKind = LaunchKind.Shortcut) }
        assertEquals("velo-shortcut://open/remote:r1/session:a", restored.token)
        assertEquals(LaunchKind.Shortcut, restored.kind)
        assertEquals(1, restored.generation)
    }

    @Test fun aLaunchWaitingBehindADraftThatIsStillOpenGoesOnWaiting() {
        val launches = PaneNotificationLaunches()
        launches.open("token-1")
        launches.draftOpened()
        launches.open("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Shortcut)
        val saved = Bundle().also { launches.saveTo(it, received = "token-1") }
        // What was shown under the draft shows again, under its generation, and the launch opens once the draft closes.
        val restored = PaneNotificationLaunches().apply { restoreFrom(saved, "token-1", receivedKind = LaunchKind.Pane, drafting = true) }
        assertEquals("token-1", restored.token)
        assertEquals(LaunchKind.Pane, restored.kind)
        assertEquals(1, restored.generation)
        assertEquals("velo-shortcut://open/remote:r1/session:a", restored.pending)
        assertEquals(LaunchKind.Shortcut, restored.pendingKind)
        restored.draftClosed()
        assertEquals("velo-shortcut://open/remote:r1/session:a", restored.token)
        assertEquals(LaunchKind.Shortcut, restored.kind)
        assertEquals(2, restored.generation)
        // A new launch that brings the activity back waits too, in the place of the one before it.
        val brought = PaneNotificationLaunches().apply { restoreFrom(saved, "token-2", receivedKind = LaunchKind.Pane, drafting = true) }
        assertEquals("token-1", brought.token)
        assertEquals("token-2", brought.pending)
        assertEquals(LaunchKind.Pane, brought.pendingKind)
    }

    @Test fun whetherALaunchIsAShortcutIsKeptWithIt() {
        val launches = PaneNotificationLaunches()
        launches.open("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Shortcut)
        assertEquals(LaunchKind.Shortcut, launches.kind)
        // A notification's token is a token, whatever its text.
        launches.open("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Pane)
        assertEquals(LaunchKind.Pane, launches.kind)
        // Waiting behind a draft, each keeps its own kind.
        launches.draftOpened()
        launches.open("velo-shortcut://open/remote:r1/session:b", kind = LaunchKind.Shortcut)
        assertEquals(LaunchKind.Shortcut, launches.pendingKind)
        assertEquals(LaunchKind.Pane, launches.kind)
        launches.draftClosed()
        assertEquals("velo-shortcut://open/remote:r1/session:b", launches.token)
        assertEquals(LaunchKind.Shortcut, launches.kind)
        assertEquals(LaunchKind.Pane, launches.pendingKind)
        // An opening that ended keeps nothing: a recreated activity does not open it again.
        launches.clear()
        assertNull(launches.token)
        assertEquals(LaunchKind.Pane, launches.kind)
        launches.restore(null, kind = LaunchKind.Shortcut)
        assertEquals(LaunchKind.Pane, launches.kind)
        // A restored generation is kept, and the next launch counts on from it.
        launches.restore("velo-shortcut://open/remote:r1/session:a", kind = LaunchKind.Shortcut, generation = 7)
        assertEquals(7, launches.generation)
        launches.open("velo-shortcut://open/remote:r1/session:b", kind = LaunchKind.Shortcut)
        assertEquals(8, launches.generation)
    }

    @Test fun aTabLinksLaunchKeepsItsKindBehindADraftAndAcrossTheActivity() {
        val window = "window:00000000-0000-7000-8000-0000000000a1"
        val launches = PaneNotificationLaunches()
        launches.draftOpened()
        launches.open(window, kind = LaunchKind.RexTab)
        assertEquals(LaunchKind.RexTab, launches.pendingKind)
        assertEquals(LaunchKind.Pane, launches.kind)
        launches.draftClosed()
        assertEquals(LaunchKind.RexTab, launches.kind)
        val saved = Bundle().also { launches.saveTo(it, received = null) }
        val restored = PaneNotificationLaunches().apply { restoreFrom(saved, null, receivedKind = LaunchKind.RexTab) }
        assertEquals(window, restored.token)
        assertEquals(LaunchKind.RexTab, restored.kind)
    }
}
