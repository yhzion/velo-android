package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * What a screen reader hears of the notices of the sidebar that covers the panes (#195), from the accessibility
 * events and nodes the Compose view hands a service, with TalkBack's rule: a content change whose source node is a
 * live region reads that node out, whatever changed. A notice that moves between the pane column and the sidebar is
 * not read again, and a keyboard that opens from the Filter field leaves that field the accessibility focus: Compose
 * leaves a node that another covers whole out of the tree, and TalkBack then puts the focus on the sidebar's first
 * item. An error notice says it is an error, as Velo's other errors do ("Error: …").
 */
@OptIn(ExperimentalLayoutApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class NoticeSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
    private lateinit var view: View
    private var conn: HostConnection? = null

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))
    private val missing = "The remote has no file at /data/local/nosuch/missing-file.txt."

    /** A screen reader is on, before anything is composed: Compose sends its events only then. */
    @Before fun screenReaderOn() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    private var app: AppController? = null

    @After fun destroyConnection() {
        conn?.destroy()
        app?.destroy()
    }

    private fun connection() = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }

    /** Lets Compose send the events it holds back (it sends them at most every 100 ms). */
    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun mark() = shadowOf(manager).sentAccessibilityEvents.size

    /**
     * What TalkBack reads out of the events sent since [from]: each content change whose source node is a live
     * region, as the words of that node and of all its descendants (TalkBack reads a live region's whole subtree).
     * The same words twice are read once: TalkBack skips words it says, has queued or said less than a second ago,
     * and Compose sends the events of one change within a few hundred ms. A move comes seconds after the notice
     * was first read, so that window does not hide it on the phone; here it starts after [from].
     */
    private fun readOut(from: Int): List<List<String>> = compose.runOnIdle {
        val provider = view.accessibilityNodeProvider
        shadowOf(manager).sentAccessibilityEvents.drop(from)
            .filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
            .mapNotNull { e -> sourceId(e).takeIf { it != Int.MAX_VALUE }?.let(provider::createAccessibilityNodeInfo) }
            .filter { it.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE }
            .map { subtreeWords(it) }
            .distinct()
    }

    /** The words of [info] and of every node under it, in tree order. */
    private fun subtreeWords(info: AccessibilityNodeInfo): List<String> {
        val provider = view.accessibilityNodeProvider
        val words = Speech.words(info).toMutableList()
        for (c in 0 until info.childCount) {
            val id = (AccessibilityNodeInfo::class.java.getMethod("getChildId", Int::class.javaPrimitiveType).invoke(info, c) as Long ushr 32).toInt()
            provider.createAccessibilityNodeInfo(id)?.let { words += subtreeWords(it) }
        }
        return words
    }

    /** The virtual view id of [event]'s source: the high half of its hidden source node id (Int.MAX_VALUE for none). */
    private fun sourceId(event: AccessibilityEvent): Int =
        (AccessibilityEvent::class.java.getMethod("getSourceNodeId").invoke(event) as Long ushr 32).toInt()

    private val device = DeviceRow("velo-phone", "Running", "Running", TailnetChip("Connected", Status.Ok))

    // The move: the pane column's notices ([PaneNotices]) or the sidebar's that covers the panes, as Workspace draws them.

    /** The notices of [c] over a pane column, or in the sidebar while [inSidebar] says so; returns the switch. */
    private fun movingNotices(c: HostConnection): MutableState<Boolean> {
        val inSidebar = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                VeloTheme {
                    val heard = remember { HeardNotices() }
                    if (inSidebar.value) Sidebar(device, emptyList(), Modifier.fillMaxSize(), actions(), notices = {
                        UploadToast(c, heard)
                        ErrorNotice(c, heard = heard)
                    }) else Box(Modifier.fillMaxSize()) {
                        val px = LocalDensity.current.density
                        PaneNotices({ Rect(0f, 0f, 393 * px, 700 * px) }, keyBar = { null }, padding = 16.dp, gap = 8.dp, lift = 0.dp,
                            modifier = Modifier.matchParentSize()) {
                            UploadToast(c, heard)
                            ErrorNotice(c, heard = heard)
                        }
                    }
                }
            }
        }
        settle()
        return inSidebar
    }

    @Test fun aNewNoticeIsReadOnce() {
        val c = connection()
        movingNotices(c)
        val from = mark()
        c.error = missing
        settle()
        assertEquals(listOf(listOf("Error: $missing")), readOut(from))
    }

    @Test fun aNoticeThatMovesIntoTheSidebarIsNotReadAgain() {
        val c = connection()
        val inSidebar = movingNotices(c)
        c.error = missing
        c.uploading = "Uploading report.pdf…"
        settle()
        val from = mark()
        inSidebar.value = true
        settle()
        assertEquals(emptyList<List<String>>(), readOut(from))
        // And back to the pane column, when the sidebar closes.
        val back = mark()
        inSidebar.value = false
        settle()
        assertEquals(emptyList<List<String>>(), readOut(back))
    }

    @Test fun anotherNoticeAfterAMoveIsRead() {
        val c = connection()
        val inSidebar = movingNotices(c)
        c.error = missing
        settle()
        inSidebar.value = true
        settle()
        val from = mark()
        c.error = "Could not open the file."
        settle()
        assertEquals(listOf(listOf("Error: Could not open the file.")), readOut(from))
    }

    @Test fun theSameWordsShownAgainAfterTheNoticeWentAreReadAgain() {
        val c = connection()
        val inSidebar = movingNotices(c)
        c.error = missing
        settle()
        inSidebar.value = true
        settle()
        c.error = null
        settle()
        val from = mark()
        c.error = missing
        settle()
        assertEquals(listOf(listOf("Error: $missing")), readOut(from))
    }

    // Notices that wait (#192): over a one-line pane with the keyboard up, at twice the text size, the upload toast
    // and the error notice do not fit side by side above the key bar, so the older waits behind the newer.

    private val uploading = "Uploading 17957915015754169069198214825020.png…"

    /**
     * The toast and the error notice of [c] over the Velvet's column in landscape with the keyboard up, at font scale 2,
     * or in the sidebar while the returned switch says so, as Workspace draws them.
     */
    private fun foldingNotices(c: HostConnection): MutableState<Boolean> {
        val inSidebar = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    VeloTheme {
                        val heard = remember { HeardNotices() }
                        if (inSidebar.value) Sidebar(device, emptyList(), Modifier.fillMaxSize(), actions(), notices = {
                            UploadToast(c, heard)
                            ErrorNotice(c, heard = heard)
                        }) else {
                            val px = LocalDensity.current.density
                            Box(Modifier.width(1088.dp).height(137.dp)) {
                                PaneNotices({ Rect(0f, 0f, 1088 * px, 32 * px) }, keyBar = { Rect(0f, 83 * px, 1088 * px, 120 * px) },
                                    padding = 16.dp, gap = 8.dp, lift = 0.dp, modifier = Modifier.matchParentSize()) {
                                    UploadToast(c, heard, waits = true)
                                    ErrorNotice(c, heard = heard, waits = true)
                                }
                            }
                        }
                    }
                }
            }
        }
        settle()
        return inSidebar
    }

    /** What a screen reader finds on screen now, node by node. */
    private fun found() = compose.runOnIdle { Speech.focusableNodes(view).map { it.second } }

    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    @Test fun aNoticeThatWaitsIsHiddenAndNotReadAgainWhenItComesBack() {
        val c = connection()
        foldingNotices(c)
        val first = mark()
        c.uploading = uploading
        settle()
        assertEquals(listOf(listOf(uploading)), readOut(first))
        val from = mark()
        c.error = missing
        settle()
        assertEquals("only the newer is read", listOf(listOf("Error: $missing")), readOut(from))
        assertEquals("the waiting toast is not found", listOf(listOf("Error: $missing")), found())
        val back = mark()
        c.error = null
        settle()
        assertEquals("the toast is back and not read again", emptyList<List<String>>(), readOut(back))
        assertEquals(listOf(listOf(uploading)), found())
        assertNoLiveRegion(compose.onNodeWithTag("toast").fetchSemanticsNode().config)
    }

    /**
     * A notice that is back from waiting is no live region: Compose here sends only a change of the whole tree as it
     * comes back, which TalkBack does not read out, but a change of its own would be.
     */
    private fun assertNoLiveRegion(config: androidx.compose.ui.semantics.SemanticsConfiguration) =
        assertTrue("no live region once it is back: $config", SemanticsProperties.LiveRegion !in config)

    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    @Test fun anErrorThatWaitsBehindANewerToastIsNotReadAgainWhenItComesBack() {
        val c = connection()
        foldingNotices(c)
        c.error = missing
        settle()
        val from = mark()
        c.uploading = uploading
        settle()
        assertEquals("only the newer is read", listOf(listOf(uploading)), readOut(from))
        assertEquals("the waiting error is not found", listOf(listOf(uploading)), found())
        val back = mark()
        c.uploading = null
        settle()
        assertEquals("the error is back and not read again", emptyList<List<String>>(), readOut(back))
        assertEquals(listOf(listOf("Error: $missing")), found())
        assertNoLiveRegion(compose.onNodeWithContentDescription("Error: $missing").fetchSemanticsNode().config)
    }

    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    @Test fun aNoticeThatCameWaitingIsReadOnceWhenItFirstShows() {
        val c = connection()
        foldingNotices(c)
        val first = mark()
        // Both at once: the toast, composed first, is the older and waits before it ever shows.
        c.uploading = uploading
        c.error = missing
        settle()
        assertEquals(listOf(listOf("Error: $missing")), readOut(first))
        val from = mark()
        c.error = null
        settle()
        assertEquals("read where it first shows", listOf(listOf(uploading)), readOut(from))
    }

    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    @Test fun aNoticeThatWaitedFromTheStartIsReadInTheSidebar() {
        // #192 review, M3: a toast that never showed in the pane column was never heard there.
        val c = connection()
        val inSidebar = foldingNotices(c)
        c.uploading = uploading
        c.error = missing
        settle()
        val from = mark()
        inSidebar.value = true
        settle()
        assertEquals("the toast is read where it first shows", listOf(listOf(uploading)), readOut(from))
        val back = mark()
        inSidebar.value = false
        settle()
        assertEquals("nothing is read again", emptyList<List<String>>(), readOut(back))
    }

    @Config(qualifiers = "w1200dp-h393dp-land-420dpi")
    @Test fun aMoveToTheSidebarAndBackKeepsWhichNoticeIsNewer() {
        // #192 review, M4: the error came first and waits behind the newer toast, before and after the move.
        val c = connection()
        val inSidebar = foldingNotices(c)
        c.error = missing
        settle()
        c.uploading = uploading
        settle()
        assertEquals(listOf(listOf(uploading)), found())
        inSidebar.value = true
        settle()
        inSidebar.value = false
        settle()
        assertEquals("the newer toast still shows", listOf(listOf(uploading)), found())
    }

    // The keyboard: it opens from the Filter field and leaves the sidebar shorter, with a notice in it.

    /** The sidebar [height] dp tall with the error notice of [c] in it; returns the height to change. */
    private fun sidebarWithNotice(c: HostConnection, height: Int): MutableState<Int> {
        val tall = mutableStateOf(height)
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                VeloTheme {
                    val heard = remember { HeardNotices() }
                    Box(Modifier.fillMaxWidth().height(tall.value.dp)) {
                        Sidebar(device, emptyList(), Modifier.fillMaxSize(), actions(), notices = {
                            UploadToast(c, heard)
                            ErrorNotice(c, Modifier.testTag("error"), heard = heard)
                        })
                    }
                }
            }
        }
        settle()
        c.error = missing
        settle()
        return tall
    }

    private fun filterId() = compose.onNode(hasSetTextAction()).fetchSemanticsNode().id

    @Test fun theFilterKeepsTheAccessibilityFocusWhenTheKeyboardOpens() {
        val c = connection()
        // The Velvet upright: 894 dp, and about 520 with Gboard up.
        val tall = sidebarWithNotice(c, 860)
        val filter = filterId()
        compose.runOnIdle { view.accessibilityNodeProvider.performAction(filter, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        settle()
        val from = mark()
        tall.value = 520
        settle()
        val node = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(filter) }
        assertTrue("the Filter field is still in the tree", node != null)
        assertTrue("the Filter field keeps the accessibility focus", node!!.isAccessibilityFocused)
        assertEquals("nothing read out again", emptyList<List<String>>(), readOut(from))
        val field = compose.onNodeWithTag("sidebar-filter").getBoundsInRoot()
        val error = compose.onNodeWithTag("error").getBoundsInRoot()
        assertTrue("the notice $error under the Filter field $field", error.top >= field.bottom)
    }

    /**
     * A sidebar whose head leaves no room for the Filter's band and the notices under it (#195): a split screen, or
     * a large display size. Focus on the Filter field at 860 dp, then the sidebar [to] dp tall: the field stays in
     * the tree with the focus. The head folds into the list (#209), so the notices go under the field, off the
     * toolbar's buttons; before, they lay over the list just above the field, and over Toggle Sidebar.
     */
    private fun theFilterKeepsTheFocusInAShortSidebar(to: Int, uploading: Boolean) {
        val c = connection()
        if (uploading) c.uploading = "Uploading report.pdf…"
        val tall = sidebarWithNotice(c, 860)
        val filter = filterId()
        compose.runOnIdle { view.accessibilityNodeProvider.performAction(filter, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        settle()
        val from = mark()
        tall.value = to
        settle()
        val node = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(filter) }
        assertTrue("the Filter field is still in the tree", node != null)
        assertTrue("the Filter field keeps the accessibility focus", node!!.isAccessibilityFocused)
        assertEquals("nothing read out again", emptyList<List<String>>(), readOut(from))
        val field = compose.onNodeWithTag("sidebar-filter").getBoundsInRoot()
        val error = compose.onNodeWithTag("error").getBoundsInRoot()
        assertTrue("the notice $error under the Filter field $field", error.top >= field.bottom)
        val toggle = compose.onNodeWithTag("sidebar-toggle").getBoundsInRoot()
        assertTrue("Toggle Sidebar $toggle clear of the notices from $error", toggle.bottom <= field.top)
        val toggleId = compose.onNodeWithTag("sidebar-toggle").fetchSemanticsNode().id
        assertTrue("Toggle Sidebar in the tree", compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(toggleId) } != null)
    }

    @Test fun theFilterKeepsTheFocusInAShortSidebarWithOneNotice() = theFilterKeepsTheFocusInAShortSidebar(241, uploading = false)

    @Test fun theFilterKeepsTheFocusInAShortSidebarWithTwoNotices() = theFilterKeepsTheFocusInAShortSidebar(300, uploading = true)

    // The workspace itself: the sidebar that covers the panes, and the keyboard that opens from its Filter field.

    /**
     * The workspace of [c], its sidebar open over the panes, an error notice in it and the Filter field with the
     * accessibility focus; returns the Filter's node id. The workspace once moved the notices to a box over the
     * window, bottom centre, while the keyboard was up: over the Filter field, which Compose then left out of what a
     * screen reader sees, so TalkBack put the focus on Toggle Sidebar; and composed anew, so it read them again.
     */
    private fun workspaceWithSidebarNotice(c: HostConnection): Int {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake()).also { this.app = it }
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                keyboardShown = WindowInsets.isImeVisible
                VeloTheme {
                    Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                        settingsOpen = false, onSettings = {}, onTailscale = {})
                }
            }
        }
        settle()
        compose.onNodeWithTag("rail-sidebar").performClick()
        settle()
        c.error = missing
        settle()
        val filter = filterId()
        compose.runOnIdle { view.accessibilityNodeProvider.performAction(filter, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        settle()
        return filter
    }

    /** Whether Compose sees the keyboard up, as the workspace reads it. */
    private var keyboardShown = false

    /** The keyboard up, as the window tells the view: the input method's inset, shown, [height] dp tall. */
    private fun keyboardUp(height: Int) = compose.runOnIdle {
        val px = (height * view.resources.displayMetrics.density).toInt()
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, insets)
    }

    @Test fun theWorkspaceKeepsTheSidebarsNoticeAndTheFilterFocusWhenTheKeyboardOpens() {
        val c = connection()
        val filter = workspaceWithSidebarNotice(c)
        val from = mark()
        // Gboard on the Velvet upright: about 374 dp of 894.
        keyboardUp(374)
        settle()
        assertTrue("the keyboard is up", compose.runOnIdle { keyboardShown })
        assertEquals("one error notice", 1, compose.onAllNodesWithContentDescription("Error: $missing").fetchSemanticsNodes().size)
        val sidebar = compose.onNodeWithTag("sidebar").getBoundsInRoot()
        val field = compose.onNodeWithTag("sidebar-filter").getBoundsInRoot()
        val notice = compose.onNodeWithContentDescription("Error: $missing").getBoundsInRoot()
        assertTrue("the notice $notice in the sidebar $sidebar", notice.left >= sidebar.left && notice.right <= sidebar.right &&
            notice.top >= sidebar.top && notice.bottom <= sidebar.bottom)
        assertTrue("the notice $notice off the Filter field $field", notice.bottom <= field.top || notice.top >= field.bottom)
        val node = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(filter) }
        assertTrue("the Filter field is still in the tree", node != null)
        assertTrue("the Filter field keeps the accessibility focus", node!!.isAccessibilityFocused)
        assertEquals("nothing read out again", emptyList<List<String>>(), readOut(from))
    }

    @Test fun anErrorNoticeSaysItIsAnError() {
        val c = connection()
        sidebarWithNotice(c, 860)
        val said = compose.runOnIdle { Speech.focusableNodes(view).map { it.second } }
        assertTrue("$said", listOf("Error: $missing") in said)
    }

    @Test fun aLongErrorCutOnScreenIsReadWhole() {
        // The screen shows two lines of it and an ellipsis (#227); a screen reader hears all of it, once.
        val longer = "Could not connect to the remote: ssh: handshake failed: ssh: unable to authenticate, " +
            "attempted methods [none publickey], no supported methods remain on the server."
        val c = connection()
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                    VeloTheme { Box(Modifier.width(300.dp)) { ErrorNotice(c) } }
                }
            }
        }
        settle()
        val from = mark()
        c.error = longer
        settle()
        assertEquals(listOf(listOf("Error: $longer")), compose.runOnIdle { Speech.focusableNodes(view).map { it.second } })
        assertEquals(listOf(listOf("Error: $longer")), readOut(from))
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(longer, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!(results)
        assertEquals("two lines on screen", 2, results.single().lineCount)
        assertTrue("cut with an ellipsis", results.single().isLineEllipsized(1))
    }

    @Test fun theNoteThatReplacesALoginsCancelIsNoError() {
        val c = connection()
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(),
            ) {
                view = LocalView.current
                VeloTheme { ErrorNotice(c, text = { needsAnswerText("studio") }) }
            }
        }
        settle()
        c.error = "Login canceled."
        settle()
        val said = compose.runOnIdle { Speech.focusableNodes(view).map { it.second } }
        assertEquals(listOf(listOf("studio needs your answer to connect.")), said)
    }

    private fun actions() = SidebarActions(
        toggleSidebar = {}, openSettings = {}, openPalette = {}, openDevice = {},
        selectRemote = {}, newSession = {}, renameRemote = {}, removeRemote = {}, sshDetails = {}, addRemote = {},
        found = emptyList(), addFound = {},
        selectSession = { _, _ -> }, newTab = { _, _ -> }, renameSession = { _, _ -> }, closeSession = { _, _ -> },
        selectTab = { _, _ -> }, renameTab = { _, _ -> }, moveTab = { _, _, _ -> }, closeTab = { _, _ -> },
        toggleDock = {},
    )
}
