package io.github.yhzion.velo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.ActionMode
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.R
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.CoreListener
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The menu of a row in the file browser a pane shows (#1394). A long press and a secondary click on a row ask the core
 * for that row's menu at the pressed pixel, once a gesture; the answer shows the entry's name and its rows, and a row
 * chosen sends its action once, Copy Path copying the row's path here as well. A row that takes no menu, a `none`
 * answer and a reply that did not come keep the word and the text tools, closing the ask; an ask that went (its
 * gesture was taken away, a scroll, another finger, a new size, a second ask, a gesture in any pane of the same
 * connection, loss of focus, typing, or the core says it is no longer current) shows nothing and closes once.
 * A `none` that comes once its long press was dragged keeps the word and the range the drag made. The core is
 * [ShadowRowMenuCore]: the row menu is [ShadowVeloCore]'s five hooks, which each test sets over a real
 * [io.github.yhzion.velo.HostConnection] that is connected.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [ShadowRowMenuCore::class], instrumentedPackages = [CorePackage])
class PaneRowMenuTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val window = WindowInfo("w", label = "files", layout = LayoutNode(block = "a"))
    /** The same tab split in two: the file browser `a` on the left, a shell `b` that takes no row menu on the right. */
    private val splitWindow = WindowInfo("w", label = "files", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))
    private var focused by mutableStateOf("a")
    private lateinit var input: TerminalInputView
    private lateinit var conn: HostConnection
    /** The gates a test holds a worker on; each is let go when a test ends, so none outlives it. */
    private val gates = mutableListOf<CountDownLatch>()

    @Before @After fun forget() {
        ShadowRowMenuCore.reset()
        ShadowVeloCore.rowAt = null
        ShadowVeloCore.rowFetch = null
        ShadowVeloCore.rowCurrent = null
        ShadowVeloCore.rowRun = null
        ShadowVeloCore.rowClose = null
        gates.forEach { it.countDown() }
        gates.clear()
    }

    /** A connected remote with one tab, whose one pane `a` is a file browser. */
    private fun state() = UiState(status = "connected", server = "velo", session = "s", window = window.id, focused = "a",
        windows = listOf(window),
        sessions = listOf(SessionInfo("s", "build", listOf(TabInfo(window.id, label = "files", block = "a", panes = 1, terminalBlocks = listOf("a"))))),
        blocks = mapOf("a" to BlockInfo(title = "Files")))

    /** The same remote, its tab [splitWindow]: the file browser `a` and a shell `b`, side by side. */
    private fun split() = UiState(status = "connected", server = "velo", session = "s", window = window.id, focused = "a",
        windows = listOf(splitWindow),
        sessions = listOf(SessionInfo("s", "build", listOf(TabInfo(window.id, label = "files", block = "a", panes = 2, terminalBlocks = listOf("a", "b"))))),
        blocks = mapOf("a" to BlockInfo(title = "Files"), "b" to BlockInfo(title = "shell")))

    /** The workspace with the file browser's pane; the pane's view. */
    private fun pane(): PaneSurfaceView = show(state(), window).getValue("a")

    /** The workspace over the panes of [state] in [shown]; each pane's view by its block, Robolectric's missing surface callback delivered. */
    private fun show(state: UiState, shown: WindowInfo): Map<String, PaneSurfaceView> {
        compose.setContent {
            val conn = rememberFakeConnection(state)
            this.conn = conn
            val context = LocalContext.current
            input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                Box {
                    AndroidView({ input }, Modifier.size(1.dp))
                    WindowPanes(conn, shown, focused, 4.dp, 4.dp, input, preview = false, controls = true,
                        haptics = false, handles = null, returning = emptySet(), focusMark = { 1f },
                        onFinger = {}, onFocus = { focused = it })
                }
            }
        }
        return compose.runOnIdle {
            (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().associateBy { it.block }.onEach { (_, view) ->
                // Robolectric lays out the SurfaceView without delivering the native surface callback.
                view.surfaceChanged(view.holder, android.graphics.PixelFormat.OPAQUE, view.width, view.height)
            }
        }
    }

    /** A gate a worker waits on until the test lets it go. */
    private fun gate() = CountDownLatch(1).also { gates += it }

    /**
     * The core's row menu: the row under any pixel of a pane has the next ticket where [row] says so (0, a pane that
     * takes none, elsewhere), `rowMenu` answers [fetch] for it on the worker (which may wait on a gate), the ticket is
     * [current] while a test says so, and a run [runs]. What was asked, fetched, run and closed is kept by
     * [ShadowRowMenuCore].
     */
    private fun core(
        fetch: (Long) -> String?, current: (Long) -> Boolean = { true }, runs: Boolean = true, row: (String) -> Long = { ShadowRowMenuCore.next() },
    ) {
        ShadowVeloCore.rowAt = { block, x, y -> ShadowRowMenuCore.asked += "$block $x $y"; row(block) }
        ShadowVeloCore.rowFetch = { ShadowRowMenuCore.fetched += it; fetch(it) }
        ShadowVeloCore.rowCurrent = { ShadowRowMenuCore.currents += it; current(it) }
        ShadowVeloCore.rowRun = { ticket, item -> ShadowRowMenuCore.ran += (ticket to item); runs }
        ShadowVeloCore.rowClose = { ShadowRowMenuCore.closed += it }
    }

    /** The server's menu of the entry at [path]: Open, a separator, Rename (which cannot be done now) and Copy Path. */
    private fun menu(path: String) = """{"status":"ok","path":"$path","rows":[{"title":"Open"},{"separator":true},""" +
        """{"title":"Rename","disabledReason":"Nothing is selected."},{"title":"Copy Path","copyPath":true}]}"""

    /** A pointer's [action] at ([x], [y]), [at] ms after [since]: a mouse's [buttons] (none on its up), or another [tool]. */
    private fun event(
        action: Int, x: Float, y: Float, since: Long, at: Long, buttons: Int = MotionEvent.BUTTON_PRIMARY, meta: Int = 0,
        tool: Int = MotionEvent.TOOL_TYPE_MOUSE, source: Int = InputDevice.SOURCE_MOUSE,
    ): MotionEvent {
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y }
        val pressed = if (action == MotionEvent.ACTION_UP || tool != MotionEvent.TOOL_TYPE_MOUSE) 0 else buttons
        return MotionEvent.obtain(since, since + at, action, 1, arrayOf(props), arrayOf(coords), meta, pressed, 1f, 1f, 1, 0, source, 0)
    }

    private fun finger(action: Int, x: Float, y: Float, since: Long, at: Long) =
        event(action, x, y, since, at, tool = MotionEvent.TOOL_TYPE_FINGER, source = InputDevice.SOURCE_TOUCHSCREEN)

    /** A mouse click with [buttons] at ([x], [y]). */
    private fun click(view: PaneSurfaceView, x: Float, y: Float, buttons: Int = MotionEvent.BUTTON_PRIMARY) {
        val at = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, at, 0, buttons))
        view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, x, y, at, 20, buttons))
    }

    /** A finger's tap at ([x], [y]). */
    private fun tap(view: PaneSurfaceView, x: Float, y: Float) {
        val at = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, x, y, at, 0))
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_UP, x, y, at, 40))
    }

    /** A finger goes down at ([x], [y]), is held past the long press, and is let go. */
    private fun longPress(view: PaneSurfaceView, x: Float, y: Float) {
        val held = ViewConfiguration.getLongPressTimeout() + 100L
        val at = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, x, y, at, 0))
        idleFor(held)
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_UP, x, y, at, held))
    }

    /** The uptime the finger [press]ed went down at: the [step]s that follow are of that gesture. */
    private var pressedAt = 0L

    /** A finger goes down at ([x], [y]) and is held past the long press: its gesture is still under way. */
    private fun press(view: PaneSurfaceView, x: Float, y: Float) {
        pressedAt = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, x, y, pressedAt, 0))
        idleFor(ViewConfiguration.getLongPressTimeout() + 100L)
    }

    /** The finger [press]ed moves to ([x], [y]), or is let go there ([MotionEvent.ACTION_UP]), [later] ms after the long press. */
    private fun step(view: PaneSurfaceView, action: Int, x: Float, y: Float, later: Long) =
        view.dispatchTouchEvent(finger(action, x, y, pressedAt, ViewConfiguration.getLongPressTimeout() + 100L + later))

    /** What `b` does while `a` waits for its answer, and what ends it once the answer came: null when nothing is left down. */
    private class OnB(val name: String, val make: (PaneSurfaceView) -> (() -> Unit)?)

    /** The gesture under way is taken away: the window lost focus, another pointer came. */
    private fun cancel(view: PaneSurfaceView, x: Float, y: Float) {
        val at = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(event(MotionEvent.ACTION_CANCEL, x, y, at, 10))
    }

    /** A finger goes down at ([x], [y]) and a second one joins it. */
    private fun secondFinger(view: PaneSurfaceView, x: Float, y: Float) {
        val at = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, x, y, at, 0))
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
            MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y }, MotionEvent.PointerCoords().apply { this.x = x + 40f; this.y = y + 30f })
        val down = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        view.dispatchTouchEvent(MotionEvent.obtain(at, at + 10, down, 2, props, coords, 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0))
    }

    /** A mouse's wheel turns a notch away from the user over ([x], [y]). */
    private fun wheel(view: PaneSurfaceView, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; setAxisValue(MotionEvent.AXIS_VSCROLL, -1f) }
        view.onGenericMotionEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE, 0))
    }

    /** The main looper runs what is due in the next [ms]. */
    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Past the time a second tap would have made a double tap. */
    private fun pastDoubleTap() = idleFor(ViewConfiguration.getDoubleTapTimeout() + 50L)

    /** The text tools the pane's view opened: Android's floating ActionMode, kept by the window's decor view. */
    private fun tools(): ActionMode? {
        val decor = input.rootView
        val field = decor.javaClass.getDeclaredField("mFloatingActionMode").apply { isAccessible = true }
        return field.get(decor) as ActionMode?
    }

    private fun says(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    /** Waits for [done], running main on each look, so an answer a worker posted is shown or acted on. */
    private fun until(done: () -> Boolean) = compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); done() }
    private fun await(text: String) = until { says(text) }
    private fun gone(text: String) = until { !says(text) }

    /**
     * Every answer the row menu's workers fetched is on main: no more than [alive] of those workers is left (a held
     * one; HostConnection names them `row-menu`), and main ran what the others posted. For an answer that does
     * nothing, which nothing shows.
     */
    private fun delivered(alive: Int = 0) {
        until { Thread.getAllStackTraces().keys.count { it.name == "row-menu" } <= alive }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The clipboard holds [text] now. */
    private fun keep(view: PaneSurfaceView, text: String) {
        (view.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("test", text))
    }

    /** No word was selected, no click and no pan was sent. */
    private fun nothingElse() = assertEquals(emptyList<String>(), ShadowRowMenuCore.words + ShadowRowMenuCore.clicks + ShadowRowMenuCore.pans)

    /** On the screen is the menu of `zeta.txt`: its name, then Open, Rename (not to be chosen) and Copy Path, each under the last. */
    private fun menuIsTheRows() {
        await("Copy Path")
        compose.waitForIdle()
        val tops = listOf("zeta.txt", "Open", "Rename", "Copy Path").map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals("the name, then the rows in the server's order, one under the other", tops.sorted(), tops)
        compose.onNodeWithText("Open").assertIsEnabled()
        compose.onNodeWithText("Rename").assertIsNotEnabled().assert(hasText("Nothing is selected."))
        compose.onNodeWithText("Copy Path").assertIsEnabled()
        assertNull("the row menu is no text tools", tools())
    }

    private val ZETA = "/t/sub/zeta.txt"

    @Test fun aSecondaryClickAndALongPressOnAFileRowAskOnceAtThePressedPixelAndShowTheNameThenTheRows() {
        core({ menu(ZETA) })
        val view = pane()
        keep(view, "kept")
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        assertEquals("asked at the press, and not again at the release", listOf("a 50.0 30.0"), ShadowRowMenuCore.asked.toList())
        await("Copy Path")
        compose.waitForIdle()
        assertEquals(listOf(1L), ShadowRowMenuCore.fetched.toList())
        menuIsTheRows()
        assertEquals("nothing is copied by opening", "kept", clipboardText(view.context))
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        nothingElse()

        // A press outside lets the menu go: the core is told, nothing runs, and the press is no tap.
        compose.runOnIdle { tap(view, 20f, 90f) }
        gone("Copy Path")
        compose.waitForIdle()
        assertEquals(listOf(1L), ShadowRowMenuCore.closed.toList())
        assertTrue(ShadowRowMenuCore.ran.isEmpty())

        // A finger held on a row asks anew, at its pixel, and shows the same menu.
        compose.runOnIdle { pastDoubleTap(); longPress(view, 20f, 90f) }
        await("Copy Path")
        assertEquals(listOf("a 50.0 30.0", "a 20.0 90.0"), ShadowRowMenuCore.asked.toList())
        assertEquals(listOf(1L, 2L), ShadowRowMenuCore.fetched.toList())
        menuIsTheRows()
        assertEquals("kept", clipboardText(view.context))
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        nothingElse()
        assertTrue("no block action, key or text", ShadowRowMenuCore.commands.none { "blockAction" in it } && ShadowRowMenuCore.keys.isEmpty() && ShadowRowMenuCore.texts.isEmpty())
    }

    @Test fun aRowThatTakesNoMenuKeepsTheTextToolsAndTheWordAndFetchesNothing() {
        core({ menu(ZETA) }, row = { 0L })
        val view = pane()
        compose.runOnIdle {
            click(view, 50f, 50f, MotionEvent.BUTTON_SECONDARY)
            checkNotNull(tools()) { "a secondary click opens the text tools" }
            // A tap while the text tools are open only closes them.
            tap(view, 30f, 120f)
            pastDoubleTap()
            longPress(view, 20f, 45f)
        }
        compose.waitForIdle()
        assertEquals(listOf("a 50.0 50.0", "a 20.0 45.0"), ShadowRowMenuCore.asked.toList())
        assertEquals(listOf("a 20.0 45.0"), ShadowRowMenuCore.words.toList())
        assertTrue("no menu is fetched, run or closed", ShadowRowMenuCore.fetched.isEmpty() && ShadowRowMenuCore.ran.isEmpty() && ShadowRowMenuCore.closed.isEmpty())
        assertFalse(says("Copy Path"))
        assertEquals(emptyList<String>(), ShadowRowMenuCore.clicks + ShadowRowMenuCore.pans)
    }

    @Test fun aNoneAnswerAnUnreadableOneAndAThrownFetchKeepTheTextToolsAndTheWordAndCloseTheAsk() {
        val answers: List<Pair<String, (Long) -> String?>> = listOf(
            "none" to { """{"status":"none"}""" },
            "unreadable" to { "not an answer" },
            "thrown" to { throw IllegalStateException("the reply did not come") },
        )
        // Two asks for each answer: the secondary click's, then the long press's.
        core({ answers[((it - 1) / 2).toInt()].second(it) })
        val view = pane()
        for ((i, answer) in answers.withIndex()) {
            compose.runOnIdle { click(view, 50f, 50f, MotionEvent.BUTTON_SECONDARY) }
            until { tools() != null }
            assertEquals("${answer.first}: each ask closes once", (1L..(2L * i + 1)).toList(), ShadowRowMenuCore.closed.toList())
            compose.runOnIdle { tap(view, 30f, 120f); pastDoubleTap() }
            until { tools() == null }
            compose.runOnIdle { longPress(view, 20f, 45f) }
            until { ShadowRowMenuCore.words.size == i + 1 }
            assertEquals((1L..(2L * i + 2)).toList(), ShadowRowMenuCore.closed.toList())
            // The shadow records the word but may have no selection. Do not send a tap into the pane.
            compose.runOnIdle { tools()?.finish(); pastDoubleTap() }
            until { tools() == null }
        }
        assertEquals(listOf("a 20.0 45.0", "a 20.0 45.0", "a 20.0 45.0"), ShadowRowMenuCore.words.toList())
        assertFalse(says("Copy Path") || says("zeta.txt"))
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        assertEquals(emptyList<String>(), ShadowRowMenuCore.clicks + ShadowRowMenuCore.pans)
    }

    @Test fun aPaneWithASelectionOrAnImageKeepsItsTextToolsAndAsksForNoMenu() {
        core({ menu(ZETA) })
        val view = pane()
        // The pane holds a text selection: the secondary click's tools act on it.
        ShadowRowMenuCore.selected = true
        compose.runOnIdle { click(view, 50f, 50f, MotionEvent.BUTTON_SECONDARY) }
        until { tools() != null }
        compose.runOnIdle { tap(view, 30f, 120f); pastDoubleTap() }
        until { tools() == null }
        // An image lies under the pointer: a secondary click and a long press on it offer View image.
        ShadowRowMenuCore.image = true
        compose.runOnIdle { click(view, 60f, 50f, MotionEvent.BUTTON_SECONDARY) }
        until { tools()?.menu?.findItem(R.id.view_terminal_image) != null }
        compose.runOnIdle { tap(view, 30f, 120f); pastDoubleTap() }
        until { tools() == null }
        compose.runOnIdle { longPress(view, 60f, 50f) }
        compose.waitForIdle()
        assertTrue("a long press on the image offers View image", tools()?.menu?.findItem(R.id.view_terminal_image) != null)
        assertTrue("no menu is asked, fetched, run or closed", ShadowRowMenuCore.asked.isEmpty() && ShadowRowMenuCore.fetched.isEmpty() &&
            ShadowRowMenuCore.ran.isEmpty() && ShadowRowMenuCore.closed.isEmpty())
        assertEquals(emptyList<String>(), ShadowRowMenuCore.words + ShadowRowMenuCore.clicks)
        assertFalse(says("Copy Path"))
    }

    @Test fun copyPathRunsOnceCopiesTheRowsPathAndNothingElseIsSent() {
        core({ menu(ZETA) })
        val view = pane()
        keep(view, "kept")
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        await("Copy Path")
        compose.waitForIdle()
        assertEquals("kept", clipboardText(view.context))
        // Rename cannot be done now: choosing it runs nothing, and the menu stays.
        compose.onNodeWithText("Rename").assertIsNotEnabled().performClick()
        compose.waitForIdle()
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        await("Copy Path")
        // Two taps on Copy Path before the menu can go: one run, and one copy after it.
        val press = checkNotNull(compose.onNodeWithText("Copy Path").fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.action) { "Copy Path can be chosen" }
        compose.runOnIdle { press(); press() }
        gone("Copy Path")
        assertEquals(listOf(1L to 3), ShadowRowMenuCore.ran.toList())
        assertEquals(ZETA, clipboardText(view.context))
        assertTrue("a run closes nothing", ShadowRowMenuCore.closed.isEmpty())
        assertTrue("no block action, key or text", ShadowRowMenuCore.commands.none { "blockAction" in it } && ShadowRowMenuCore.keys.isEmpty() && ShadowRowMenuCore.texts.isEmpty())
        nothingElse()
    }

    @Test fun aRunTheCoreRefusesCopiesNothingAndClosesTheAsk() {
        core({ menu(ZETA) }, runs = false)
        val view = pane()
        keep(view, "kept")
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        await("Copy Path")
        compose.onNodeWithText("Copy Path").performClick()
        gone("Copy Path")
        assertEquals(listOf(1L to 3), ShadowRowMenuCore.ran.toList())
        assertEquals("kept", clipboardText(view.context))
        assertEquals(listOf(1L), ShadowRowMenuCore.closed.toList())
    }

    @Test fun anAnswerTheCoreSaysIsNotCurrentOrSaysIsStaleOpensNothingAndSendsNothing() {
        val stale = """{"status":"stale"}"""
        // The first and third asks are no longer current when answered; the second is answered stale.
        core({ if (it == 2L) stale else menu(ZETA) }, current = { it != 1L && it != 3L })
        val view = pane()
        for (ticket in 1L..3L) {
            compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
            until { ShadowRowMenuCore.currents.size >= ticket.toInt() }
            compose.waitForIdle()
            assertFalse(says("Copy Path") || says("zeta.txt"))
            assertNull("no text tools", tools())
            assertTrue("nothing runs; the ask that was answered is closed", ShadowRowMenuCore.ran.isEmpty())
            assertEquals((1L..ticket).toList(), ShadowRowMenuCore.closed.toList())
        }
        nothingElse()
        assertEquals(listOf(1L, 2L, 3L), ShadowRowMenuCore.currents.toList())
        // The pane takes a menu after them.
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
    }

    @Test fun anAnswerHeldPastTheGestureSEndOpensNothingAndASecondAskShowsItsOwnAnswerAlone() {
        val first = gate()
        val second = gate()
        val alpha = """{"status":"ok","path":"/t/alpha.txt","rows":[{"title":"Open"}]}"""
        core({ if (it == 1L) { first.await(10, TimeUnit.SECONDS); menu(ZETA) } else { second.await(10, TimeUnit.SECONDS); alpha } })
        val view = pane()
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        until { ShadowRowMenuCore.fetched.size == 1 }
        // The gesture is taken away, and a second ask is made, before either answer comes.
        compose.runOnIdle { cancel(view, 50f, 30f); click(view, 60f, 40f, MotionEvent.BUTTON_SECONDARY) }
        until { ShadowRowMenuCore.fetched.size == 2 }
        first.countDown()
        delivered(alive = 1)
        compose.waitForIdle()
        assertFalse("the first ask's answer opens no menu", says("zeta.txt") || says("Copy Path"))
        assertNull("nor text tools", tools())
        assertEquals("the ask whose gesture went is closed; the second is open", listOf(1L), ShadowRowMenuCore.closed.toList())
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        // The second ask's answer shows its own menu, and nothing else.
        second.countDown()
        await("alpha.txt")
        compose.waitForIdle()
        assertTrue(says("Open"))
        assertFalse(says("zeta.txt") || says("Rename"))
        assertEquals(listOf("a 50.0 30.0", "a 60.0 40.0"), ShadowRowMenuCore.asked.toList())
        assertEquals(listOf(1L, 2L), ShadowRowMenuCore.fetched.toList())
        assertEquals(listOf(1L), ShadowRowMenuCore.closed.toList())
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        assertNull(tools())
        nothingElse()
    }

    @Test fun anAnswerHeldPastAScrollAFingerANewSizeOpensNothing() {
        val gates = (1..4).associateWith { gate() }
        core({ gates[it.toInt()]?.let { held -> held.await(10, TimeUnit.SECONDS) }; menu(ZETA) })
        val view = pane()
        val events = listOf<Pair<String, (PaneSurfaceView) -> Unit>>(
            "a wheel scroll" to { wheel(it, 40f, 40f) },
            "a second finger" to { secondFinger(it, 30f, 40f) },
            "a new finger alone" to { it.dispatchTouchEvent(finger(MotionEvent.ACTION_DOWN, 30f, 40f, SystemClock.uptimeMillis(), 0)) },
            "a new surface size" to { it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width / 2, it.height) },
        )
        for ((ticket, happening) in events.withIndex()) {
            compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
            until { ShadowRowMenuCore.fetched.size == ticket + 1 }
            compose.runOnIdle { happening.second(view) }
            gates[ticket + 1]!!.countDown()
            delivered()
            compose.waitForIdle()
            assertFalse("${happening.first} before the answer: no menu", says("zeta.txt") || says("Copy Path"))
            assertNull("${happening.first} before the answer: no text tools", tools())
            assertEquals("the ask that went is closed, and nothing runs", (1L..(ticket + 1)).toList(), ShadowRowMenuCore.closed.toList())
            assertTrue(ShadowRowMenuCore.ran.isEmpty())
        }
        assertTrue("an ask that went is not asked about", ShadowRowMenuCore.currents.isEmpty())
        assertTrue(ShadowRowMenuCore.words.isEmpty() && ShadowRowMenuCore.clicks.isEmpty())
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
    }

    @Test fun anAnswerHeldPastAGestureOfAnotherPaneOfTheConnectionOpensNothingSelectsNothingAndTakesTheKeysFromNoPane() {
        val none = """{"status":"none"}"""
        // Each ask of `a` waits for its own gate, and the core says each of its tickets is current whenever asked.
        val answers = CopyOnWriteArrayList<String>()
        val gates = (1L..12L).associateWith { gate() }
        core({ gates.getValue(it).await(10, TimeUnit.SECONDS); answers[it.toInt() - 1] }, current = { true },
            row = { block -> if (block == "a") ShadowRowMenuCore.next() else 0L })
        val views = show(split(), splitWindow)
        val a = views.getValue("a")
        val b = views.getValue("b")
        val asks = listOf<Pair<String, (PaneSurfaceView) -> Unit>>(
            "a secondary click" to { click(it, 50f, 30f, MotionEvent.BUTTON_SECONDARY) },
            "a long press" to { longPress(it, 20f, 45f) },
        )
        val onB = listOf(
            // The press is left down: `b` takes the keys only once its click is made, so they stay with `a` meanwhile.
            OnB("a primary press", { view ->
                val at = SystemClock.uptimeMillis()
                view.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 30f, 40f, at, 0))
                val up: () -> Unit = { view.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 30f, 40f, at, 20)) }
                up
            }),
            OnB("a primary click", { view -> click(view, 30f, 40f); null }),
            OnB("a right click its row takes no menu for, so its text tools", { view -> click(view, 30f, 40f, MotionEvent.BUTTON_SECONDARY); null }),
        )
        for ((answerName, answer) in listOf("a menu" to menu(ZETA), "none" to none))
            for ((askName, ask) in asks) for (gesture in onB) {
                answers += answer
                val ticket = answers.size.toLong()
                val because = "$answerName for $askName on a, held past ${gesture.name} on b"
                compose.runOnIdle { ask(a) }
                until { ShadowRowMenuCore.fetched.size == ticket.toInt() }
                var end: (() -> Unit)? = null
                compose.runOnIdle { end = gesture.make(b) }
                compose.waitForIdle()
                val keysWith = focused
                val toolsBefore = tools()
                gates.getValue(ticket).countDown()
                delivered()
                compose.waitForIdle()
                assertFalse("$because: no menu on a", says("zeta.txt") || says("Copy Path"))
                assertSame("$because: no text tools of a's; b's own stand as they were", toolsBefore, tools())
                assertEquals("$because: the answer takes the keys from no pane", keysWith, focused)
                assertEquals("$because: a's ask is closed once", (1L..ticket).toList(), ShadowRowMenuCore.closed.toList())
                assertTrue("$because: nothing runs and no word is chosen", ShadowRowMenuCore.ran.isEmpty() && ShadowRowMenuCore.words.isEmpty())
                compose.runOnIdle { end?.invoke() }
                compose.waitForIdle()
                assertFalse("$because, b's gesture ended: no menu on a", says("zeta.txt") || says("Copy Path"))
                assertEquals("$because, b's gesture ended: a's ask is closed once", (1L..ticket).toList(), ShadowRowMenuCore.closed.toList())
            }
        assertEquals("each of a's twelve asks was made once, at its pixel", 12, ShadowRowMenuCore.asked.count { it.startsWith("a ") })
        assertEquals("b's four right clicks asked the core, each for no ticket", List(4) { "b 30.0 40.0" }, ShadowRowMenuCore.asked.filter { it.startsWith("b ") }.toList())
        assertTrue("only b clicked, by its own gestures", ShadowRowMenuCore.clicks.all { it.startsWith("b ") })
        assertTrue("a chose no word, moved no grip, panned nothing and ran nothing",
            ShadowRowMenuCore.words.isEmpty() && ShadowRowMenuCore.moves.isEmpty() && ShadowRowMenuCore.pans.isEmpty() && ShadowRowMenuCore.ran.isEmpty())
        assertEquals("every ask of a closed once", (1L..12L).toList(), ShadowRowMenuCore.closed.toList())
    }

    /** Each interruption is the only event between a fetched ask and its answer; the core still says the ticket is current. */
    private fun heldAnswersAreDropped(
        interruptions: List<Pair<String, (PaneSurfaceView) -> Unit>>, restore: (PaneSurfaceView) -> Unit = {},
    ) {
        val answers = listOf("a menu" to menu(ZETA), "none" to """{"status":"none"}""")
        val asks = listOf<Pair<String, (PaneSurfaceView) -> Unit>>(
            "a secondary click" to { click(it, 50f, 30f, MotionEvent.BUTTON_SECONDARY) },
            "a long press" to { longPress(it, 20f, 45f) },
        )
        val casesPerAnswer = asks.size * interruptions.size
        val held = List(answers.size * casesPerAnswer) { gate() }
        core({ ticket ->
            val index = (ticket - 1).toInt()
            if (index in held.indices) {
                held[index].await(10, TimeUnit.SECONDS)
                answers[index / casesPerAnswer].second
            } else menu(ZETA)
        })
        val view = pane()
        var ticket = 0L
        for ((answerName, _) in answers) for ((askName, ask) in asks) for ((interruption, interrupt) in interruptions) {
            ticket++
            val because = "$answerName for $askName held past $interruption"
            compose.runOnIdle { ask(view) }
            until { ShadowRowMenuCore.fetched.size == ticket.toInt() }
            compose.runOnIdle { interrupt(view) }
            val closed = (1L..ticket).toList()
            assertEquals("$because: the interruption closes the ask before the answer", closed, ShadowRowMenuCore.closed.toList())
            held[ticket.toInt() - 1].countDown()
            delivered()
            compose.waitForIdle()
            assertFalse("$because: no menu", says("zeta.txt") || says("Copy Path"))
            assertNull("$because: no text tools", tools())
            assertTrue("$because: no word is selected and nothing runs", ShadowRowMenuCore.words.isEmpty() && ShadowRowMenuCore.ran.isEmpty())
            assertEquals("$because: the ask closes only once", closed, ShadowRowMenuCore.closed.toList())
            compose.runOnIdle { restore(view) }
        }
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
    }

    @Test fun anAnswerHeldPastWindowFocusLossOpensNothingAndSelectsNothing() {
        heldAnswersAreDropped(
            interruptions = listOf("window focus loss" to { it.rootView.dispatchWindowFocusChanged(false) }),
            restore = { it.rootView.dispatchWindowFocusChanged(true) },
        )
    }

    @Test fun anAnswerHeldPastAnotherFieldTakingTheKeysOpensNothingAndSelectsNothing() {
        var field: EditText? = null
        heldAnswersAreDropped(listOf("another field taking the keys" to { view ->
            // In the same window, as the docked sidebar's filter and a pane's find field are: the window keeps its focus.
            val other = field ?: EditText(view.context).also { field = it; (view.rootView as ViewGroup).addView(it, 100, 40) }
            input.connection = conn // As the workspace sets it.
            assertTrue("the terminal input has the keys", input.requestFocus() && input.isFocused)
            assertTrue("the ask stands until they go", ShadowRowMenuCore.closed.size == ShadowRowMenuCore.fetched.size - 1)
            assertTrue("the other field takes them", other.requestFocus() && !input.isFocused)
        }))
    }

    @Test fun anAnswerHeldPastATypedKeyOrTextOrAPasteOpensNothingAndSelectsNothing() {
        heldAnswersAreDropped(listOf(
            "a typed key" to { view -> conn.key(view.block, KeyEvent.KEYCODE_A, 0, 'a'.code, KeyEvent.ACTION_DOWN) },
            "typed text" to { view -> assertTrue(conn.sendText(view.block, "typed")) },
            "a paste" to { view -> assertTrue(conn.paste(view.block, "pasted", confirmed = false)) },
        ))
        assertEquals(List(4) { Triple("a", KeyEvent.KEYCODE_A, KeyEvent.ACTION_DOWN) }, ShadowRowMenuCore.keys.toList())
        assertEquals(List(4) { listOf("a" to "typed", "a" to "pasted") }.flatten(), ShadowRowMenuCore.texts.toList())
    }

    @Test fun keysPressedBeforeTheGestureKeepTheAskWhenAModifierRepeatsAndTheyAreLetGo() {
        val held = gate()
        core({ held.await(10, TimeUnit.SECONDS); menu(ZETA) })
        val view = pane()
        val sent = mutableListOf<Triple<String, Int, Int>>()
        // [action] as the terminal input sends it: 2 is a repeat.
        fun key(code: Int, action: Int) {
            conn.key(view.block, code, 0, 0, action)
            sent += Triple("a", code, action)
        }
        compose.runOnIdle {
            key(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.ACTION_DOWN)
            key(KeyEvent.KEYCODE_A, KeyEvent.ACTION_DOWN)
            click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY)
        }
        until { ShadowRowMenuCore.fetched.size == 1 }
        for ((because, code, action) in listOf(
            Triple("a held modifier repeats", KeyEvent.KEYCODE_SHIFT_LEFT, 2),
            Triple("the modifier is let go", KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.ACTION_UP),
            Triple("the letter is let go", KeyEvent.KEYCODE_A, KeyEvent.ACTION_UP),
        )) {
            compose.runOnIdle { key(code, action) }
            assertTrue("$because: the ask still stands", ShadowRowMenuCore.closed.isEmpty())
        }
        held.countDown()
        menuIsTheRows()
        assertEquals("the pane got each of them", sent, ShadowRowMenuCore.keys.toList())
    }

    @Test fun aShownMenuStaysOpenWhenItsPanesWindowLosesFocus() {
        core({ menu(ZETA) })
        val view = pane()
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
        // The menu's own Dialog takes the pane window's focus.
        compose.runOnIdle { view.rootView.dispatchWindowFocusChanged(false) }
        compose.waitForIdle()
        assertTrue("the menu is still shown", says("Copy Path"))
        assertTrue("the shown ticket is not closed in the core", ShadowRowMenuCore.closed.isEmpty())
    }

    @Test fun aShownMenuGoesWithItsConnectionAndANewLinkDoesNotBringItBack() {
        core({ menu(ZETA) })
        val view = pane()
        keep(view, "kept")
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
        compose.runOnIdle { conn.publish(state().copy(status = "reconnecting")) }
        until { !says("Copy Path") }
        assertEquals("the menu closes once", listOf(1L), ShadowRowMenuCore.closed.toList())
        compose.runOnIdle { conn.publish(state()) }
        until { conn.connected }
        compose.waitForIdle()
        assertFalse("the menu of the link that went stays gone", says("Copy Path"))
        assertTrue("nothing ran", ShadowRowMenuCore.ran.isEmpty())
        assertEquals("kept", clipboardText(view.context))
        compose.runOnIdle { click(view, 50f, 30f, MotionEvent.BUTTON_SECONDARY) }
        menuIsTheRows()
    }

    @Test fun aNoneAnswerHeldPastALongPressDraggedAndLetGoKeepsTheWordAndTheRangeTheDragMade() {
        val held = gate()
        core({ held.await(10, TimeUnit.SECONDS); """{"status":"none"}""" })
        ShadowRowMenuCore.wordSelects = true
        val view = pane()
        compose.runOnIdle { press(view, 50f, 50f) }
        until { ShadowRowMenuCore.fetched.size == 1 }
        // The finger drags past a tap's reach and is let go before the answer comes: nothing is chosen meanwhile.
        compose.runOnIdle {
            step(view, MotionEvent.ACTION_MOVE, 130f, 75f, 10)
            step(view, MotionEvent.ACTION_MOVE, 150f, 80f, 20)
            step(view, MotionEvent.ACTION_UP, 165f, 90f, 30)
        }
        compose.waitForIdle()
        assertTrue("nothing is chosen while the answer is awaited", ShadowRowMenuCore.words.isEmpty() && ShadowRowMenuCore.moves.isEmpty() && tools() == null)
        held.countDown()
        delivered()
        compose.waitForIdle()
        // The word the press was on, and the range the drag made of it: its end where the finger was let go.
        assertEquals(listOf("a 50.0 50.0"), ShadowRowMenuCore.words.toList())
        assertEquals(listOf("a false 130.0 75.0", "a false 165.0 90.0"), ShadowRowMenuCore.moves.toList())
        assertNotNull("the word's tools over the range", tools())
        assertTrue("the range stands", ShadowRowMenuCore.selected)
        assertEquals("the ask is closed once", listOf(1L), ShadowRowMenuCore.closed.toList())
        assertFalse(says("zeta.txt") || says("Copy Path"))
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        assertEquals("no click, no pan", emptyList<String>(), ShadowRowMenuCore.clicks + ShadowRowMenuCore.pans)
        assertTrue("no key or text", ShadowRowMenuCore.keys.isEmpty() && ShadowRowMenuCore.texts.isEmpty())
    }

    @Test fun aNoneAnswerHeldPastALongPressStillDraggedKeepsTheRangeAndTheDragGoesOn() {
        val held = gate()
        core({ held.await(10, TimeUnit.SECONDS); """{"status":"none"}""" })
        ShadowRowMenuCore.wordSelects = true
        val view = pane()
        compose.runOnIdle { press(view, 50f, 50f) }
        until { ShadowRowMenuCore.fetched.size == 1 }
        compose.runOnIdle { step(view, MotionEvent.ACTION_MOVE, 130f, 75f, 10) }
        compose.waitForIdle()
        // The answer comes with the finger still down: the word and the range so far, and the drag is not lost.
        held.countDown()
        delivered()
        compose.waitForIdle()
        assertEquals(listOf("a 50.0 50.0"), ShadowRowMenuCore.words.toList())
        assertEquals(listOf("a false 130.0 75.0"), ShadowRowMenuCore.moves.toList())
        assertNotNull("the word's tools over the range", tools())
        compose.runOnIdle { step(view, MotionEvent.ACTION_MOVE, 150f, 80f, 20); step(view, MotionEvent.ACTION_UP, 165f, 90f, 30) }
        compose.waitForIdle()
        assertEquals("the drag went on to where the finger was let go", listOf("a false 130.0 75.0", "a false 150.0 80.0", "a false 165.0 90.0"), ShadowRowMenuCore.moves.toList())
        assertEquals("one word, the one the press was on", listOf("a 50.0 50.0"), ShadowRowMenuCore.words.toList())
        assertNotNull("the tools stay over the range", tools())
        assertTrue(ShadowRowMenuCore.selected)
        assertEquals(listOf(1L), ShadowRowMenuCore.closed.toList())
        assertFalse(says("zeta.txt") || says("Copy Path"))
        assertTrue(ShadowRowMenuCore.ran.isEmpty())
        assertEquals(emptyList<String>(), ShadowRowMenuCore.clicks + ShadowRowMenuCore.pans)
        assertTrue(ShadowRowMenuCore.keys.isEmpty() && ShadowRowMenuCore.texts.isEmpty())
    }
}

