package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shape of a notice by its lines (#859): one line is the capsule it always was; more lines have room above and
 * under their words, in a rounded rectangle. Each is drawn over magenta, which a pixel off the notice shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class NoticeRowTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun aNoticeOfOneLineIsTheCapsuleOfItsOwnHeightAtEveryTextSize() {
        val fontScale = mutableStateOf(1f)
        var capsule = 0.dp
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                VeloTheme(UiSize.Medium) {
                    capsule = VeloTheme.sizes.capsule
                    Box(Modifier.background(Color.Magenta)) {
                        NoticeRow(Modifier.width(320.dp).testTag("notice"), "Moved to New Tab", "Undo") {}
                    }
                }
            }
        }
        compose.waitForIdle()
        for (scale in listOf(1f, 1.5f, 2f)) {
            fontScale.value = scale
            compose.waitForIdle()
            val at = "at text x$scale"
            val notice = compose.onNodeWithTag("notice")
            // Within half a pixel: each comes to its own whole pixels.
            assertEquals("$at: the notice's height, where a capsule is $capsule", capsule.value, notice.getBoundsInRoot().height.value, 0.5f)
            val pixels = notice.captureToImage().toPixelMap()
            assertEquals("$at: the corner is off the capsule", Color.Magenta, pixels[0, 0])
            assertTrue("$at: the middle of the end is on the capsule, ${pixels[0, pixels.height / 2]}",
                pixels[0, pixels.height / 2] != Color.Magenta)
        }
    }

    @Test fun aNoticeOfMoreLinesHasRoomAboveAndUnderItsWordsInARoundedRectangle() {
        var room = 0.dp
        var straight = 0
        compose.setContent {
            val density = LocalDensity.current
            VeloTheme(UiSize.Medium) {
                room = VeloTheme.space.s12
                // Along the top edge, past where a corner of the pill's radius ends.
                straight = with(density) { (VeloTheme.radii.pill + 4.dp).roundToPx() }
                Box(Modifier.background(Color.Magenta)) {
                    NoticeRow(Modifier.width(281.dp).testTag("notice"), BalanceNoticeText, null, lines = Int.MAX_VALUE) {}
                }
            }
        }
        compose.waitForIdle()
        val notice = compose.onNodeWithTag("notice")
        val words = compose.onNodeWithText(BalanceNoticeText, useUnmergedTree = true).getBoundsInRoot()
        // Within a pixel: the words' lines and each room come to their own whole pixels.
        assertEquals("the room above and under the words of more lines", (room * 2).value, (notice.getBoundsInRoot().height - words.height).value, 1f)
        val pixels = notice.captureToImage().toPixelMap()
        assertEquals("the corner is rounded", Color.Magenta, pixels[0, 0])
        assertTrue("the top edge is straight past the corner's radius: ${pixels[straight, 0]}", pixels[straight, 0] != Color.Magenta)
    }
}
