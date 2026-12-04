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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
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
            launches.open("velo-shortcut://open/${remote.id}/session:z", shortcut = true)
            launches.open(address, shortcut = true)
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
                launches = PaneNotificationLaunches().apply { restoreFrom(saved, received = address, receivedShortcut = true) }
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
        launches.open("velo-shortcut://open/remote:r1/session:a", shortcut = true)
        launches.open("velo-shortcut://open/remote:r1/session:b", shortcut = true)
        val saved = Bundle().also { launches.saveTo(it, received = "velo-shortcut://open/remote:r1/session:b") }
        // The same intent again: what the activity left, under its generation, and not a launch of its own.
        val again = PaneNotificationLaunches().apply { restoreFrom(saved, "velo-shortcut://open/remote:r1/session:b", receivedShortcut = true) }
        assertEquals("velo-shortcut://open/remote:r1/session:b", again.token)
        assertTrue(again.shortcut)
        assertEquals(2, again.generation)
        // A new notification over the restored task: it opens, one generation on, as a notification.
        val next = PaneNotificationLaunches().apply { restoreFrom(saved, "token-1", receivedShortcut = false) }
        assertEquals("token-1", next.token)
        assertFalse(next.shortcut)
        assertEquals(3, next.generation)
        // A cold start: no saved state.
        val cold = PaneNotificationLaunches().apply { restoreFrom(null, "velo-shortcut://open/remote:r1/session:a", receivedShortcut = true) }
        assertEquals(1, cold.generation)
        assertTrue(cold.shortcut)
    }

    @Test fun aLaunchWaitingBehindADraftIsSavedWithItsKind() {
        val launches = PaneNotificationLaunches()
        launches.open("token-1")
        launches.draftOpened()
        launches.open("velo-shortcut://open/remote:r1/session:a", shortcut = true)
        val saved = Bundle().also { launches.saveTo(it, received = "velo-shortcut://open/remote:r1/session:a") }
        val restored = PaneNotificationLaunches().apply { restoreFrom(saved, "velo-shortcut://open/remote:r1/session:a", receivedShortcut = true) }
        assertEquals("velo-shortcut://open/remote:r1/session:a", restored.token)
        assertTrue(restored.shortcut)
        assertEquals(1, restored.generation)
    }

    @Test fun whetherALaunchIsAShortcutIsKeptWithIt() {
        val launches = PaneNotificationLaunches()
        launches.open("velo-shortcut://open/remote:r1/session:a", shortcut = true)
        assertTrue(launches.shortcut)
        // A notification's token is a token, whatever its text.
        launches.open("velo-shortcut://open/remote:r1/session:a", shortcut = false)
        assertFalse(launches.shortcut)
        // Waiting behind a draft, each keeps its own kind.
        launches.draftOpened()
        launches.open("velo-shortcut://open/remote:r1/session:b", shortcut = true)
        assertTrue(launches.pendingShortcut)
        assertFalse(launches.shortcut)
        launches.draftClosed()
        assertEquals("velo-shortcut://open/remote:r1/session:b", launches.token)
        assertTrue(launches.shortcut)
        assertFalse(launches.pendingShortcut)
        // An opening that ended keeps nothing: a recreated activity does not open it again.
        launches.clear()
        assertNull(launches.token)
        assertFalse(launches.shortcut)
        launches.restore(null, shortcut = true)
        assertFalse(launches.shortcut)
        // A restored generation is kept, and the next launch counts on from it.
        launches.restore("velo-shortcut://open/remote:r1/session:a", shortcut = true, generation = 7)
        assertEquals(7, launches.generation)
        launches.open("velo-shortcut://open/remote:r1/session:b", shortcut = true)
        assertEquals(8, launches.generation)
    }
}
