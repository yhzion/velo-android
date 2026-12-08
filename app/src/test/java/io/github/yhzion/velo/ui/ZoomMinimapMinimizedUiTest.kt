package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import io.github.yhzion.velo.FakePaneMoveRules
import io.github.yhzion.velo.fakeEvenPaneRects
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.FloatingLayer
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On the folded screen the minimap lists the minimized panes last, and opens one on this device alone (#667). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ZoomMinimapMinimizedUiTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var zoomed by mutableStateOf("a")
    private var local by mutableStateOf<String?>(null)
    private val zooms = mutableListOf<String>()

    private fun show() = compose.setContent {
        val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")),
            zoomed = zoomed, floating = listOf(FloatingLayer("f", x = 0.1f, y = 0.1f, w = 0.3f, h = 0.3f)),
            minimized = true, minimizedBlocks = listOf("m"), minimizedLayers = listOf(listOf("m")))
        val state = UiState(
            status = "connected", session = "s", window = "w", windows = listOf(window),
            sessions = listOf(SessionInfo("s", tabs = listOf(TabInfo("w", label = "velo", program = "zsh", panes = 4)))),
            blocks = mapOf("a" to BlockInfo(title = "claude"), "b" to BlockInfo(title = "build"), "f" to BlockInfo(title = "htop"),
                "m" to BlockInfo(title = "logcat")),
        )
        val row = sessionGroups(state, false, emptySet(), false, "").single().rows.single()
        val map = zoomMap(window, false, minimized = listOf("m"), local = local, rules = fakeEvenPaneRects()) { null }
        val layer = remember { OverlayLayer() }
        VeloTheme {
            OverlayLayerBox(layer, Modifier.fillMaxSize()) {
                PaneCaption(row, true, ActivityReadState(), host = "studio", zoom = map,
                    paneName = { zoomPaneName(state, window, it) },
                    onZoom = { block -> map?.let { m -> chooseZoomed(m, block, { local = it }) { zooms += it } } })
            }
        }
    }

    @Test fun thePickerListsTheMinimizedPaneLastAndOpensItHereAlone() {
        show()
        compose.onNodeWithTag("caption-minimap").assertContentDescriptionEquals("Full screen, pane 1 of 4. Show panes")
        compose.onNodeWithTag("caption-minimap").performClick()
        // Not on the map, where it has no place: a capsule in its own row under it.
        compose.onNodeWithTag("minimap-picker-cell-m").assertDoesNotExist()
        compose.onNodeWithTag("minimap-picker-minimized-m").assertIsDisplayed().assertContentDescriptionEquals("Pane 4 of 4, logcat")
            .performClick()
        assertEquals("m", local)
        assertEquals(emptyList<String>(), zooms)
        // Open as the local view, the minimap shows it as the pane on screen.
        compose.onNodeWithTag("caption-minimap").assertContentDescriptionEquals("Full screen, pane 4 of 4. Show panes")
    }

    @Test fun aSwipeFromTheFloatingPaneOpensTheMinimizedOneHereAndTheNextZoomsTheFirstTiled() {
        zoomed = "f"
        show()
        compose.onNodeWithTag("caption-minimap").performTouchInput { swipeLeft() }
        assertEquals("m", local)
        assertEquals(emptyList<String>(), zooms)
        compose.waitForIdle()
        compose.onNodeWithTag("caption-minimap").performTouchInput { swipeLeft() }
        assertEquals(null, local)
        assertEquals(listOf("a"), zooms)
    }

    @Test fun aTiledPaneFromThePickerZoomsAsBefore() {
        show()
        compose.onNodeWithTag("caption-minimap").performClick()
        compose.onNodeWithTag("minimap-picker-cell-b").performClick()
        assertEquals(listOf("b"), zooms)
        assertEquals(null, local)
    }
}
