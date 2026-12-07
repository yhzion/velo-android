package io.github.yhzion.velo.fidelity

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import io.github.yhzion.velo.ui.connectionMark
import io.github.yhzion.velo.ui.inputPausedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every tile of the RailMark board ([RailMarkScenes]) is whole at each of the three widths the capture
 * ([FidelityCaptureTest]) draws it at — width and height, no tile clipped to a sliver or away, and the two capsules'
 * words whole, not cut to an ellipsis by `maxLines = 1` (#349, its second review): the board's tiles stand for the
 * app's parts, and a tile with a 0 box is a part the capture cannot measure. The scene's own arrangement is held
 * where the widths choose it: the folded height takes the icon's name beside its states and stacks the lower row,
 * the unfolded width keeps the name above and the two panels side by side.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RailMarkBoardTest(private val device: String, private val w: Int, private val h: Int) {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** The capsules' words: the same the app says over a paused pane ([inputPausedText]). */
    private val capsuleWords = listOf(
        "capsule-busy" to inputPausedText(connectionMark("reconnecting", removed = false)),
        "capsule-down" to inputPausedText(connectionMark("error", removed = false)),
    )

    @Test fun everyTileIsWholeAndTheCapsulesWordsAreNotCut() {
        RuntimeEnvironment.setQualifiers("w${w}dp-h${h}dp-420dpi")
        compose.setContent { RailMarkScenes.getValue("rail-mark")() }
        compose.waitForIdle()
        val nodes = compose.taggedNodes()
        // Every tile of the board has a box: nothing is clipped to a sliver or a height of 0 (#349's second review).
        for (n in nodes) assertTrue("$device ${w}x${h}dp: ${n.tag} is ${n.w} x ${n.h} dp, clipped away", n.w > 0f && n.h > 0f)
        // The mark tiles are the rail's 64 dp tiles; the name cells are the overview's 72 x 64.
        for (n in nodes.filter { it.tag.startsWith("rail-mark-") }) {
            assertEquals("$device ${w}x${h}dp: ${n.tag} tile width", 64f, n.w, 0.5f)
            assertEquals("$device ${w}x${h}dp: ${n.tag} tile height", 64f, n.h, 0.5f)
        }
        for (n in nodes.filter { it.tag.startsWith("overview-name-") }) {
            assertEquals("$device ${w}x${h}dp: ${n.tag} width", 72f, n.w, 0.5f)
            assertEquals("$device ${w}x${h}dp: ${n.tag} height", 64f, n.h, 0.5f)
        }
        // The lower row's arrangement, as the widths choose it: the phone's and the folded width's rows are narrower
        // than the 709.1 dp the two panels need side by side, so they stack (the capsule panel first); the unfolded
        // width's 725.0 dp row keeps one panel beside the other.
        val capsule = nodes.first { it.tag == "capsule-states" }
        val names = nodes.first { it.tag == "overview-names" }
        if (device == "open") assertEquals("$device ${w}x${h}dp: the two panels sit side by side", capsule.y, names.y, 1f)
        else assertTrue("$device ${w}x${h}dp: the two panels stack, the capsule panel first", names.y > capsule.y + 100f)
        // The capsule panel holds the down capsule whole (300.6 dp in 340.6 dp of panel), where a clipped row
        // squeezes the capsules to the space left and cuts their words (#349's second review).
        assertTrue("$device ${w}x${h}dp: capsule-states is ${capsule.w} dp wide, the down capsule's panel does not fit",
            capsule.w >= 340.0f)
        for ((tag, words) in capsuleWords) {
            val whole = if (tag == "capsule-busy") 284.2f else 300.6f
            val capsuleNode = nodes.first { it.tag == tag }
            assertTrue("$device ${w}x${h}dp: $tag is ${capsuleNode.w} dp wide, not the whole $whole", capsuleNode.w >= whole - 0.5f)
            // And the words are drawn whole: one line, and the line carries no ellipsis. hasVisualOverflow
            // does not serve here: a paragraph laid out with an ellipsis overflow reports it whether or not the
            // line was cut, and this one is laid out with maxLines = 1 and TextOverflow.Ellipsis (PaneArea).
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            val layout = results.single()
            assertEquals("$device ${w}x${h}dp: \"$words\" is on one line", 1, layout.lineCount)
            assertFalse("$device ${w}x${h}dp: \"$words\" is cut to an ellipsis", layout.multiParagraph.isLineEllipsized(0))
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}x{2}dp")
        fun devices(): List<Array<Any>> = Devices.map { (d, size) -> arrayOf(d, size.first, size.second) }
    }
}
