package io.github.yhzion.velo.fidelity

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sidebar scenes of #313 are drawn at Medium size like the other scenes and the boards (#314): a remote's row is
 * 56 high and its chevron sits in a 40×48 box. Drawn at the default Large size they come out 65.9 and 47.2×56.4.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class SidebarSceneSizeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun size(tag: String): Pair<Dp, Dp> {
        val node = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        return with(compose.density) { node.size.width.toDp() to node.size.height.toDp() }
    }

    private fun assertSizes(scene: String) {
        compose.setContent { FidelityScenes.getValue(scene)() }
        compose.waitForIdle()
        val (_, row) = size("remote-row-build-server")
        assertEquals("$scene: remote row height", 56f, row.value, 0.5f)
        val (w, h) = size("remote-collapse-build-server")
        assertEquals("$scene: chevron box width", 40f, w.value, 0.5f)
        assertEquals("$scene: chevron box height", 48f, h.value, 0.5f)
    }

    @Test fun theFoldSceneIsDrawnAtMediumSize() = assertSizes("sidebar-fold")

    @Test fun theEmptySceneIsDrawnAtMediumSize() = assertSizes("sidebar-empty")
}
