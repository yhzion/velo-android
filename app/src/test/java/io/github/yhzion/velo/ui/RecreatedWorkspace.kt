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
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.paletteRowTag
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.RuleChain
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A workspace in an activity that Android makes again ([makeAgain]), as it does for a new system font size: what a person
 * had open is there in the new one (#1312, #1359, #1367).
 */
abstract class RecreatedWorkspace {
    protected val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    protected lateinit var scenario: ActivityScenario<ComponentActivity>
    internal lateinit var app: AppController
    internal lateinit var conn: HostConnection
    internal lateinit var launches: PaneNotificationLaunches
    internal lateinit var input: TerminalInputView
    protected var workspaceShown by mutableStateOf(true)
    protected val file = Uri.parse("content://test.files/document/notes")

    protected fun state(pane: String) = UiState(status = "connected", server = "studio", session = "s", window = "w", focused = pane,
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
            val editor = remember { TerminalInputView(context).also { input = it } }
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

    protected fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        compose.waitForIdle()
    }

    /** What Android does for a new font size: the activity goes, keeping its state, and another takes its place. */
    protected fun makeAgain() {
        scenario.recreate()
        settle()
    }

    protected fun provide(input: InputStream) {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        ShadowContentResolver.registerProviderInternal("test.files", NamedDocument("notes.txt"))
        shadowOf(resolver).registerInputStream(file, input)
    }

    /** A document whose read tells [entered] and waits for [release]. */
    protected fun heldRead(entered: CountDownLatch, release: CountDownLatch) = object : InputStream() {
        override fun read(): Int {
            entered.countDown()
            release.await(30, TimeUnit.SECONDS)
            return -1
        }
    }

    protected fun openPalette() {
        compose.runOnIdle { input.onPaletteShortcut!!.invoke() }
        settle()
    }

    /** Runs the command palette's [command]. */
    protected fun palette(command: String) {
        openPalette()
        compose.onNode(hasSetTextAction() and hasContentDescription("Command Palette")).performTextInput(command)
        settle()
        compose.onNodeWithTag(paletteRowTag(command)).performClick()
        settle()
    }

    /** The picker the new activity was asked to open, or the one before it. */
    protected fun asked(): Intent {
        lateinit var asked: Intent
        scenario.onActivity { asked = shadowOf(it).nextStartedActivityForResult.intent }
        return asked
    }

    /** What the picker gives back for [asked]: to the activity that is there now. */
    protected fun answer(asked: Intent) {
        scenario.onActivity { shadowOf(it).receiveResult(asked, Activity.RESULT_OK, Intent().setData(file)) }
        settle()
    }

    protected fun waitFor(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}
