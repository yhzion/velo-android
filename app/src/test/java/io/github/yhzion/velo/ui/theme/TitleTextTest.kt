package io.github.yhzion.velo.ui.theme

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A title draws its Nerd Fonts icons in the terminal's Nerd Font, and only those (#670). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TitleTextTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val icons = SpanStyle(fontFamily = FontFamily.Monospace)

    @Test fun theIconsAreTheNerdFontsBlocksAndNothingElse() {
        // A first, a last and a middle code point of each kind of set, the omp icons above the BMP among them.
        for (point in listOf(0xE000, 0xE0A0, 0xE0B0, 0xE0CA, 0xE5FA, 0xE700, 0xEA60, 0xEE00, 0xF013, 0xF120, 0xF2FF, 0xF385,
            0xF400, 0xF533, 0xF0001, 0xF011C, 0xF06D6, 0xF1AF0)) assertTrue("U+%X".format(point), isNerdFontIcon(point))
        // Letters, Hangul, the braille spinner, π, an emoji, the PUA outside the sets, and the ends of the sets' gaps.
        for (point in listOf('A'.code, '~'.code, '가'.code, 0x2800, 0x28FF, 'π'.code, 0x1F600, 0xE00B, 0xE0C9, 0xE0CB,
            0xE1FF, 0xE959, 0xF386, 0xF534, 0xF8FF, 0xF0000, 0xF1AF1, 0x10C0DE)) assertFalse("U+%X".format(point), isNerdFontIcon(point))
    }

    @Test fun aTitleWithIconsGetsTheNerdFontOverTheIconsAlone() {
        // U+F011C is a surrogate pair: its run takes both halves; two icons that follow each other make one run.
        val title = "\uDB80\uDD1C ISSUE: 제목 \uF120\uF013 end"
        assertEquals(listOf(0..1, 13..14), nerdFontIconRuns(title))
        val text = titleText(title) { icons }
        assertEquals(title, text.text)
        assertEquals(listOf(0 to 2, 13 to 15), text.spanStyles.map { it.start to it.end })
        assertTrue(text.spanStyles.all { it.item == icons })
    }

    @Test fun aTitleWithoutIconsIsThePlainTextAndReadsNoFont() {
        for (title in listOf("", "build", "~\\Projects", "π ⠼ topic", "예제 제목 🙂")) {
            val text = titleText(title) { error("no icon in \"$title\" needs the font") }
            assertEquals(title, text.text)
            assertTrue(text.spanStyles.isEmpty() && text.paragraphStyles.isEmpty())
        }
    }

    @Test fun aNameLeavesTheIconsAndTheSpacesAfterThemOut() {
        assertEquals("ISSUE: build", withoutNerdFontIcons("\uDB80\uDD1C ISSUE: build"))
        assertEquals("ISSUE: build done", withoutNerdFontIcons("ISSUE: \uF120\uF013 build \uDB80\uDD1C done"))
        assertEquals("build", withoutNerdFontIcons("build \uF120"))
        // Only icons leave nothing, for the name to give way to the next one.
        assertEquals("", withoutNerdFontIcons("\uF120 \uDB80\uDD1C"))
        // A title without icons, or with PUA code points outside the sets, stays as it is.
        for (title in listOf("", "build", "~\\Projects", "π ⠼ topic", "예제 제목 🙂", "\uF8FF x")) {
            assertEquals(title, withoutNerdFontIcons(title))
        }
    }

    @Test fun anIconLeavesTheTitlesLineAsItIs() {
        var styles = emptyList<Pair<String, TextStyle>>()
        compose.setContent {
            VeloTheme {
                val type = VeloTheme.type
                // The sidebar's tab and session titles and the caption's title, at their natural lines.
                styles = listOf("body" to type.body.naturalLines(), "header" to type.header.naturalLines(), "caption" to type.caption.naturalLines())
                Column {
                    for ((name, style) in styles) {
                        Text(rememberTitleText("ISSUE: build"), Modifier.testTag("$name-plain"), style = style, maxLines = 1)
                        Text(rememberTitleText("\uDB80\uDD1C ISSUE: build \uF120"), Modifier.testTag("$name-icon"), style = style, maxLines = 1)
                    }
                }
            }
        }
        // The icons' font is read off the main thread: until it is there, the title is drawn plain.
        compose.waitUntil(10_000) { styles.isNotEmpty() && styles.all { (name, _) -> layout("$name-icon").layoutInput.text.spanStyles.isNotEmpty() } }
        for ((name, _) in styles) {
            val plain = layout("$name-plain")
            val icon = layout("$name-icon")
            assertTrue("$name: the plain title has no span", plain.layoutInput.text.spanStyles.isEmpty())
            assertNotNull("$name: the icon is in the Nerd Font", icon.layoutInput.text.spanStyles.firstOrNull()?.item?.fontFamily)
            assertEquals("$name: line height", plain.size.height, icon.size.height)
            assertEquals("$name: baseline", plain.firstBaseline, icon.firstBaseline, 0f)
        }
    }

    private fun layout(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        return layouts.first()
    }
}
