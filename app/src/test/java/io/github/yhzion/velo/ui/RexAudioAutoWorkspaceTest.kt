package io.github.yhzion.velo.ui

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.time.Duration
import org.junit.Before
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

/**
 * The workspace itself opens Rex audio for the shown session and asks for this phone's microphone there (#1276), for a
 * person who turned the switches on (#1289).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexAudioAutoWorkspaceTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Before
    fun reset() {
        ShadowVeloCore.resetRex()
    }

    @After
    fun noStreamsRemain() {
        // A worker of this test that has not entered its block yet would enter it in the next test's stand-ins.
        val end = System.currentTimeMillis() + 15_000
        while (!ShadowVeloCore.settled() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        ShadowVeloCore.commands.clear()
    }

    /**
     * Runs [test] with the workspace of a connected remote on screen, whose server has the control API [revision]. Both
     * switches are on, or with [switchesOn] false the settings are untouched, as on a fresh install. While [drawn] is
     * false the workspace is out of the composition, as when MainActivity draws the Tailscale screen in its place.
     */
    private fun inWorkspace(
        revision: Long = 57,
        switchesOn: Boolean = true,
        drawn: State<Boolean> = mutableStateOf(true),
        test: (AppController, HostConnection) -> Unit
    ) {
        val app = AppController(
            ApplicationProvider.getApplicationContext<Application>(),
            FakeRailRules(),
            FakeRailTapJudges()::make,
            FakeRailShake(),
            FakeKeySoundCore(),
            FakeGlobalTabRules()
        )
        try {
            if (switchesOn) {
                app.settings.saveOfferSpeaker(true)
                app.settings.saveOfferMicrophone(true)
            }
            app.addRemote("one", "https://one.example.ts.net")
            val remote = app.rows.single()
            val conn = checkNotNull(app.connectionOf(remote))
            app.activate(remote.url)
            conn.publish(
                UiState(
                    status = "connected", server = "one", session = "s", window = "w", focused = "b",
                    sessions = listOf(SessionInfo("s", "build")),
                    windows = listOf(WindowInfo("w", layout = LayoutNode(block = "b"))),
                    blocks = mapOf("b" to BlockInfo(program = "zsh")), controlApiRevision = revision,
                )
            )
            app.resumedActivities = 1
            compose.setContent {
                val ctx = LocalContext.current
                // The activity owns these two: they outlast the workspace.
                val input = remember { TerminalInputView(ctx) }
                val launches = remember { PaneNotificationLaunches() }
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalRemoteTapRules provides FakeRemoteTapRules(),
                    LocalPaneMoveRules provides fakeEvenPaneRects(),
                    LocalReorderRules provides FakeReorderRules(),
                    LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
                ) {
                    VeloTheme(UiSize.Medium) {
                        if (drawn.value) Workspace(
                            app,
                            conn,
                            input,
                            FoldInfo(),
                            null,
                            launches,
                            settingsOpen = false,
                            onSettings = {},
                            onTailscale = {})
                    }
                }
            }
            test(app, conn)
        } finally {
            app.destroy()
        }
    }

    /** The remote keeps each audio stream open until this phone ends it. */
    private fun holdStreams() {
        ShadowVeloCore.rexHold = { _, request ->
            request.contains("\"action\":\"speaker\"") || request.contains("\"action\":\"microphone\"")
        }
    }

    /** A program on the remote records from Rex Microphone, and none plays. */
    private fun recordOnRemote() {
        ShadowVeloCore.rexStatus = { token ->
            val microphone = ShadowVeloCore.rexRuns.any { it.first == token && it.third.contains("microphone") }
            if (microphone) """{"ready":true,"active":true}""" else """{"ready":true}"""
        }
    }

    /** Sound arrives from the remote. */
    private fun soundFromRemote() {
        ShadowVeloCore.rexPcmAnswer = { capture, data -> if (capture) 0 else { data.fill(7); 3840 } }
    }

    private fun pass(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun waitFor(condition: () -> Boolean) = compose.waitUntil(10_000) {
        pass(200)
        condition()
    }

    private fun shown(node: SemanticsMatcher): Boolean =
        compose.onAllNodes(node).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun shown(text: String): Boolean = shown(hasText(text))

    /** Opens the Rex Audio page as a person does: the sidebar, the command palette, Rex Blocks…, then Rex Audio…. */
    private fun openRexAudioPage() {
        compose.onNodeWithTag("rail-sidebar").performClick()
        waitFor { shown(hasTestTag("command-palette-button")) }
        compose.onNodeWithTag("command-palette-button").performClick()
        val search = hasSetTextAction() and hasContentDescription("Command Palette")
        waitFor { shown(search) }
        // The palette draws only the rows that fit: the typed words bring this one up.
        compose.onNode(search).performTextInput("Rex Blocks")
        waitFor { shown("Rex Blocks…") }
        compose.onNodeWithText("Rex Blocks…").performClick()
        // The page is listed once the remote has answered what it offers.
        waitFor { shown("Rex Audio…") }
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        waitFor { shown("Start speaker") }
    }

    /** How many streams of [device], "speaker" or "microphone", this phone opened. */
    private fun starts(device: String) = ShadowVeloCore.rexRuns.count { it.third.contains("\"action\":\"$device\"") }

    /** Whether a timer of the audio service or of one of its streams waits to run. Velo has other timers too, such as the key sounds'. */
    private fun audioTimerWaits(): Boolean {
        var waits = false
        Looper.getMainLooper().dump({ line -> if ("rexAudioTick" in line || "RexAudioRun" in line) waits = true }, "")
        return waits
    }

    @Test
    fun aProgramRecordingOnTheRemoteAsksForThisPhonesMicrophoneInTheWorkspace() {
        holdStreams()
        recordOnRemote()
        inWorkspace { _, _ ->
            waitFor { shown("Send microphone?") }
            compose.onNodeWithText("Send microphone?").assertExists()
            compose.onNodeWithText("Send microphone").assertExists()
        }
    }

    @Test
    fun aProgramPlayingOnTheRemoteAsksForThisPhonesSpeakerInTheWorkspace() {
        holdStreams()
        // The remote says no program plays: sound arriving is what tells this phone a program is playing.
        ShadowVeloCore.rexStatus = { """{"ready":true}""" }
        soundFromRemote()
        inWorkspace { _, _ ->
            waitFor { shown("Play sound?") }
            compose.onNodeWithText("Play sound?").assertExists()
            compose.onNodeWithText("Play sound").assertExists()
            compose.onNodeWithText("Send microphone?").assertDoesNotExist()
        }
    }

    @Test
    fun aNoHoldsWhenTheWorkspaceIsBuiltAgain() {
        holdStreams()
        ShadowVeloCore.rexStatus = { """{"ready":true}""" }
        soundFromRemote()
        val drawn = mutableStateOf(true)
        inWorkspace(drawn = drawn) { app, _ ->
            waitFor { shown("Play sound?") && starts("microphone") == 1 }
            compose.onNodeWithText("Cancel").performClick()
            // The no ends the speaker's stream alone.
            waitFor { ShadowVeloCore.rexRunning.size == 1 }
            assertEquals(1, starts("speaker"))
            assertEquals(1, starts("microphone"))

            // The workspace leaves, and the microphone's stream ends with it.
            drawn.value = false
            waitFor { ShadowVeloCore.rexRunning.isEmpty() }

            // The new workspace serves the microphone again. Sound still arrives, and the no still holds.
            drawn.value = true
            waitFor { starts("microphone") == 2 }
            pass(2_000)
            compose.waitForIdle()
            assertEquals(1, starts("speaker"))
            assertFalse(shown("Play sound?"))

            // Only the no kept this workspace from asking: the switch turned off and on forgets it, and the question comes.
            app.settings.saveOfferSpeaker(false)
            app.settings.saveOfferSpeaker(true)
            waitFor { shown("Play sound?") }
            assertEquals(2, starts("speaker"))
        }
    }

    @Test
    fun aFreshInstallServesNoAudioAndAsksNothing() {
        holdStreams()
        // Programs on the remote record and play sound at once.
        ShadowVeloCore.rexStatus = { """{"ready":true,"active":true}""" }
        soundFromRemote()
        inWorkspace(switchesOn = false) { _, _ ->
            compose.waitForIdle()
            pass(2_000)
            // With nothing to serve, the service's timer does not wake the main thread.
            assertFalse(audioTimerWaits())
            assertEquals(0, ShadowVeloCore.rexRuns.size)
            assertFalse(shown("Play sound?"))
            assertFalse(shown("Send microphone?"))
        }
    }

    @Test
    fun aSwitchOpensTheStreamOfItsOwnDeviceOnScreenAndEndsItWhenTurnedOff() {
        holdStreams()
        ShadowVeloCore.rexStatus = { """{"ready":true}""" }
        inWorkspace(switchesOn = false) { app, _ ->
            compose.waitForIdle()
            pass(2_000)
            assertEquals(0, ShadowVeloCore.rexRuns.size)
            val switches = listOf<Pair<String, (Boolean) -> Unit>>(
                "speaker" to { on -> app.settings.saveOfferSpeaker(on) },
                "microphone" to { on -> app.settings.saveOfferMicrophone(on) },
            )
            for ((device, turn) in switches) {
                val before = ShadowVeloCore.rexRuns.size
                turn(true)
                compose.waitForIdle()
                waitFor { starts(device) == 1 }
                pass(2_000)
                // The other device's switch is off: this stream is the only one opened.
                assertEquals(before + 1, ShadowVeloCore.rexRuns.size)
                assertEquals(1, ShadowVeloCore.rexRunning.size)
                assertTrue(audioTimerWaits())

                turn(false)
                waitFor { ShadowVeloCore.rexRunning.isEmpty() }
                // Once the stream's end is read, the timer rests again and opens no other.
                waitFor { !audioTimerWaits() }
                assertEquals(before + 1, ShadowVeloCore.rexRuns.size)
            }
        }
    }

    @Test
    fun aSpeakerStartedByHandWakesTheRestingTimerThatTellsWhoTookItOver() {
        holdStreams()
        ShadowVeloCore.rexReply = { _, request -> if (request.contains("catalog")) """{"speaker":true}""" else null }
        // The remote never says it is ready, so the stream opens no audio device of the phone.
        ShadowVeloCore.rexStatus = { """{"ready":false}""" }
        inWorkspace(switchesOn = false) { _, conn ->
            openRexAudioPage()
            pass(2_000)
            // Both switches are off and no stream is open yet.
            assertEquals(0, starts("speaker"))
            assertFalse(audioTimerWaits())

            compose.onNodeWithText("Start speaker").performScrollTo().performClick()
            waitFor { starts("speaker") == 1 }
            compose.waitForIdle()
            pass(2_000)
            assertEquals(1, ShadowVeloCore.rexRunning.size)
            assertTrue(audioTimerWaits())

            // Another client takes the block, and the remote ends the stream.
            val token = ShadowVeloCore.rexRuns.single { it.third.contains("\"action\":\"speaker\"") }.first
            waitFor { ShadowVeloCore.holds(token) }
            ShadowVeloCore.endRexHolds("""{"code":"NotOwner"}""")
            waitFor { conn.error != null }
            // With its switch off the speaker is not served again, so the notice does not say that it will be.
            assertEquals("Another device took over Rex Speaker on one.", conn.error)
            waitFor { !audioTimerWaits() }
            pass(2_000)
            assertFalse(audioTimerWaits())
            assertEquals(1, starts("speaker"))
        }
    }

    @Test
    fun anOlderServerGetsNoAutomaticAudioStreams() {
        holdStreams()
        inWorkspace(revision = 39) { _, _ ->
            pass(600)
            compose.waitForIdle()
            assertEquals(0, starts("speaker"))
            assertEquals(0, starts("microphone"))
            assertFalse(shown("Send microphone?"))
        }
    }

    @Test
    fun theServiceRestartsWhenVeloComesBackToItsScreen() {
        holdStreams()
        recordOnRemote()
        inWorkspace { app, _ ->
            waitFor { shown("Send microphone?") }
            val streams = ShadowVeloCore.rexRuns.size
            assertEquals(2, streams)

            // Velo leaves the screen: its streams end, and nothing is opened while it is away.
            app.resumedActivities = 0
            val lifecycle = compose.activity.lifecycle as LifecycleRegistry
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            waitFor { ShadowVeloCore.rexRunning.isEmpty() }
            pass(2_000)
            assertEquals(streams, ShadowVeloCore.rexRuns.size)
            // The service's own timer rests as well: nothing of it is left waiting to wake the main thread.
            assertFalse(audioTimerWaits())

            // Velo comes back: the streams open again, and the question with them.
            app.resumedActivities = 1
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            waitFor { shown("Send microphone?") }
            assertEquals(streams + 2, ShadowVeloCore.rexRuns.size)
        }
    }

    @Test
    fun aDeviceAnotherClientHeldIsAskedForAgainWhenVeloComesBack() {
        // The remote ends the speaker stream at once: another client holds that block.
        ShadowVeloCore.rexHold = { _, request -> request.contains("\"action\":\"microphone\"") }
        ShadowVeloCore.rexReply = { _, request ->
            if (request.contains("\"action\":\"speaker\"")) """{"code":"NotOwner"}""" else null
        }
        inWorkspace { app, conn ->
            waitFor { starts("speaker") == 1 }
            // The refusal comes from the stream's worker, in real time: the clock below does not wait for it.
            waitFor { conn.error != null }
            // In the same session the block is not taken back, however long passes.
            pass(2_000)
            assertEquals(1, starts("speaker"))

            // Velo leaves the screen and comes back: the speaker is asked for again.
            val lifecycle = compose.activity.lifecycle as LifecycleRegistry
            app.resumedActivities = 0
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            pass(1_000)
            // Away or not, the block is not taken back in this session, and the person was told who holds it.
            assertEquals(1, starts("speaker"))
            assertEquals("Another device took over Rex Speaker on one. Velo serves it again when you come back or switch session.", conn.error)
            app.resumedActivities = 1
            lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            waitFor { starts("speaker") == 2 }
            assertEquals(2, starts("speaker"))
        }
    }
}
