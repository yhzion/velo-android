package io.github.yhzion.velo

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A home-screen shortcut's opening through a recreated activity (#545, review of PR #555): the target the user chose
 * for a gone one and the time its attempt has waited are kept, and whether the launch is a shortcut's stays with it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HomeShortcutRestoreTest {
    private val compose = createComposeRule()
    // Robolectric resolves the compose rule's host activity only once it is registered.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /**
     * As MainActivity composes the gate: under `key(launches.generation)`, which counts the launches a running
     * activity took. A recreated activity makes new [PaneNotificationLaunches]: given the generation it saved, the
     * chosen target is found again; at a generation of its own (0, as before the fix) it is not.
     */
    private fun chosenAfterRecreation(restoreGeneration: Boolean): ShortcutProgress {
        val tester = StateRestorationTester(compose)
        val start = SystemClock.elapsedRealtime()
        val address = "velo-shortcut://open/remote:r1/session:a/window:gone"
        val gone = ShortcutTarget("remote:r1", "session:a", "window:gone")
        var launches by mutableStateOf(PaneNotificationLaunches())
        // Two launches in this activity: its generation is 2.
        launches.open("velo-shortcut://open/remote:r1/session:z", shortcut = true)
        launches.open(address, shortcut = true)
        var progress: ShortcutProgress? = null
        var choose: () -> Unit = {}
        tester.setContent {
            key(launches.generation) {
                // As homeShortcutGate keeps it.
                var p by rememberSaveable(address, stateSaver = shortcutProgressSaver) {
                    mutableStateOf(ShortcutProgress.start(gone, start, ShortcutProcess.id))
                }
                progress = p
                choose = { p = p.nextAttempt(start + 2_000, dials = 3, next = ShortcutTarget("remote:r1", "session:a", "window:b")) }
            }
        }
        compose.runOnIdle { choose() }
        compose.waitForIdle()
        assertEquals("window:b", progress!!.target!!.tab)
        // What onSaveInstanceState keeps, and what the new activity's onCreate restores.
        val saved = launches.generation
        compose.runOnIdle {
            launches = PaneNotificationLaunches().apply { restore(address, shortcut = true, generation = if (restoreGeneration) saved else 0) }
        }
        tester.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        return progress!!
    }

    @Test fun theChosenTargetAndItsTimeOutliveARecreatedActivity() {
        val restored = chosenAfterRecreation(restoreGeneration = true)
        // The same process: the choice, its attempt, its start and its first dial, as they were.
        assertEquals("window:b", restored.target!!.tab)
        assertEquals(1, restored.attempt)
        assertEquals(4L, restored.sinceDial)
    }

    @Test fun withoutItsGenerationARecreatedActivityLosesTheChoice() {
        // The fault the emulator showed (#555 review 5, after the first fix): the shortcut's own target again.
        val restored = chosenAfterRecreation(restoreGeneration = false)
        assertEquals("window:gone", restored.target!!.tab)
        assertEquals(0, restored.attempt)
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
