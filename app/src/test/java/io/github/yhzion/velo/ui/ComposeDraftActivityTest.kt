package io.github.yhzion.velo.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.ShadowEndPullNative
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.ComposerSend
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An open Compose when Android makes the activity again (#1312), as it does for a new system font size: the draft, its
 * files and a file still being chosen or read are there in the new one, for the same pane.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class, ShadowEndPullNative::class],
    instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposeDraftActivityTest {
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var scenario: ActivityScenario<ComponentActivity>
    private lateinit var app: AppController
    private lateinit var conn: HostConnection
    private lateinit var launches: PaneNotificationLaunches
    private var workspaceShown by mutableStateOf(true)
    private val file = Uri.parse("content://test.files/document/notes")

    private fun state(pane: String) = UiState(status = "connected", server = "studio", session = "s", window = "w", focused = pane,
        windows = listOf(WindowInfo("w", label = "w", layout = LayoutNode(block = pane))), blocks = mapOf(pane to BlockInfo()),
        sessions = listOf(SessionInfo("s", "s", listOf(TabInfo("w", label = "w", panes = 1, active = true)))))

    @Before fun start() {
        ShadowVeloCore.composerTargetAnswer = 7L
        ShadowVeloCore.composerSends.clear()
        app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        app.settings.saveHaptics(false)
        app.addRemote("Studio", "https://studio.example.ts.net")
        conn = checkNotNull(app.active)
        conn.publish(state("pane"))
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(shows)
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        settle()
    }

    @After fun close() {
        scenario.close()
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(shows)
        app.destroy()
        ShadowVeloCore.composerTargetAnswer = 0L
        ShadowVeloCore.composerSends.clear()
    }

    /** Each activity shows the workspace from its onCreate, as MainActivity does: its first frame has an open draft in it. */
    private val shows = ActivityLifecycleCallback { activity, stage -> if (stage == Stage.CREATED) show(activity as ComponentActivity) }

    /** The workspace in [activity], with launches of its own, as MainActivity makes them. */
    private fun show(activity: ComponentActivity) {
        launches = PaneNotificationLaunches()
        val launches = launches
        val geometry = FakePaneMoveRules().apply {
            rectsBy = { a -> a.window.layout?.blocks().orEmpty().map { PaneRect(it, 0f, 0f, a.width, a.height) } }
        }
        activity.setContent {
            val context = LocalContext.current
            val editor = remember { TerminalInputView(context) }
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalRemoteTapRules provides FakeRemoteTapRules(), LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(),
                LocalHapticOutput provides RecordingHapticOutput(), LocalModifierLockRules provides FakeModifierLockRules(),
                LocalPaneMoveRules provides geometry, LocalReorderRules provides FakeReorderRules(),
            ) {
                VeloTheme(UiSize.Medium) {
                    // No overlay layer: the dialog has a window of its own, as in the app.
                    Box {
                        AndroidView({ editor }, Modifier.size(1.dp))
                        if (workspaceShown) Workspace(app, conn, editor, FoldInfo(), null, launches,
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        compose.waitForIdle()
    }

    /** What Android does for a new font size: the activity goes, keeping its state, and another takes its place. */
    private fun makeAgain() {
        scenario.recreate()
        settle()
    }

    private fun openCompose(text: String) {
        compose.onNodeWithTag("rail-pane-menu").performClick()
        settle()
        compose.onNodeWithText("Compose…").performScrollTo().performClick()
        settle()
        compose.onNode(hasSetTextAction()).performTextInput(text)
    }

    private fun provide(input: InputStream) {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        ShadowContentResolver.registerProviderInternal("test.files", NamedDocument("notes.txt"))
        shadowOf(resolver).registerInputStream(file, input)
    }

    private fun askForAFile(): Intent {
        compose.onNodeWithText("Attach…").performScrollTo().performClick()
        compose.onNodeWithText("File…").performClick()
        compose.waitForIdle()
        lateinit var asked: Intent
        scenario.onActivity { asked = shadowOf(it).nextStartedActivityForResult.intent }
        return asked
    }

    private fun answer(asked: Intent) {
        scenario.onActivity { shadowOf(it).receiveResult(asked, Activity.RESULT_OK, Intent().setData(file)) }
        settle()
    }

    private fun waitForTheFile() = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasText("notes.txt")).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    @Test fun theDraftAndItsFileAreThereInTheNewActivityAndGoToTheSamePane() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        openCompose("look at this")
        answer(askForAFile())
        waitForTheFile()
        makeAgain()
        compose.onNode(hasSetTextAction() and hasText("look at this")).assertExists()
        compose.onNodeWithContentDescription("Attachment notes.txt").assertExists()
        // What is typed next goes on where the draft ended. That the field has the focus by itself shows only on a device.
        compose.onNode(hasSetTextAction()).performTextInput(", please")
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.waitUntil(10_000) { ShadowVeloCore.composerSends.isNotEmpty() }
        assertEquals(ComposerSend("pane", "look at this, please", listOf("notes.txt"), submit = false), ShadowVeloCore.composerSends.single())
    }

    @Test fun aFileChosenAfterTheActivityWasMadeAgainIsAttached() {
        provide(ByteArrayInputStream("notes".toByteArray()))
        openCompose("look at this")
        val asked = askForAFile()
        makeAgain()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        answer(asked)
        waitForTheFile()
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test fun aFileReadWhileTheActivityIsMadeAgainIsAttached() {
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        provide(object : InputStream() {
            override fun read(): Int {
                entered.countDown()
                release.await(30, TimeUnit.SECONDS)
                return -1
            }
        })
        openCompose("look at this")
        answer(askForAFile())
        assertEquals(true, entered.await(10, TimeUnit.SECONDS))
        makeAgain()
        compose.onNodeWithText("Send").assertIsNotEnabled()
        release.countDown()
        waitForTheFile()
        compose.onNodeWithText("Send").assertIsEnabled()
    }

    @Test fun aDraftWhosePaneWentMeanwhileCannotBeSentAndCanBeCopied() {
        openCompose("look at this")
        scenario.recreate()
        conn.publish(state("another"))
        settle()
        compose.onNodeWithText("Send").assertDoesNotExist()
        compose.onNodeWithText("Copy draft").assertExists()
        assertEquals(emptyList<ComposerSend>(), ShadowVeloCore.composerSends)
    }

    @Test fun aLaunchStillWaitsBehindTheDraftInTheNewActivity() {
        openCompose("look at this")
        makeAgain()
        launches.open("token")
        assertNull(launches.token)
        assertEquals("token", launches.pending)
    }

    @Test fun aDraftGoesWithTheWorkspaceThatShowedItWhileTheActivityStays() {
        openCompose("look at this")
        workspaceShown = false
        settle()
        assertNull(app.composing)
        workspaceShown = true
        settle()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun aClosedDraftDoesNotComeBack() {
        openCompose("look at this")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        settle()
        assertNull(app.composing)
        makeAgain()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}
