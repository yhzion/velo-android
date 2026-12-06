package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.SystemCalls
import io.github.yhzion.velo.fidelity.fakeConnection
import io.github.yhzion.velo.ui.theme.UiSize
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Each resize divider in a split tab is read by a screen reader between the two sides it separates —
 * after the preceding pane (and its Move button) and before the following pane — never first in the
 * window (#337). Covers left-right splits (with the rail on either edge and in RTL), top-bottom
 * splits (including a short top pane), narrow panes (both gap-only and full hit area), mixed splits
 * of three or more panes, squeezed panes under the keyboard, and the input-paused cover over a
 * disconnected split.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneDividerOrderTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var view: View
    private var conn: HostConnection? = null
    private var app: AppController? = null

    /** A screen reader is on before anything is composed: only then does Compose work out traversal order. */
    @Before fun screenReaderOn() {
        val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    @After fun destroy() {
        conn?.destroy()
        app?.destroy()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun leaf(block: String) = LayoutNode(block = block)
    private fun row(a: LayoutNode, b: LayoutNode, ratio: Float = 0.5f) = LayoutNode(dir = "row", ratio = ratio, first = a, second = b)
    private fun column(a: LayoutNode, b: LayoutNode, ratio: Float = 0.5f) = LayoutNode(dir = "column", ratio = ratio, first = a, second = b)

    @OptIn(ExperimentalComposeUiApi::class)
    private fun workspace(
        layout: LayoutNode,
        railOnLeft: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        size: UiSize = UiSize.Medium,
        focused: String = layout.blocks().first(),
        status: String = "connected",
    ) {
        val state = UiState(
            status = status,
            server = "velo",
            session = "s",
            window = "w1",
            focused = focused,
            windows = listOf(WindowInfo("w1", label = "one", layout = layout)),
        )
        val c = fakeConnection(ApplicationProvider.getApplicationContext(), state).also { conn = it }
        val a = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(onLeft = railOnLeft), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules()).also { app = it }
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(
                LocalLayoutDirection provides direction,
                LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalReorderRules provides FakeReorderRules(), LocalKeyLayoutRules provides UneditedKeyLayoutRules(),
            ) {
                VeloTheme(size) {
                    Box(Modifier.semantics { testTagsAsResourceId = true }) {
                        Workspace(a, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                            settingsOpen = false, onSettings = {}, onTailscale = {})
                    }
                }
            }
        }
        settle()
    }

    private fun keyboard(heightDp: Int) {
        val px = (heightDp * view.resources.displayMetrics.density).toInt()
        compose.runOnIdle {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px))
                .setVisible(WindowInsetsCompat.Type.ime(), px > 0)
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        settle()
    }

    /** Every resize divider node in the accessibility tree, with its AccessibilityNodeInfo. */
    private fun dividerNodes(): List<AccessibilityNodeInfo> = compose.runOnIdle {
        val provider = view.accessibilityNodeProvider ?: return@runOnIdle emptyList()
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            if (info.contentDescription?.toString()?.startsWith("Resize panes") == true) found += info
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        found
    }

    private data class PendingPane(val pane: PaneSurfaceView, val prev: Int, val next: Int)

    /**
     * The complete screen-reader traversal chain of the workspace window, including both Compose virtual nodes
     * (Move buttons, resize dividers, caption, key bar, rail) and the real AndroidViews (PaneSurfaceViews),
     * read from Compose's traversal-before / traversal-after extras.
     */
    private fun readingOrder(): List<String> = compose.runOnIdle {
        val provider = checkNotNull(view.accessibilityNodeProvider)
        val before = mutableMapOf<Int, Int>()
        val after = mutableMapOf<Int, Int>()
        val labels = mutableMapOf<Int, String>()

        fun labelOf(id: Int, info: AccessibilityNodeInfo): String {
            // The node's primary label without progress state ("50 percent.") so assertions are independent of ratio and locale.
            val said = Speech.said(view, info)
            if (said.isNotEmpty()) return said.first()
            return info.viewIdResourceName ?: "#$id"
        }

        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            labels[id] = labelOf(id, info)
            info.extras.getInt(TraversalBefore, -1).takeIf { it >= 0 }?.let { before[id] = it }
            info.extras.getInt(TraversalAfter, -1).takeIf { it >= 0 }?.let { after[id] = it }
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)

        // Include each PaneSurfaceView's AndroidViewHolder, which carries Compose's traversal extras via AndroidComposeView.
        // Resolve iteratively until a fixed point: when no Compose virtual node (such as a Move button) sits beside a pane,
        // its ID can only be learned once its neighbouring AndroidViewHolder is resolved.
        val pending = (view as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().map { pane ->
            val holder = checkNotNull(pane.parent as? View) { "PaneSurfaceView '${pane.contentDescription}' has no parent holder" }
            val holderInfo = checkNotNull(holder.createAccessibilityNodeInfo()) { "PaneSurfaceView '${pane.contentDescription}' holder has no AccessibilityNodeInfo" }
            PendingPane(
                pane = pane,
                prev = holderInfo.extras.getInt(TraversalAfter, -1),
                next = holderInfo.extras.getInt(TraversalBefore, -1),
            )
        }.toMutableList()
        while (pending.isNotEmpty()) {
            var resolvedAny = false
            val it = pending.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val fromPrev = entry.prev.takeIf { id -> id >= 0 }?.let(before::get)
                val fromNext = entry.next.takeIf { id -> id >= 0 }?.let(after::get)
                if (fromPrev != null && fromNext != null) {
                    assertEquals("conflicting traversal IDs for '${entry.pane.contentDescription}'", fromPrev, fromNext)
                }
                val ownId = fromPrev ?: fromNext ?: continue
                labels[ownId] = entry.pane.contentDescription?.toString() ?: "Pane#$ownId"
                if (entry.next >= 0) before[ownId] = entry.next
                if (entry.prev >= 0) after[ownId] = entry.prev
                it.remove()
                resolvedAny = true
            }
            if (!resolvedAny) break
        }
        assertTrue(
            "unresolved PaneSurfaceView(s) in traversal chain: ${pending.map { "${it.pane.contentDescription}(prev=${it.prev}, next=${it.next})" }}",
            pending.isEmpty(),
        )

        val heads = before.keys - before.values.toSet()
        assertEquals("single traversal chain head (heads=$heads, labels=$labels)", 1, heads.size)
        var node = heads.single()
        val order = mutableListOf(node)
        while (true) node = before[node]?.takeIf { it !in order }?.also(order::add) ?: break
        order.map { labels[it] ?: "#$it" }
    }

    /** The pane, Move-handle, and resize-divider stops from [order], preserving their relative order. */
    private fun paneStops(order: List<String>): List<String> =
        order.filter { it.matches(Regex("(Move )?Pane \\d.*")) || it.startsWith("Resize panes ") }

    private fun assertAllDividersFocusable(expectedCount: Int) {
        val dividers = dividerNodes()
        assertEquals("divider count", expectedCount, dividers.size)
        for (info in dividers) {
            assertTrue("divider '${info.contentDescription}' must be screenReaderFocusable so Compose includes it in traversal order",
                info.isScreenReaderFocusable)
        }
    }

    @Test fun leftRightDividerReadsBetweenItsPanesWithRailOnRight() {
        workspace(row(leaf("a"), leaf("b")), railOnLeft = false)
        val order = readingOrder()
        assertEquals("first item is Pane 1, not the divider or the rail:\n${order.joinToString("\n")}",
            "Pane 1, input target", order.first())
        val expectedPanes = listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2")
        assertEquals("panes and divider lead the window:\n${order.joinToString("\n")}",
            expectedPanes, order.take(expectedPanes.size))
        assertEquals("rail reads after panes, caption and key bar:\n${order.joinToString("\n")}",
            "Sidebar", order.last())
        assertAllDividersFocusable(1)
    }

    @Test fun leftRightDividerReadsBetweenItsPanesWithRailOnLeft() {
        workspace(row(leaf("a"), leaf("b")), railOnLeft = true)
        val order = readingOrder()
        assertTrue("first item is the rail's clock, not the divider (was '${order.first()}'):\n${order.joinToString("\n")}",
            order.first().matches(Regex("\\d{1,2}:\\d{2}")))
        val sidebarAt = order.indexOf("Sidebar")
        assertTrue("rail ends at Sidebar before panes:\n${order.joinToString("\n")}", sidebarAt > 0)
        val expectedPanes = listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2")
        assertEquals("panes and divider follow the rail:\n${order.joinToString("\n")}",
            expectedPanes, order.subList(sidebarAt + 1, sidebarAt + 1 + expectedPanes.size))
        assertAllDividersFocusable(1)
    }

    @Test fun topBottomDividerReadsBetweenItsPanesWithRailOnRight() {
        workspace(column(leaf("a"), leaf("b")), railOnLeft = false)
        val rightOrder = readingOrder()
        val expected = listOf("Pane 1, input target", "Move Pane 1", AboveBelow, "Pane 2", "Move Pane 2")
        assertEquals("rail on right:\n${rightOrder.joinToString("\n")}", expected, rightOrder.take(expected.size))
        assertAllDividersFocusable(1)
    }

    @Test fun topBottomDividerReadsBetweenItsPanesWithRailOnLeft() {
        workspace(column(leaf("a"), leaf("b")), railOnLeft = true)
        val order = readingOrder()
        val sidebarAt = order.indexOf("Sidebar")
        val expected = listOf("Pane 1, input target", "Move Pane 1", AboveBelow, "Pane 2", "Move Pane 2")
        assertEquals("rail on left:\n${order.joinToString("\n")}",
            expected, order.subList(sidebarAt + 1, sidebarAt + 1 + expected.size))
        assertAllDividersFocusable(1)
    }

    @Test fun topBottomDividerStaysAfterMoveButtonWhenTopPaneIsShort() {
        // Short top pane: the divider's 32dp hit area overlaps Move Pane 1 vertically.
        workspace(column(leaf("a"), leaf("b"), ratio = 0.08f), railOnLeft = false)
        val order = readingOrder()
        assertEquals("short top pane:\n${order.joinToString("\n")}",
            listOf("Pane 1, input target", "Move Pane 1", AboveBelow, "Pane 2", "Move Pane 2"),
            paneStops(order))
        assertAllDividersFocusable(1)
    }

    @Test fun mixedSplitLeftColumnAndRightPaneReadsEachDividerBetweenItsSides() {
        workspace(row(column(leaf("a"), leaf("b")), leaf("c")))
        val order = readingOrder()
        assertEquals("row(column(1, 2), 3):\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                AboveBelow,
                "Pane 2", "Move Pane 2",
                LeftRight,
                "Pane 3", "Move Pane 3",
            ),
            paneStops(order))
        assertAllDividersFocusable(2)
    }

    @Test fun mixedSplitLeftPaneAndRightColumnReadsEachDividerBetweenItsSides() {
        workspace(row(leaf("a"), column(leaf("b"), leaf("c"))))
        val order = readingOrder()
        assertEquals("row(1, column(2, 3)):\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                LeftRight,
                "Pane 2", "Move Pane 2",
                AboveBelow,
                "Pane 3", "Move Pane 3",
            ),
            paneStops(order))
        assertAllDividersFocusable(2)
    }

    @Test fun mixedSplitTopRowAndBottomPaneReadsEachDividerBetweenItsSides() {
        workspace(column(row(leaf("a"), leaf("b")), leaf("c"), ratio = 0.08f))
        val order = readingOrder()
        assertEquals("column(row(1, 2), 3) with short top row:\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                LeftRight,
                "Pane 2", "Move Pane 2",
                AboveBelow,
                "Pane 3", "Move Pane 3",
            ),
            paneStops(order))
        assertAllDividersFocusable(2)
    }

    @Test fun mixedSplitTopPaneAndBottomRowReadsEachDividerBetweenItsSides() {
        workspace(column(leaf("a"), row(leaf("b"), leaf("c"))))
        val order = readingOrder()
        assertEquals("column(1, row(2, 3)):\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                AboveBelow,
                "Pane 2", "Move Pane 2",
                LeftRight,
                "Pane 3", "Move Pane 3",
            ),
            paneStops(order))
        assertAllDividersFocusable(2)
    }

    @Test fun fourPaneGridReadsEachSubtreeAndDividerInOrder() {
        workspace(row(column(leaf("a"), leaf("b")), column(leaf("c"), leaf("d"))))
        val order = readingOrder()
        assertEquals("2x2 grid:\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                AboveBelow,
                "Pane 2", "Move Pane 2",
                LeftRight,
                "Pane 3", "Move Pane 3",
                AboveBelow,
                "Pane 4", "Move Pane 4",
            ),
            paneStops(order))
        assertAllDividersFocusable(3)
    }

    @Test fun leftRightDividerReadsBetweenItsPanesInRtl() {
        workspace(row(leaf("a"), leaf("b")), railOnLeft = false, direction = LayoutDirection.Rtl)
        val order = readingOrder()
        assertEquals("RTL left-right:\n${order.joinToString("\n")}",
            listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2"),
            paneStops(order))
        assertAllDividersFocusable(1)
    }

    @Test fun leftRightDividerReadsBetweenItsPanesWithRailOnLeftInRtl() {
        workspace(row(leaf("a"), leaf("b")), railOnLeft = true, direction = LayoutDirection.Rtl)
        val order = readingOrder()
        val sidebarAt = order.indexOf("Sidebar")
        assertTrue("rail precedes panes in RTL when rail is on left:\n${order.joinToString("\n")}", sidebarAt > 0)
        val expected = listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2")
        assertEquals("RTL rail on left:\n${order.joinToString("\n")}",
            expected, order.subList(sidebarAt + 1, sidebarAt + 1 + expected.size))
        assertAllDividersFocusable(1)
    }

    @Test fun narrowLeftPaneKeepsDividerAfterMoveButton() {
        // ratio = 0.05f puts the divider in gapOnly mode (bounds narrower than the 32dp hit area).
        workspace(row(leaf("a"), leaf("b"), ratio = 0.05f), railOnLeft = false)
        val order = readingOrder()
        assertEquals("narrow left pane:\n${order.joinToString("\n")}",
            listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2"),
            paneStops(order))
        assertAllDividersFocusable(1)
        val bounds = Rect().also(dividerNodes().single()::getBoundsInScreen)
        assertTrue("ratio 0.05f divider should be gapOnly (< 32dp), was ${bounds.width()}px",
            bounds.width() < 32f * view.resources.displayMetrics.density - 2f)
    }

    @Test fun narrowLeftPaneWithFullHitAreaKeepsDividerAfterMoveButton() {
        // Same narrow-left-pane layout with ratio just above the gapOnly threshold: the divider keeps its full 32dp hit area.
        workspace(row(leaf("a"), leaf("b"), ratio = 0.12f), railOnLeft = false)
        val order = readingOrder()
        assertEquals("narrow left pane (non-gapOnly):\n${order.joinToString("\n")}",
            listOf("Pane 1, input target", "Move Pane 1", LeftRight, "Pane 2", "Move Pane 2"),
            paneStops(order))
        assertAllDividersFocusable(1)
        val bounds = Rect().also(dividerNodes().single()::getBoundsInScreen)
        assertEquals("ratio 0.12f divider should keep its full 32dp hit area (not gapOnly)",
            32f * view.resources.displayMetrics.density, bounds.width().toFloat(), 1f)
    }

    @Test fun pausedInputCoverReadsAfterSplitPanes() {
        // While disconnected, panes stay readable with no Move buttons or dividers, and the input-paused capsule reads after the split group.
        // The capsule says the state once, from its text; its mark is silent (#343).
        workspace(row(leaf("a"), leaf("b")), railOnLeft = false, status = "reconnecting")
        val order = readingOrder()
        val expected = listOf(
            "Pane 1, input target",
            "Pane 2",
            "Reconnecting… · Input is paused",
        )
        assertEquals("paused input cover follows all panes:\n${order.joinToString("\n")}",
            expected, order.take(expected.size))
        assertEquals("no resize dividers while controls are off", 0, dividerNodes().size)

        // Only the phone loses its route: no new state or panes from the remote.
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cm = checkNotNull(context.getSystemService(ConnectivityManager::class.java))
        val system = shadowOf(cm)
        val route = checkNotNull(cm.activeNetwork)
        fun flushNetwork() {
            val read = CountDownLatch(1)
            SystemCalls.submit { read.countDown() }
            assertTrue(read.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
        }
        flushNetwork()
        val before = cm.activeNetworkInfo
        val callbacks = system.networkCallbacks
        system.setActiveNetworkInfo(null)
        compose.runOnIdle { callbacks.forEach { it.onLost(route) } }
        flushNetwork()
        assertTrue(checkNotNull(app).defaultNetwork.noNetwork)
        compose.onNodeWithContentDescription("Connection: No network").assertExists()
        compose.onNodeWithText("Reconnect").assertDoesNotExist()
        assertEquals(listOf("Pane 1, input target", "Pane 2", "No network · Input is paused"), readingOrder().take(3))

        system.setActiveNetworkInfo(before)
        val unvalidated = ShadowNetworkCapabilities.newInstance().apply { shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }
        compose.runOnIdle { callbacks.forEach { it.onAvailable(route); it.onCapabilitiesChanged(route, unvalidated) } }
        compose.onNodeWithText("Reconnecting… · Input is paused").assertExists()
        compose.onNodeWithContentDescription("Connection: Reconnecting…").assertExists()
        compose.onNodeWithText("Reconnect").assertExists()
    }

    @Config(qualifiers = "w895dp-h393dp-land-440dpi")
    @Test fun squeezedPanesUnderKeyboardKeepDividersInOrder() {
        workspace(row(leaf("a"), column(leaf("b"), column(leaf("c"), leaf("d")))), size = UiSize.Small)
        keyboard(249)
        val order = readingOrder()
        val stops = paneStops(order).map { if (it.startsWith("Pane 1, input target")) "Pane 1, input target" else it }
        assertEquals("squeezed under keyboard:\n${order.joinToString("\n")}",
            listOf(
                "Pane 1, input target", "Move Pane 1",
                LeftRight,
                "Pane 2", "Move Pane 2",
                AboveBelow,
                "Pane 3", "Move Pane 3",
                AboveBelow,
                "Pane 4", "Move Pane 4",
            ),
            stops)
        assertAllDividersFocusable(3)
    }

    private companion object {
        const val LeftRight = "Resize panes left and right"
        const val AboveBelow = "Resize panes above and below"
        const val TraversalBefore = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
        const val TraversalAfter = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALAFTER_VAL"
    }
}
