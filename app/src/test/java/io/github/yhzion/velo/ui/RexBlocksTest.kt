package io.github.yhzion.velo.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RexBlocksTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val asks = CopyOnWriteArrayList<String>()
    private var active = true
    private var closed = 0
    private val forwarded = CopyOnWriteArrayList<String>()

    /** What the dialog draws, the pane the tab draws in focus, and what Split Auto finds beside it, with each pane measured. */
    private val shownState = mutableStateOf(UiState())
    private val beside = mutableStateOf<String?>(null)
    private var room: suspend (String) -> SplitRoom = { SplitRoom(PaneSplit.Right, null) }
    private val measured = CopyOnWriteArrayList<String>()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun start() = reset()

    @After
    fun reset() {
        active = true
        closed = 0
        asks.clear()
        forwarded.clear()
        ShadowVeloCore.commands.clear()
        ShadowVeloCore.forwardsClosed.clear()
        ShadowVeloCore.resetRex()
    }

    private fun uiState(focused: String? = null, blocks: Map<String, BlockInfo> = emptyMap()) = UiState(
        status = "connected",
        session = "s",
        sessions = listOf(SessionInfo("s", "Project")),
        focused = focused,
        blocks = blocks,
    )

    private fun open(
        catalog: String,
        shown: UiState = uiState(),
        hold: ((String, String) -> Boolean)? = null,
        beside: String? = shown.focused,
    ) {
        shownState.value = shown
        this.beside.value = beside
        ShadowVeloCore.rexReply = { session, request ->
            asks += "$session:$request"
            if (request.contains("catalog")) catalog else """{"code":"ServerRefused"}"""
        }
        if (hold != null) {
            ShadowVeloCore.rexHold = { session: String, request: String ->
                val held = hold(session, request)
                if (held) asks += "$session:$request"
                held
            }
        } else ShadowVeloCore.rexHold = null
        compose.setContent {
            activity = LocalContext.current.activity()
            val conn = rememberFakeConnection(shownState.value)
            VeloTheme {
                if (conn.connected) {
                    val panel = remember(conn) { RexPanel(conn, "s", "Laptop") { active } }
                    val audio = remember(conn) { RexAudioRuns(conn, activity.applicationContext) }
                    RexBlocks(panel, audio, this.beside.value, { room(it) }, { closed++ }, { forwarded += it })
                }
            }
        }
        waitFor("Laptop · Project")
        // The catalog is answered on a worker thread: the dialog says it is checking until the reply is drawn, and
        // no test demands an item's label before then.
        compose.waitUntil(10000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText("Checking this server…").fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isEmpty()
        }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
                .isNotEmpty()
        }
    }

    /**
     * Waits until all but [running] runs have ended and their answers were taken on the main thread. The stand-in for the
     * core drops a run while its worker still has to post the answer, so the worker's thread must have ended too: a busy
     * machine can stop it in between. No clock moves here but the main thread's own.
     */
    private fun answered(running: Int = 0, runs: Int? = null) {
        compose.waitUntil(10000) {
            val workers = Thread.getAllStackTraces().keys.count { it.name == "rex-block" }
            val ended = workers == running && ShadowVeloCore.rexRunning.size == running && (runs == null || ShadowVeloCore.rexRuns.size == runs)
            shadowOf(Looper.getMainLooper()).idle()
            ended
        }
    }

    @Test
    fun aSpeakerOnlyHostOffersNoCaptureAndStartSpeakerSendsTheServerRequestRatherThanPlayback() {
        open("""{"speaker":true,"foreign":true}""")
        waitFor("Rex Audio…")
        compose.onNodeWithText("File Browser…").assertDoesNotExist()
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start microphone").assertDoesNotExist()
        compose.onNodeWithText("Start speaker").assertIsEnabled()
        assertEquals(1, asks.size)
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        // A server that offers no microphone takes nothing from this phone, so nobody is warned of what it may hear.
        compose.onAllNodesWithText("Anyone recording", substring = true).assertCountEquals(0)
        compose.onNodeWithText("The speaker keeps playing after you leave this page. Stop it here or from the command palette.")
            .assertExists()
        waitFor("server refused")
        assertEquals("s:{\"action\":\"speaker\"}", asks.last())
        assertEquals(emptyList<String>(), ShadowVeloCore.rexPcm)
    }

    /** The server's own sound comes along while its default output is Rex Speaker (#1268): the page says so beside the start. */
    @Test
    fun theAudioPageSaysThatOtherSoundOfTheRemoteMayComeOutHereOnlyWhereItOffersASpeaker() {
        val said = "While the speaker is on, other sound the remote plays may also come out here."
        open("""{"speaker":true,"microphone":true}""")
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText(said).assertExists()
        // A page whose scope was replaced starts nothing, and says nothing of what a start does.
        ShadowVeloCore.rexScope += 1
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        waitFor("The connection changed.")
        compose.onNodeWithText(said).assertDoesNotExist()
    }

    @Test
    fun theAudioPageOfAServerWithoutASpeakerSaysNothingOfItsSound() {
        open("""{"microphone":true}""")
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start microphone").assertExists()
        compose.onAllNodesWithText("other sound the remote plays", substring = true).assertCountEquals(0)
    }

    @Test
    fun aSpeakerStoppedWhileItConnectsReleasesItsWorkerAndLeavingThePageKeepsItRunning() {
        open("""{"speaker":true}""", hold = { _, request -> "\"action\":\"speaker\"" in request })
        // Speaker only and never ready: no device opens, so no PCM moves and nothing asks for the microphone.
        ShadowVeloCore.rexStatus = { _ -> """{"ready":false}""" }
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start microphone").assertDoesNotExist()
        // An explicit start: the fake host holds the worker as a service while the status stays not ready.
        fun startSpeaker(runs: Int) {
            compose.onNodeWithText("Start speaker").performScrollTo().performClick()
            waitFor("Connecting to Rex speaker…")
            compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.rexRuns.size == runs }
            assertEquals(1, ShadowVeloCore.rexRunning.size)
            compose.onNodeWithText("Stop speaker").assertIsEnabled()
            compose.onNodeWithText("Stop all").assertIsEnabled()
        }

        // The native worker returned (rexRunning), not only given up its token: nothing starts again by itself.
        fun released(runs: Int) {
            answered(runs = runs)
        }

        fun quiet() {
            compose.waitForIdle()
            compose.onNodeWithText("Connecting to Rex speaker…").assertDoesNotExist()
            compose.onNodeWithText("Stop all").assertIsNotEnabled()
            assertEquals(emptyList<String>(), ShadowVeloCore.rexPcm)
        }
        startSpeaker(2)
        compose.onNodeWithText("Stop speaker").performScrollTo().performClick()
        released(2)
        waitFor("Start speaker")
        quiet()
        assertEquals(2, ShadowVeloCore.rexRuns.size)
        startSpeaker(3)
        // Leaving the page leaves the stream running: it belongs to the connection, not to the dialog.
        compose.onNodeWithText("Back").performClick()
        waitFor("Rex Blocks")
        compose.waitForIdle()
        assertEquals(1, ShadowVeloCore.rexRunning.size)
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        waitFor("Stop speaker")
        compose.onNodeWithText("Stop all").assertIsEnabled()
        compose.onNodeWithText("Stop speaker").performScrollTo().performClick()
        released(3)
        waitFor("Start speaker")
        compose.onNodeWithText("Stopped.").assertExists()
        quiet()
        assertEquals(3, ShadowVeloCore.rexRuns.size)
        assertEquals(listOf("s:{\"action\":\"speaker\"}", "s:{\"action\":\"speaker\"}"), asks.drop(1))
        assertEquals(3, asks.size)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun leavingThePageStopsTheMicrophoneAndKeepsTheSpeaker() {
        open(
            """{"microphone":true,"speaker":true}""",
            hold = { _, request -> "\"action\":\"microphone\"" in request || "\"action\":\"speaker\"" in request },
        )
        // Never ready: no device opens, so nothing is recorded or played.
        ShadowVeloCore.rexStatus = { _ -> """{"ready":false}""" }
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start microphone").performScrollTo().performClick()
        waitFor("Connecting to Rex microphone…")
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        waitFor("Connecting to Rex speaker…")
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.rexRunning.size == 2 }
        // The page goes: the microphone stops with it, the speaker goes on.
        compose.onNodeWithText("Back").performClick()
        waitFor("Rex Blocks")
        answered(running = 1)
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        waitFor("Stop speaker")
        compose.onNodeWithText("Start microphone").assertIsEnabled()
        compose.onNodeWithText("Stop speaker").performScrollTo().performClick()
        answered()
        assertEquals(3, ShadowVeloCore.rexRuns.size)
    }

    @Test
    fun aBrowserCannotOpenOnAReplacementConnection() {
        open("""{"browser":true}""")
        waitFor("File Browser…")
        compose.onNodeWithText("File Browser…").performScrollTo().performClick()
        compose.onNodeWithText("Open").assertIsEnabled()
        // A live page says how to browse, and where Enter is.
        compose.onNodeWithText(
            "Browse with the arrow keys and Enter. Enter is on the on-screen keyboard. Open it with the keyboard icon at the bottom of the right rail."
        ).assertExists()
        active = false
        compose.onNodeWithText("Open").performClick()
        waitFor("connection changed")
        assertEquals(1, asks.size)
    }

    @Test
    fun anAudioBlockWithNoSourceIsToldOfTheDevice() {
        assertEquals(
            "The remote audio device isn't ready. Check the audio driver on the remote.",
            rexFailure("NoDevice")
        )
        assertEquals(
            "The remote audio device isn't ready. Check the audio driver on the remote.",
            rexFailure("NoSource")
        )
    }

    @Test
    fun anIncompleteArchiveIsSaidInWordsThatTellWhatWasSaved() {
        assertEquals("The remote sent an incomplete archive. Nothing was saved. Try again.", rexFailure("Incomplete"))
        assertEquals("Choose up to 256 items and 8 MiB in all.", rexFailure("TooLarge"))
    }

    @Test
    fun aBusyServiceIsNotBlamedOnAnotherClient() {
        // Busy is also what the core answers while this phone's own run closes its block, or while another of its
        // uploads uses the connection: the sentence has to be true of both.
        assertEquals("This service is busy. Wait a moment, or stop it on the client that holds it.", rexFailure("Busy"))
    }

    @Test
    fun reverseNeedsTwoLocalPortNumbersAndDoesNotAcceptAnAddress() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[0].performTextInput("8080")
        ports[1].performTextInput("localhost:22")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        ports[1].performTextReplacement("65536")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        ports[1].performTextReplacement("9090")
        compose.onNodeWithText("Start").assertIsEnabled()
        compose.onNodeWithText("Remote 127.0.0.1:8080 → phone 127.0.0.1:9090").assertExists()
        assertEquals(1, asks.size)
    }

    @Test
    fun aReverseForwardWithNoPortsSaysWhatIsMissing() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        waitFor("Enter the remote port and the port on this phone.")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[1].performTextInput("9090")
        waitFor("Enter the remote port.")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        ports[1].performTextReplacement("")
        waitFor("Enter the remote port and the port on this phone.")
        ports[0].performTextInput("8080")
        waitFor("Enter the port on this phone.")
        compose.onNodeWithText("Start").assertIsNotEnabled()
        ports[1].performTextInput("9090")
        compose.onAllNodesWithText("Enter the port on this phone.").assertCountEquals(0)
        compose.onAllNodesWithText("Enter the remote port.").assertCountEquals(0)
        compose.onNodeWithText("Start").assertIsEnabled()
    }

    @Test
    fun aSingleDownloadNeverExpandsAGlobOrNamesTheRoot() {
        for (path in listOf(
            "/",
            "~/",
            "~",
            "relative/file",
            "/folder/*",
            "~/a?",
            "/a[b]",
            "/dir/..",
            "/dir/.",
            "/dir/\nfile",
            "/dir/a\\b"
        )) {
            assertFalse(path, receivePath(path))
        }
        assertTrue(receivePath("~/a b/notes.txt"))
        assertTrue(receivePath("/reports"))
    }

    @Test
    fun newShellUsesTheExistingNewWindowOperationAndClosesThePanel() {
        open("""{"shell":true}""")
        waitFor("New Shell")
        compose.onNodeWithText("New Shell").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            listOf("""{"op":"newWindow","session":"s"}"""),
            ShadowVeloCore.commands.filter { "\"op\":\"newWindow\"" in it }
        )
        assertTrue(ShadowVeloCore.commands.none { "\"op\":\"newSession\"" in it })
        assertEquals(1, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun forwardPortForwardsOnlyTheFocusedAvailableShell() {
        val shell = "block:shell"
        val browser = "block:browser"
        open(
            """{"dial":true}""",
            shown = uiState(
                focused = shell,
                blocks = mapOf(shell to BlockInfo(), browser to BlockInfo(terminalApi = false))
            )
        )
        waitFor(ForwardPortCommand)
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(listOf(shell), forwarded)
        assertEquals(1, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun forwardPortIsDisabledForAFocusedBrowserAndTakesNoAction() {
        val browser = "block:browser"
        val shell = "block:shell"
        open(
            """{"dial":true}""",
            shown = uiState(
                focused = browser,
                blocks = mapOf(browser to BlockInfo(terminalApi = false), shell to BlockInfo())
            )
        )
        waitFor(ForwardPortCommand)
        compose.onNodeWithText("Select a shell pane first", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun forwardPortIsDisabledForAnUnavailableShell() {
        val shell = "block:shell"
        open(
            """{"dial":true}""",
            shown = uiState(
                focused = shell,
                blocks = mapOf(shell to BlockInfo(unavailableReason = "The shell plugin stopped."))
            )
        )
        waitFor(ForwardPortCommand)
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
    }

    @Test
    fun aShellOnlyServerOffersOnlyTheNewShellAction() {
        open("""{"shell":true}""")
        waitFor("New Shell")
        compose.onNodeWithText("New Shell").assertExists()
        compose.onNodeWithText("Open a tab").assertExists()
        for (label in listOf(
            "File Browser…",
            "Open a split",
            "Open File…",
            "Send to Remote…",
            "Save to This Device…",
            ForwardPortCommand,
            "Reverse Forward…",
            "Rex Audio…",
            "Setup Guide…"
        )) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        compose.onNodeWithText("Session tools").assertDoesNotExist()
        compose.onNodeWithText("This server didn't list any supported blocks.").assertDoesNotExist()
    }

    @Test
    fun everyToolNamesItsWayAndTheGuideNamesItsSteps() {
        val shell = "block:shell"
        open(
            """{"shell":true,"browser":true,"send":true,"receive":true,"dial":true,"listen":true,"microphone":true,"speaker":true,"guide":true}""",
            shown = uiState(focused = shell, blocks = mapOf(shell to BlockInfo()))
        )
        waitFor("Setup Guide…")
        // A send and a forward each say which way things go, in the same words. A guide opens a dialog,
        // as every item that opens one does, and says what it is.
        compose.onAllNodesWithText("This phone to the remote", useUnmergedTree = true).assertCountEquals(2)
        compose.onAllNodesWithText("Remote to this phone", useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithText("Velo's five steps, shared with every viewer", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Setup Guide", useUnmergedTree = true).assertDoesNotExist()
    }

    /** What the pane [shell] holds decides nothing for Open File: a shell, by default. */
    private val shell = "block:shell"
    private val overShell = uiState(focused = shell, blocks = mapOf(shell to BlockInfo()))

    @Test
    fun openFileIsASplitWhereTheServerListsTheViewer() {
        open("""{"viewer":true}""", shown = overShell)
        waitFor("Open File…")
        compose.onNodeWithText("Open File…").assertIsEnabled()
        compose.onNodeWithText("Beside the pane in focus", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Open a split").assertExists()
        // It opens no tab, unlike the file browser, and is a supported block of its own.
        compose.onNodeWithText("Open a tab").assertDoesNotExist()
        compose.onNodeWithText("This server didn't list any supported blocks.").assertDoesNotExist()
        compose.onNodeWithText("Session tools").assertDoesNotExist()
    }

    @Test
    fun openFileIsOffWhileTheTabDrawsNoPane() {
        // The server's focus is a pane that is minimized: the tab draws none to open the file beside.
        open("""{"viewer":true}""", shown = overShell, beside = null)
        waitFor("Open File…")
        compose.onNodeWithText("Open File…").assertIsNotEnabled()
        compose.onNodeWithText("Select a pane first", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Open File…").performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithTag("viewer-path-input", useUnmergedTree = true).assertDoesNotExist()
        // It comes on with a pane, and off again on the page itself when the last one goes.
        beside.value = shell
        compose.waitForIdle()
        compose.onNodeWithText("Open File…").performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("/etc/hosts")
        compose.onNodeWithText("Open").assertIsEnabled()
        beside.value = null
        compose.waitForIdle()
        compose.onNodeWithText("Open").assertIsNotEnabled()
        compose.onNodeWithText("This tab shows no pane to open the file beside.").assertExists()
        assertEquals(1, asks.size)
    }

    @Test
    fun aFileOpensBesideAPaneThatIsNoShellAndBesideOneThatIsUnavailable() {
        for (block in listOf(BlockInfo(terminalApi = false), BlockInfo(unavailableReason = "The shell plugin stopped."))) {
            // The dialog of the pane before goes with its content.
            shownState.value = uiState(focused = shell, blocks = mapOf(shell to block))
            if (asks.isEmpty()) open("""{"viewer":true,"dial":true}""", shown = shownState.value) else compose.waitForIdle()
            waitFor("Open File…")
            compose.onNodeWithText(ForwardPortCommand).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText("Select a shell pane first", useUnmergedTree = true).assertExists()
            compose.onNodeWithText("Open File…").performScrollTo().assertIsEnabled().performClick()
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("/etc/hosts")
            val before = asks.size
            compose.onNodeWithText("Open").performClick()
            compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); asks.size > before }
            assertEquals("""s:{"action":"viewer","path":"/etc/hosts","block":"$shell","side":"right"}""", asks.last())
            compose.onNodeWithText("Back").performClick()
            compose.waitForIdle()
        }
    }

    /** Opens the page of Open File… and answers with its field. */
    private fun openFile(): SemanticsNodeInteraction {
        open("""{"viewer":true}""", shown = overShell)
        waitFor("Open File…")
        compose.onNodeWithText("Open File…").performScrollTo().performClick()
        return compose.onAllNodes(hasSetTextAction())[0]
    }

    /** Taps Open and waits for the request it makes: its path. */
    private fun openedPath(): String {
        val before = asks.size
        compose.onNodeWithText("Open").performClick()
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); asks.size > before }
        // The answer ends the page's wait: Open takes no tap before it.
        answered()
        assertEquals(before + 1, asks.size)
        return Json.parseToJsonElement(asks.last().removePrefix("s:")).jsonObject.getValue("path").jsonPrimitive.content
    }

    @Test
    fun openFileSendsThePathThePaneAndItsSideAndClosesThePanel() {
        val field = openFile()
        // Nothing to open yet: the page names what is missing, and the field finds no fault.
        compose.onNodeWithText("Enter the remote file or folder to open.").assertExists()
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithText("Open").assertIsNotEnabled().performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(1, asks.size)
        room = { block -> measured += block; SplitRoom(PaneSplit.Below, null) }
        ShadowVeloCore.rexReply = { session, request ->
            asks += "$session:$request"
            """{"status":"ok"}"""
        }
        field.performTextInput("~/notes one.md")
        compose.onNodeWithText("Enter the remote file or folder to open.").assertDoesNotExist()
        compose.onNodeWithText("Shows a file without changing it. A folder, zip or tar lists what is inside.").assertExists()
        compose.onNodeWithText("Open").assertIsEnabled().performClick()
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); closed == 1 }
        // The core reads this very text: "Open File makes one split beside the pane it is given" in rex/test_core.zig.
        assertEquals("""s:{"action":"viewer","path":"~/notes one.md","block":"block:shell","side":"below"}""", asks.last())
        assertEquals(2, asks.size)
        assertEquals(listOf(shell), measured)
    }

    @Test
    fun aPathTheViewerTakesIsSentAsTypedButForTheSpacesAroundIt() {
        val field = openFile()
        for (path in listOf(
            "~", "~/", "/", "~/notes.md", "/C:/Users/me/a b.txt", "/srv/app/[slug]/page.tsx", "/tmp/what?*.log",
            "/tmp/a\\b.txt", "/home/me/../me/x", "/home/me/한글 \"q\".md", "/" + "가".repeat(1365)
        )) {
            field.performTextReplacement(path)
            field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            assertEquals(path, openedPath())
        }
        // A keyboard's space after the word, and one before it, are no part of the path. The field keeps what was typed.
        field.performTextReplacement("  /etc/a b  ")
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        assertEquals("/etc/a b", openedPath())
        field.assertTextEquals("  /etc/a b  ")
        field.performTextReplacement("   ")
        field.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithText("Open").assertIsNotEnabled()
    }

    @Test
    fun aPathToOpenIsRefusedForItsOwnReason() {
        for ((path, reason) in listOf(
            "notes.txt" to "Start with / or ~/.",
            "./a" to "Start with / or ~/.",
            "~user/a" to "Start with / or ~/.",
            "C:\\Users\\me\\a.txt" to "Start with / or ~/.",
            "/var/log/" to "Omit the trailing slash.",
            "/tmp/a\u0007" to "Remove control characters from the path.",
            "/tmp/a\u0085" to "Remove control characters from the path.",
            "/" + "가".repeat(1366) to "The path is too long."
        )) assertEquals(path, reason, viewerProblem(path))
        // The browser's words still speak of its folder.
        assertEquals("The folder path is too long.", browserProblem("/" + "가".repeat(1366)))
        assertEquals("Remove control characters from the folder path.", browserProblem("/tmp/a\u0007"))
        val field = openFile()
        for (path in listOf("notes.txt", "/tmp/a\u0007", "/" + "가".repeat(1366))) {
            field.performTextReplacement(path)
            // The reason stands in place of the field's label, over it, and a screen reader hears it of the field.
            compose.onNodeWithTag("viewer-path-caption:${viewerProblem(path)}", useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("viewer-path-caption:Remote file or folder", useUnmergedTree = true).assertDoesNotExist()
            field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, viewerProblem(path)!!))
            compose.onNodeWithText("Open").assertIsNotEnabled().performTouchInput { click() }
        }
        compose.waitForIdle()
        assertEquals(1, asks.size)
    }

    @Test
    fun aSecondTapOpensNoSecondFileAndThePathStaysWhileItOpens() {
        val measuring = CompletableDeferred<SplitRoom>()
        room = { block -> measured += block; measuring.await() }
        ShadowVeloCore.rexHold = { _, request -> "viewer" in request }
        val field = openFile()
        ShadowVeloCore.rexHold = { _, request -> ("viewer" in request).also { if (it) asks += request } }
        field.performTextInput("/etc/hosts")
        compose.onNodeWithText("Open").performClick()
        fun stillWaits() {
            compose.waitForIdle()
            compose.onNodeWithText("Opening…").assertExists()
            compose.onNodeWithText("Open").assertIsNotEnabled().performTouchInput { click() }
            field.performTextInput("x")
            field.assertTextEquals("/etc/hosts")
        }
        // The pane is being measured, then the server is asked.
        stillWaits()
        assertEquals(1, asks.size)
        measuring.complete(SplitRoom(PaneSplit.Right, null))
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); asks.size == 2 }
        stillWaits()
        assertEquals(listOf(shell), measured)
        assertEquals(2, asks.size)
    }

    @Test
    fun leavingThePageWhileThePaneIsMeasuredOpensNothing() {
        val measuring = CompletableDeferred<SplitRoom>()
        room = { measuring.await() }
        openFile().performTextInput("/etc/hosts")
        compose.onNodeWithText("Open").performClick()
        waitFor("Opening…")
        compose.onNodeWithText("Back").performClick()
        waitFor("Open File…")
        measuring.complete(SplitRoom(PaneSplit.Right, null))
        repeat(3) { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle() }
        assertEquals(1, asks.size)
    }

    @Test
    fun aPaneWithNoRoomForAnotherIsNotAskedForAndThePathStays() {
        val field = openFile()
        field.performTextInput("/etc/hosts")
        room = { SplitRoom(null, "This pane is too small to split automatically.") }
        compose.onNodeWithText("Open").performClick()
        waitFor("This pane is too small to split automatically.")
        assertEquals(1, asks.size)
        assertEquals(0, closed)
        field.assertTextEquals("/etc/hosts")
        // With room again, as after the phone was turned, the same path opens. The refusal is over with the tap.
        val measuring = CompletableDeferred<SplitRoom>()
        room = { measuring.await() }
        compose.onNodeWithText("Open").performClick()
        waitFor("Opening…")
        compose.onNodeWithText("This pane is too small to split automatically.").assertDoesNotExist()
        measuring.complete(SplitRoom(PaneSplit.Right, null))
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); asks.size == 2 }
    }

    @Test
    fun thePagesKeyboardIsClosedBeforeThePaneIsMeasured() {
        val field = openFile()
        val ime = shadowOf(activity.getSystemService(InputMethodManager::class.java))
        // Robolectric attaches a dialog without the focus event that lets its field open the keyboard.
        compose.runOnIdle {
            Shadow.extract<ShadowViewRootImpl>(ShadowDialog.getLatestDialog().window!!.decorView.parent).callWindowFocusChanged(true)
        }
        field.performClick()
        field.performTextInput("/etc/hosts")
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); ime.isSoftInputVisible }
        room = { while (ime.isSoftInputVisible) delay(10); SplitRoom(PaneSplit.Right, null) }
        assertEquals("/etc/hosts", openedPath())
    }

    @Test
    fun aRefusedFileKeepsThePageAndIsNotTriedAgainByItself() {
        val field = openFile()
        for ((code, words) in listOf(
            "ServerRefused" to "The server refused the request. Check the path, port or permissions.",
            "Unsupported" to "This server doesn't support that action.",
            // No matter of the path: the tab or server is full, or another client closed the pane.
            "NoRoom" to "This tab or this server is at its limit of panes. Close one, then try again.",
            "PaneGone" to "The pane was closed. Try again to open the file beside the one in focus now.",
            "Timeout" to "The server didn't confirm the result. Check the remote before trying again.",
        )) {
            ShadowVeloCore.rexReply = { session, request -> asks += "$session:$request"; """{"code":"$code"}""" }
            field.performTextReplacement("/tmp/a")
            assertEquals("/tmp/a", openedPath())
            waitFor(words)
            compose.onAllNodesWithText(words).assertCountEquals(1)
            field.assertTextEquals("/tmp/a")
            compose.onNodeWithText("Open").assertIsEnabled()
            // Another path is another request, which that refusal does not name: the help stands again.
            field.performTextInput("b")
            compose.onAllNodesWithText(words).assertCountEquals(0)
            compose.onNodeWithText("Shows a file without changing it.", substring = true).assertExists()
        }
        assertEquals(6, asks.size)
        assertEquals(0, closed)
    }

    @Test
    fun openFileOnAReplacedScopeSaysSoAndSendsNothing() {
        val field = openFile()
        field.performTextInput("/tmp/\u0007")
        fieldOff("viewer-path").assertCountEquals(0)
        // The remote replaced its blocks while the page was open: found when the person comes back to it.
        ShadowVeloCore.rexScope = 20L
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED).moveToState(Lifecycle.State.RESUMED)
        waitFor("connection changed")
        compose.onNodeWithText("Open").assertIsNotEnabled()
        fieldOff("viewer-path").assertCountEquals(1)
        assertTrue(
            "said first",
            compose.onNodeWithText(rexFailure("TargetChanged")).getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("viewer-path-input", useUnmergedTree = true).getBoundsInRoot().top
        )
        // What was typed can still be read; the field has its name again, and the page neither asks for a path nor says what opening one does.
        compose.onNodeWithTag("viewer-path-caption:Remote file or folder", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("/tmp/\u0007").assertExists()
        compose.onNodeWithText("Enter the remote file or folder to open.").assertDoesNotExist()
        compose.onNodeWithText("Shows a file without changing it.", substring = true).assertDoesNotExist()
        assertEquals(0, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun aScopeReplacedAtTheTapSendsNothing() {
        openFile().performTextInput("/notes.md")
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Open").performClick()
        waitFor("connection changed")
        compose.onNodeWithText("Open").assertIsNotEnabled()
        assertEquals(1, asks.size)
    }

    @Test
    fun aServerWithoutBlocksSaysSo() {
        open("""{}""")
        waitFor("This server didn't list any supported blocks.")
        for (label in listOf(
            "New Shell",
            "File Browser…",
            "Open File…",
            ForwardPortCommand,
            "Reverse Forward…",
            "Rex Audio…",
            "Setup Guide…"
        )) {
            compose.onNodeWithText(label).assertDoesNotExist()
        }
    }

    @Test
    fun aReplacedScopeAtTheSameSessionExpiresThePanelAndSendsNothing() {
        val shell = "block:shell"
        open("""{"shell":true,"dial":true}""", shown = uiState(focused = shell, blocks = mapOf(shell to BlockInfo())))
        waitFor("New Shell")
        assertEquals(1, asks.size)
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("New Shell").performScrollTo().performClick()
        waitFor("connection changed")
        compose.waitForIdle()
        assertTrue(ShadowVeloCore.commands.none { "\"op\":\"newWindow\"" in it })
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
        assertEquals(1, asks.size)
        compose.onNodeWithText(ForwardPortCommand).assertDoesNotExist()
        // Nothing can act on the old blocks: the list is not asked for again either.
        compose.onNodeWithText("Refresh").assertIsNotEnabled()
        compose.onNodeWithText("Refresh").performClick()
        waitFor("connection changed")
        assertEquals(1, asks.size)
        assertEquals(1, ShadowVeloCore.rexRuns.size)
    }

    @Test
    fun aReplacedScopeAtTheSameSessionExpiresForwardPortWithoutForwarding() {
        val shell = "block:shell"
        open("""{"shell":true,"dial":true}""", shown = uiState(focused = shell, blocks = mapOf(shell to BlockInfo())))
        waitFor(ForwardPortCommand)
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performClick()
        waitFor("connection changed")
        compose.waitForIdle()
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
        assertEquals(1, asks.size)
        compose.onNodeWithText("New Shell").assertDoesNotExist()
        assertEquals(1, ShadowVeloCore.rexRuns.size)
    }

    @Test
    fun anInactivePanelSendsNothing() {
        val shell = "block:shell"
        open("""{"shell":true,"dial":true}""", shown = uiState(focused = shell, blocks = mapOf(shell to BlockInfo())))
        waitFor("New Shell")
        active = false
        compose.onNodeWithText("New Shell").performScrollTo().performClick()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(ShadowVeloCore.commands.none { "\"op\":\"newWindow\"" in it })
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun forwardPortIsDisabledWithoutAFocusedPane() {
        open("""{"dial":true}""")
        waitFor(ForwardPortCommand)
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(ForwardPortCommand).performScrollTo().performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), forwarded)
        assertEquals(0, closed)
        assertEquals(1, asks.size)
    }

    @Test
    fun guideWithAnUnknownStepOffersStartOverAndSendsTheFirstStep() {
        open("""{"guide":true}""", hold = { _, request -> "\"action\":\"guide\"" in request })
        waitFor("Setup Guide")
        ShadowVeloCore.rexStatus = { _ -> """{"ready":true,"generation":7,"step":"mystery"}""" }
        compose.onNodeWithText("Setup Guide…").performScrollTo().performClick()
        waitFor("Another client selected a step Velo doesn't recognize")
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            asks.any { "\"action\":\"guide\"" in it } && ShadowVeloCore.rexRuns.any { "\"action\":\"guide\"" in it.third }
        }
        val token = ShadowVeloCore.rexRuns.single { "\"action\":\"guide\"" in it.third }.first
        assertEquals("s:{\"action\":\"guide\"}", asks.last())
        compose.onNodeWithText("Start over").assertIsEnabled()
        compose.onNodeWithText("Next").assertDoesNotExist()
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.onNodeWithText("Start over").performClick()
        compose.waitForIdle()
        assertEquals(listOf(Triple(token, 7L, "")), ShadowVeloCore.rexSteps)
        compose.onNodeWithText("Back").performClick()
        answered(runs = 2)
    }

    @Test
    fun aReplacedScopeStopsTheGuideFromChangingItsStep() {
        open("""{"guide":true}""", hold = { _, request -> "\"action\":\"guide\"" in request })
        waitFor("Setup Guide")
        ShadowVeloCore.rexStatus = { _ -> """{"ready":true,"generation":4,"step":"tabs"}""" }
        compose.onNodeWithText("Setup Guide…").performScrollTo().performClick()
        waitFor("2 of 5 · Use your existing session")
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowVeloCore.rexRuns.size == 2
        }
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Next").performClick()
        waitFor("connection changed")
        compose.waitForIdle()
        assertTrue(ShadowVeloCore.rexSteps.isEmpty())
        // Leaving is the way back to the list, as on the other pages, and no step can be changed from here.
        assertSaidFirst(rexFailure("TargetChanged"), "Back")
        compose.onNodeWithText("Close").assertDoesNotExist()
        compose.onAllNodesWithText("Changing steps updates this guide for everyone viewing it.").assertCountEquals(0)
        compose.onNodeWithText("Back").performClick()
        answered(runs = 2)
    }

    @Test
    fun theWayBackInTheGuideSendsThePreviousStep() {
        open("""{"guide":true}""", hold = { _, request -> "\"action\":\"guide\"" in request })
        waitFor("Setup Guide")
        ShadowVeloCore.rexStatus = { _ -> """{"ready":true,"generation":4,"step":"tabs"}""" }
        compose.onNodeWithText("Setup Guide…").performScrollTo().performClick()
        waitFor("2 of 5 · Use your existing session")
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowVeloCore.rexRuns.size == 2
        }
        compose.onNodeWithText("Previous step").performScrollTo().performClick()
        compose.waitForIdle()
        val token = ShadowVeloCore.rexRuns.last { "\"action\":\"guide\"" in it.third }.first
        assertEquals(listOf(Triple(token, 4L, "")), ShadowVeloCore.rexSteps)
    }

    @Test
    fun aForwardIsNamedAsTheRemotesAboveItsRow() {
        open("""{"shell":true}""", uiState().copy(forwards = listOf(ForwardInfo("block:t", "127.0.0.1", 3000, 3000))))
        waitFor("Forwards to this remote, from any of its sessions")
        compose.onNodeWithText("Stop forwarding port 3000").performScrollTo().assertIsDisplayed()
    }

    /** One port of three machines (#1330): each row says whether it is the server's own, and its phone port tells two others apart. */
    @Test
    fun theForwardsOfOnePortOnThreeMachinesAreNamedAndStoppedApart() {
        open("""{"shell":true}""", uiState().copy(forwards = listOf(
            ForwardInfo("block:a", "localhost", 3000, 3000),
            ForwardInfo("block:b", "localhost", 3000, 41000, rexHost = "host:0199abcd"),
            ForwardInfo("block:c", "localhost", 3000, 41001, rexHost = "host:6f1c1d4e"),
        )))
        waitFor("Forwards to this remote, from any of its sessions")
        compose.onNodeWithText("Stop forwarding port 3000").assertExists()
        compose.onAllNodesWithText("Stop forwarding port 3000 of another machine").assertCountEquals(2)
        compose.onNode(hasText("Stop forwarding port 3000 of another machine") and hasText("On this phone at 127.0.0.1:41001")).performScrollTo().performClick()
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.forwardsClosed.isNotEmpty() }
        assertEquals(listOf("block:c"), ShadowVeloCore.forwardsClosed)
    }

    @Test
    fun aRefusedForwardIsNoLongerMentionedOnceAPortIsCorrected() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[0].performTextInput("8080")
        ports[1].performTextInput("9090")
        compose.onNodeWithText("Start").performClick()
        waitFor("server refused")
        // The refusal was of these two ports. A corrected one is another request, which the old refusal doesn't name.
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("9091")
        compose.onAllNodesWithText("The server refused the request. Check the path, port or permissions.")
            .assertCountEquals(0)
        compose.onNodeWithText("Start").assertIsEnabled()
        // The remote port is corrected the same way: a second refusal of the first pair is not left under it.
        compose.onNodeWithText("Start").performClick()
        waitFor("server refused")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("8081")
        compose.onAllNodesWithText("The server refused the request. Check the path, port or permissions.")
            .assertCountEquals(0)
        compose.onNodeWithText("Start").assertIsEnabled()
    }

    @Test
    fun aStartTappedOnAReplacedScopeDisablesStartAndSaysSoFirst() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[0].performTextInput("8080")
        ports[1].performTextInput("9090")
        compose.onNodeWithText("Start").assertIsEnabled()
        // The remote replaced its blocks while the ports stood here, and nothing has redrawn the page.
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Start").performClick()
        waitFor("connection changed")
        // The ports are still there to read, but the fields take nothing more and Start could not run them.
        compose.onNodeWithText("Start").assertIsNotEnabled()
        fieldOff("reverse-remote").assertCountEquals(1)
        fieldOff("reverse-phone").assertCountEquals(1)
        compose.onAllNodesWithText("Remote 127.0.0.1:8080 → phone 127.0.0.1:9090").assertCountEquals(0)
        assertSaidFirst(
            rexFailure("TargetChanged"),
            "Any program on the remote can reach this phone port until you stop or leave this dialog. Only forward a service you trust."
        )
        assertEquals(1, asks.size)
    }

    @Test
    fun aForwardCutByAReplacedScopeCannotBeStartedAgainFromThisDialog() {
        open("""{"listen":true}""", hold = { _, request -> "\"action\":\"listen\"" in request })
        ShadowVeloCore.rexStatus = { _ -> """{"ready":true}""" }
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[0].performTextInput("8080")
        ports[1].performTextInput("9090")
        compose.onNodeWithText("Start").performClick()
        waitFor("Forwarding · 0 active · 0 failed")
        // The forward's run stays held over the scope going, as one whose worker is slow to return is: the
        // action's own watch is the first to find the scope gone.
        ShadowVeloCore.rexScopeEndsHeld = false
        ShadowVeloCore.rexScope = 20L
        waitFor("connection changed")
        // The page says so as it stops the run; its Start is back once the run has answered.
        answered()
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.onAllNodesWithText("Remote 127.0.0.1:8080 → phone 127.0.0.1:9090").assertCountEquals(0)
        compose.onNodeWithText("Back").performClick()
        waitFor("Rex Blocks")
        answered()
        assertEquals(listOf("s:{\"action\":\"listen\",\"remote\":8080,\"phone\":9090}"), asks.drop(1))
    }

    @Test
    fun aBrowserOnAReplacedScopeSaysSoAndDisablesOpen() {
        open("""{"browser":true}""")
        waitFor("File Browser…")
        compose.onNodeWithText("File Browser…").performScrollTo().performClick()
        compose.onNodeWithText("Open").assertIsEnabled()
        fieldOff("browser-path").assertCountEquals(0)
        // The remote replaced its blocks while the page was open, and nothing has redrawn it.
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Open").performClick()
        waitFor("connection changed")
        compose.onNodeWithText("Open").assertIsNotEnabled()
        // What is typed here could not open anything: the field takes none.
        fieldOff("browser-path").assertCountEquals(1)
        // The page says so first, and no longer explains a step that cannot be started on it.
        assertTrue(
            "said first",
            compose.onNodeWithText(rexFailure("TargetChanged")).getBoundsInRoot().bottom <=
                    compose.onNodeWithTag("browser-path-input", useUnmergedTree = true).getBoundsInRoot().top
        )
        assertSaidFirst(rexFailure("TargetChanged"), "Open")
        // The field keeps its name: a page that can open nothing is told to fix nothing.
        compose.onNodeWithTag("browser-path-caption:Starting folder", useUnmergedTree = true).assertExists()
        compose.onAllNodesWithText(
            "Browse with the arrow keys and Enter. Enter is on the on-screen keyboard. Open it with the keyboard icon at the bottom of the right rail."
        ).assertCountEquals(0)
        assertEquals(1, asks.size)
    }

    @Test
    fun aReverseForwardOnAReplacedScopeSaysOnlyThat() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        compose.onAllNodesWithText("Enter the remote port and the port on this phone.")[0].assertExists()
        ShadowVeloCore.rexScope = 20L
        compose.onNodeWithText("Back").performClick()
        waitFor("Rex Blocks")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        waitFor("connection changed")
        // What is missing no longer matters: nothing can be started on this page.
        compose.onAllNodesWithText("Enter the remote port and the port on this phone.").assertCountEquals(0)
        compose.onNodeWithText("Start").assertIsNotEnabled()
        compose.onNodeWithText("Back").assertIsEnabled()
        fieldOff("reverse-remote").assertCountEquals(1)
        fieldOff("reverse-phone").assertCountEquals(1)
        // The page says so first, and its fields keep their names.
        assertSaidFirst(rexFailure("TargetChanged"), "Start")
        compose.onNodeWithTag("reverse-remote-caption:Remote port", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("reverse-phone-caption:Port on this phone", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aGuideOnAReplacedScopeDisablesItsStepsBeforeItsWatchNotices() {
        var looks = 0
        open("""{"guide":true}""", hold = { _, request -> "\"action\":\"guide\"" in request })
        waitFor("Setup Guide")
        ShadowVeloCore.rexStatus = { _ -> looks++; """{"ready":true,"generation":4,"step":"tabs"}""" }
        // The guide's run stays held over the scope going, as one whose worker is slow to return is: nothing
        // has told the page yet, and a tap is the first to find the scope gone.
        ShadowVeloCore.rexScopeEndsHeld = false
        compose.onNodeWithText("Setup Guide…").performScrollTo().performClick()
        waitFor("2 of 5 · Use your existing session")
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowVeloCore.rexRuns.size == 2
        }
        // A running action's watch looks every 200 ms. The clock is held from just after a look, so the scope
        // can go and a tap find it gone before the next.
        compose.mainClock.autoAdvance = false
        try {
            val looked = looks
            repeat(40) { if (looks == looked) compose.mainClock.advanceTimeByFrame() }
            assertTrue("the guide's watch looked again", looks > looked)
            ShadowVeloCore.rexScope = 20L
            compose.onNodeWithText("Next").performSemanticsAction(SemanticsActions.OnClick)
            // The tap's word and the scope's end are drawn as the next frames come: in one, or in the one after,
            // when the look's own answer is still on its way to the main thread. Ten frames stay short of the
            // watch's next look, which is checked below.
            val lookedAtTap = looks
            for (frame in 0 until 10) {
                compose.mainClock.advanceTimeByFrame()
                shadowOf(Looper.getMainLooper()).idle()
                if (compose.onNodeWithText("Next")
                        .fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
                ) break
            }
            assertTrue("the watch looked again before the tap's word was drawn", looks == lookedAtTap)
            compose.onNodeWithText("Next").assertIsNotEnabled()
            compose.onNodeWithText("Previous step").assertIsNotEnabled()
            assertSaidFirst(rexFailure("TargetChanged"), "2 of 5 · Use your existing session")
            assertTrue(ShadowVeloCore.rexSteps.isEmpty())
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("Close").assertDoesNotExist()
        compose.onAllNodesWithText("Changing steps updates this guide for everyone viewing it.").assertCountEquals(0)
        compose.onNodeWithText("Back").performClick()
        answered(runs = 2)
    }

    @Test
    fun aPermissionAnswerForAReplacedScopeStartsNoMicrophone() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        open("""{"microphone":true}""")
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start microphone").performScrollTo().performClick()
        // Android's question is up, and the remote replaced its blocks behind it.
        ShadowVeloCore.rexScope = 20L
        compose.runOnIdle {
            val host = shadowOf(activity)
            val question = host.nextStartedActivityForResult
            assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", question.intent.action)
            host.receiveResult(question.intent, Activity.RESULT_OK, null)
        }
        // Granted, and worth nothing on this scope: it is said to be replaced first, and Start stays off.
        compose.onNodeWithText("Start microphone").assertIsNotEnabled()
        compose.onAllNodesWithText("Permission granted", substring = true).assertCountEquals(0)
        // Nothing is sent from this page, so the warning about what is sent is not made here.
        compose.onAllNodesWithText("The speaker keeps playing after you leave this page", substring = true)
            .assertCountEquals(0)
        assertSaidFirst(
            rexFailure("TargetChanged"), "Start microphone"
        )
        assertEquals(1, asks.size)
    }

    @Test
    fun aSpeakerKeepsPlayingOnAScopeThatWentAndItsPageStopsItOnTheWord() {
        open("""{"speaker":true}""", hold = { _, request -> "\"action\":\"speaker\"" in request })
        // Speaker only and never ready: no device opens.
        ShadowVeloCore.rexStatus = { _ -> """{"ready":false}""" }
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        waitFor("Connecting to Rex speaker…")
        compose.waitUntil(5000) {
            shadowOf(Looper.getMainLooper()).idle()
            ShadowVeloCore.rexRuns.size == 2
        }
        // Another session is shown: the dialog's scope is replaced, and the core keeps a running audio stream.
        ShadowVeloCore.rexScope = 20L
        compose.waitForIdle()
        compose.onNodeWithText("Stop speaker").assertIsEnabled()
        assertEquals(1, ShadowVeloCore.rexRunning.size)
        compose.onNodeWithText("Stop speaker").performScrollTo().performClick()
        answered()
        waitFor("Start speaker")
        // The replaced scope starts nothing more from this dialog, and says why first.
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        waitFor("connection changed")
        compose.onNodeWithText("Start speaker").assertIsNotEnabled()
        compose.onAllNodesWithText("The speaker keeps playing after you leave this page", substring = true)
            .assertCountEquals(0)
        assertSaidFirst(rexFailure("TargetChanged"), "Start speaker")
        assertEquals(listOf("s:{\"action\":\"speaker\"}"), asks.drop(1))
    }

    @Test
    fun aStartingFolderIsRefusedForItsOwnReason() {
        // What may be opened: from the root or from home, with no trailing slash but the home folder's own.
        for (allowed in listOf("", "~", "~/", "/", "~/project", "/var/log")) assertNull(
            allowed,
            browserProblem(allowed)
        )
        for ((folder, reason) in listOf(
            "project" to "Start with / or ~/.",
            "./project" to "Start with / or ~/.",
            "~user/project" to "Start with / or ~/.",
            "/project/" to "Omit the trailing slash.",
            "/var/\u0001log" to "Remove control characters from the folder path.",
            "/" + "a".repeat(4096) to "The folder path is too long."
        )) assertEquals(folder, reason, browserProblem(folder))
    }

    @Test
    fun aRefusedFolderIsNamedOnceInPlaceOfItsLabelAndAGivenRefusalGoesWhenTheFolderIsChanged() {
        open("""{"browser":true}""")
        waitFor("File Browser…")
        compose.onNodeWithText("File Browser…").performScrollTo().performClick()
        val field = compose.onAllNodes(hasSetTextAction())[0]
        field.performTextInput("/tmp/")
        // The reason stands where the label stood, in the field's own red, and nowhere else.
        compose.onNodeWithTag("browser-path-caption:Omit the trailing slash.", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("browser-path-caption:Starting folder", useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithText("Omit the trailing slash.").assertCountEquals(1)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Omit the trailing slash."))
        compose.onNodeWithText("Open").assertIsNotEnabled()
        field.performTextReplacement("/tmp")
        compose.onNodeWithTag("browser-path-caption:Starting folder", useUnmergedTree = true).assertExists()
        // A folder the server refuses is said once. Another folder is another request, which that refusal
        // does not name: the help stands again.
        compose.onNodeWithText("Open").performClick()
        waitFor("server refused")
        compose.onAllNodesWithText("The server refused the request. Check the path, port or permissions.")[0].assertExists()
        field.performTextReplacement("/var")
        compose.onAllNodesWithText("The server refused the request", substring = true).assertCountEquals(0)
    }

    @Test
    fun aRefusedPortIsNamedOnceInPlaceOfItsLabel() {
        open("""{"listen":true}""")
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val remote = compose.onAllNodes(hasSetTextAction())[0]
        remote.performTextInput("99999")
        compose.onNodeWithTag("reverse-remote-caption:Enter a port from 1 to 65535.", useUnmergedTree = true)
            .assertExists()
        compose.onNodeWithTag("reverse-remote-caption:Remote port", useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithText(PortRangeText).assertCountEquals(1)
        remote.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, PortRangeText))
        compose.onNodeWithText("Start").assertIsNotEnabled()
        // Another port is another request: the field keeps its name again.
        remote.performTextReplacement("8080")
        compose.onNodeWithTag("reverse-remote-caption:Remote port", useUnmergedTree = true).assertExists()
        remote.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    /**
     * Holds the clock from just after the running action's watch looked. The watch waits in frames, 200 ms
     * of them for a ready stream, so the clock is moved a frame at a time until it looked: its next look
     * is a dozen frames away.
     */
    private fun holdAfterALook(looks: () -> Int) {
        compose.mainClock.autoAdvance = false
        val seen = looks()
        repeat(60) { if (looks() == seen) compose.mainClock.advanceTimeByFrame() }
        assertTrue("the watch looked again", looks() > seen)
    }

    /**
     * Gives the main thread its turn and a frame, until the page shows that the run the core ended has
     * ended: at most [frames] frames, fewer than the watch's wait from the look the test holds after. The
     * worker has posted its answer to the main thread by then ([answered]).
     */
    private fun drawEnded(frames: Int, ended: () -> Boolean) {
        repeat(frames) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
            if (ended()) return
        }
        fail("the ended run's answer did not reach the page")
    }

    @Test
    fun aReverseForwardTheCoreEndedOnAReplacedScopeMakesItsPageSaySoWithoutATapOrAWatch() {
        var looks = 0
        open("""{"listen":true}""", hold = { _, request -> "\"action\":\"listen\"" in request })
        ShadowVeloCore.rexStatus = { _ -> looks++; """{"ready":true}""" }
        waitFor("Reverse Forward…")
        compose.onNodeWithText("Reverse Forward…").performScrollTo().performClick()
        val ports = compose.onAllNodes(hasSetTextAction())
        ports[0].performTextInput("8080")
        ports[1].performTextInput("9090")
        compose.onNodeWithText("Start").performClick()
        waitFor("Forwarding · 0 active · 0 failed")
        // The core ends a run on its scope going. Its answer is what reaches the page: no tap is made, and
        // the watch has not looked again.
        holdAfterALook { looks }
        val seen = looks
        try {
            ShadowVeloCore.rexScope = 20L
            answered()
            drawEnded(8) {
                compose.onAllNodesWithText("Stop").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
            }
            // The watch never looked between the scope going and the page saying so.
            assertEquals(seen, looks)
            compose.onNodeWithText("Start").assertIsNotEnabled()
            compose.onAllNodesWithText("Remote 127.0.0.1:8080 → phone 127.0.0.1:9090").assertCountEquals(0)
            assertSaidFirst(
                rexFailure("TargetChanged"),
                "Any program on the remote can reach this phone port until you stop or leave this dialog. Only forward a service you trust."
            )
            fieldOff("reverse-remote").assertCountEquals(1)
            fieldOff("reverse-phone").assertCountEquals(1)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("Back").performClick()
        waitFor("Rex Blocks")
    }

    @Test
    fun aSpeakerTheRemoteTookOverSaysSoAndItsPageCanStartAgain() {
        open("""{"speaker":true}""", hold = { _, request -> "\"action\":\"speaker\"" in request })
        // Never ready: no device opens.
        ShadowVeloCore.rexStatus = { _ -> """{"ready":false}""" }
        waitFor("Rex Audio…")
        compose.onNodeWithText("Rex Audio…").performScrollTo().performClick()
        compose.onNodeWithText("Start speaker").performScrollTo().performClick()
        waitFor("Connecting to Rex speaker…")
        compose.waitUntil(5000) { shadowOf(Looper.getMainLooper()).idle(); ShadowVeloCore.rexRuns.size == 2 }
        // The worker answers NotOwner by itself: another client took the block.
        ShadowVeloCore.endRexHolds("""{"code":"NotOwner"}""")
        waitFor("took control")
        compose.waitForIdle()
        compose.onNodeWithText("Stop speaker").assertDoesNotExist()
        compose.onNodeWithText("Start speaker").assertIsEnabled()
        compose.onAllNodesWithText("The speaker keeps playing after you leave this page", substring = true)
            .assertCountEquals(1)
        assertEquals(listOf("s:{\"action\":\"speaker\"}"), asks.drop(1))
    }

    /** The compose rule's host, where Android's answer to a permission question is delivered. */
    private lateinit var activity: Activity
    private tailrec fun Context.activity(): Activity =
        this as? Activity ?: (this as ContextWrapper).baseContext.activity()

    /** The parts of the field whose tag prefix [tag] is given that are switched off, so that they take no input. */
    private fun fieldOff(tag: String) = compose.onAllNodes(
        hasAnyAncestor(hasTestTag("$tag-field")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled),
        useUnmergedTree = true,
    )

    /** The words that are drawn, in the order a reader meets them from the top. */
    private fun words() =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .map { it.config.getOrElse(SemanticsProperties.Text) { emptyList() }.joinToString() }

    /** That [note] is drawn before each of [later]: a page whose scope was replaced says so before anything else. */
    private fun assertSaidFirst(note: String, vararg later: String) {
        val order = words()
        fun place(text: String) = order.indexOfFirst { it.startsWith(text) }
        for (text in later) assertTrue(
            "'$note' before '$text', in $order",
            place(note) in 0 until place(text)
        )
    }
}