/**
 * The native core for [PaneRowMenuTest]: as [ShadowVeloCore] where the connection needs it, and for the row menu,
 * which [ShadowVeloCore]'s five hooks answer (`rowAt`, `rowFetch`, `rowCurrent`, `rowRun` and `rowClose` there). A hook
 * left null is a row that takes no menu, a remote that did not answer, a ticket that is not current, a run refused and
 * nothing to close. The pane holds a text selection while [selected] and an image over (20, 20) to (120, 80) while
 * [image]. Each command, key and text the pane was sent, each word a long press selected, each grip it moved, and each
 * click and pan are kept; a test clears them.
 */
@Implements(VeloCore::class)
class ShadowRowMenuCore {
    companion object {
        private const val IMAGE = """{"id":7,"generation":2}"""
        /** The range of a word the pane is said to hold, in the shape of `paneSelectionBounds`: start left/bottom, end right/bottom. */
        private val WORD_RANGE = intArrayOf(0, 30, 100, 60)

        /** Each `rowMenuAt` as `block x y`, and each `rowMenu` and `rowMenuCurrent` by ticket. A worker writes too, so the lists take that. */
        val asked = CopyOnWriteArrayList<String>()
        val fetched = CopyOnWriteArrayList<Long>()
        val currents = CopyOnWriteArrayList<Long>()
        /** Each `rowMenuRun` as ticket and row, and each `rowMenuClose` by ticket. */
        val ran = CopyOnWriteArrayList<Pair<Long, Int>>()
        val closed = CopyOnWriteArrayList<Long>()
        /** Each command, key (as block, code and action) and text (as block and text) the pane was sent. */
        val commands = CopyOnWriteArrayList<String>()
        val keys = CopyOnWriteArrayList<Triple<String, Int, Int>>()
        val texts = CopyOnWriteArrayList<Pair<String, String>>()
        /** Each word a long press selected, each click and each pan, as `block x y`. */
        val words = mutableListOf<String>()
        val clicks = mutableListOf<String>()
        val pans = mutableListOf<String>()
        /** Each move of a selection's grip, as `block start x y`. */
        val moves = mutableListOf<String>()
        /** The pane holds a text selection, over [range] once a grip moved it; an image lies over (20, 20) to (120, 80). */
        @Volatile var selected = false
        @Volatile var image = false
        /** A long press's word selects, as the core's does, so its grips can be dragged; off, a word is only recorded. */
        @Volatile var wordSelects = false
        private var range: IntArray? = null
        private var tickets = 0L

        fun reset() {
            asked.clear()
            fetched.clear()
            currents.clear()
            ran.clear()
            closed.clear()
            commands.clear()
            keys.clear()
            texts.clear()
            words.clear()
            clicks.clear()
            pans.clear()
            moves.clear()
            selected = false
            image = false
            wordSelects = false
            range = null
            tickets = 0L
        }

        /** The next ticket a row is given, 1, 2, 3...; on main, where `rowMenuAt` is asked. */
        fun next(): Long = ++tickets

        private fun over(x: Float, y: Float) = x >= 20f && x <= 120f && y >= 20f && y <= 80f

        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long =
            ShadowVeloCore.start(listener, caDirs, fontScaleDp)
        @JvmStatic @Implementation fun destroy(core: Long) = ShadowVeloCore.destroy(core)
        @JvmStatic @Implementation fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long =
            ShadowVeloCore.questionPollMs(remotes, reconnectingSince, asking, now)
        @JvmStatic @Implementation fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean =
            ShadowVeloCore.firstDialWaits(sshLogin, nodeStarting, sshReady)
        @JvmStatic @Implementation fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean =
            ShadowVeloCore.dialsWhenSshReady(sshLogin, nodeStarting)
        @JvmStatic @Implementation fun reconnectingSince(previous: Long, status: Int, now: Long): Long =
            ShadowVeloCore.reconnectingSince(previous, status, now)

        @JvmStatic @Implementation fun command(core: Long, json: String): Long {
            commands += json
            return 0L
        }
        @JvmStatic @Implementation fun key(core: Long, block: String, keyCode: Int, metaState: Int, unicode: Int, action: Int, plain: Int) {
            keys += Triple(block, keyCode, action)
        }
        @JvmStatic @Implementation fun sendText(core: Long, block: String, text: String): Boolean {
            texts += block to text
            return true
        }
        @JvmStatic @Implementation fun paste(core: Long, block: String, text: String, confirmed: Boolean): Boolean {
            texts += block to text
            return true
        }

        // The row menu, as ShadowVeloCore's hooks answer it.
        @JvmStatic @Implementation fun rowMenuAt(core: Long, block: String, x: Float, y: Float): Long = ShadowVeloCore.rowMenuAt(core, block, x, y)
        @JvmStatic @Implementation fun rowMenu(core: Long, ticket: Long): String? = ShadowVeloCore.rowMenu(core, ticket)
        @JvmStatic @Implementation fun rowMenuRun(core: Long, ticket: Long, item: Int): Boolean = ShadowVeloCore.rowMenuRun(core, ticket, item)
        @JvmStatic @Implementation fun rowMenuClose(core: Long, ticket: Long) = ShadowVeloCore.rowMenuClose(core, ticket)
        @JvmStatic @Implementation fun rowMenuCurrent(core: Long, ticket: Long): Boolean = ShadowVeloCore.rowMenuCurrent(core, ticket)

        // A pointer's step selects nothing here: the selection is the pane's own while `selected`.
        @JvmStatic @Implementation fun panePointerSelect(core: Long, block: String, step: Int, x: Float, y: Float, clicks: Int, extend: Boolean): Int = 0
        @JvmStatic @Implementation fun paneHasSelection(core: Long, block: String): Boolean = selected
        @JvmStatic @Implementation fun paneSelectionBounds(core: Long, block: String): IntArray? = if (selected) range ?: WORD_RANGE else null
        @JvmStatic @Implementation fun paneSelectedText(core: Long, block: String): String = if (selected) "alpha one" else ""
        @JvmStatic @Implementation fun paneClearSelection(core: Long, block: String) { selected = false; range = null }
        @JvmStatic @Implementation fun paneSelectWord(core: Long, block: String, x: Float, y: Float) {
            words += "$block $x $y"
            if (wordSelects) { selected = true; range = WORD_RANGE.copyOf() }
        }
        /** The range with the moved grip at the point, as the core's `Pane.moveSelectionHandle` answers; none while the pane holds no selection. */
        @JvmStatic @Implementation fun paneMoveSelectionHandle(core: Long, block: String, start: Boolean, x: Float, y: Float): IntArray? {
            moves += "$block $start $x $y"
            if (!selected) return null
            val moved = range ?: WORD_RANGE
            return (if (start) intArrayOf(x.toInt(), y.toInt(), moved[2], moved[3]) else intArrayOf(moved[0], moved[1], x.toInt(), y.toInt())).also { range = it }
        }
        @JvmStatic @Implementation fun paneClick(core: Long, block: String, x: Float, y: Float): Boolean {
            clicks += "$block $x $y"
            return true
        }
        @JvmStatic @Implementation fun panePan(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) { pans += "$block $xPx $yPx" }
        @JvmStatic @Implementation fun panePointerScroll(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) { pans += "$block $xPx $yPx" }
        @JvmStatic @Implementation fun paneImageAt(core: Long, block: String, x: Float, y: Float): String? = if (image && over(x, y)) IMAGE else null
    }
}
