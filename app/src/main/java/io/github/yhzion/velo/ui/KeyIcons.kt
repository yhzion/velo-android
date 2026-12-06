package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import io.github.yhzion.velo.KeyMacro
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rememberKeyLegendFont

private fun keyVector(name: String, path: String): ImageVector = ImageVector.Builder(
    name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).addPath(
    pathData = PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black),
    strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
).build()

// Physical cursor directions do not mirror in RTL layouts. An arrow head on a bar or a bend has arms of 6, a plain arrow's of 7 (#218).
private val keyIcons = mapOf(
    "Tab" to keyVector("Tab", "M3 12 H17 M11 6 L17 12 L11 18 M21 5 V19"),
    // Tab turned round: the arrow runs to the bar at the start (#219).
    "BackTab" to keyVector("BackTab", "M21 12 H7 M13 6 L7 12 L13 18 M3 5 V19"),
    "Enter" to keyVector("Enter", "M20 4 V10 A4 4 0 0 1 16 14 H4 M10 8 L4 14 L10 20"),
    "Shift" to keyVector("Shift", "M12 3.5 L20.5 12 H16 V20 H8 V12 H3.5 Z"),
    // The key itself comes with #213.
    "Space" to keyVector("Space", "M4 10 V16 H20 V10"),
    "/" to keyVector("Slash", "M16 4 L8 20"),
    "~" to keyVector("Tilde", "M3 14 Q7 7 12 12 T21 10"),
    "$" to keyVector("Dollar", "M12 2 V22 M17 7 C16 5 14 5 12 5 C5 5 5 11 12 12 C19 13 19 19 12 19 C9 19 7 18 6 16"),
    "|" to keyVector("Pipe", "M12 4 V20"),
    "&" to keyVector("Ampersand", "M20 20 L8 9 C4 4 11 1 13 5 C16 10 4 12 5 17 C6 23 16 21 19 11"),
    ">" to keyVector("GreaterThan", "M5 5 L19 12 L5 19"),
    "-" to keyVector("Minus", "M5 12 H19"),
    "Left" to keyVector("Left", "M20 12 H4 M11 5 L4 12 L11 19"),
    "Right" to keyVector("Right", "M4 12 H20 M13 5 L20 12 L13 19"),
    "Up" to keyVector("Up", "M12 20 V4 M5 11 L12 4 L19 11"),
    "Down" to keyVector("Down", "M12 4 V20 M5 13 L12 20 L19 13"),
    // The four heads of the arrows, each pointing out from the middle, as far apart as the icon lets them stand (#669).
    "Arrows" to keyVector("Arrows", "M8.5 5.5 L12 2 L15.5 5.5 M8.5 18.5 L12 22 L15.5 18.5 M5.5 8.5 L2 12 L5.5 15.5 M18.5 8.5 L22 12 L18.5 15.5"),
    "PgUp" to keyVector("PageUp", "M6 11 L12 5 L18 11 M6 18 L12 12 L18 18"),
    "PgDn" to keyVector("PageDown", "M6 6 L12 12 L18 6 M6 13 L12 19 L18 13"),
    // An arrow into a corner, as an extended keyboard prints them (Legends board): Home to the top left, End to the bottom right.
    "Home" to keyVector("Home", "M4 4 H11 M4 4 V11 M20 20 L9 9 M9 15 V9 H15"),
    "End" to keyVector("End", "M20 20 H13 M20 20 V13 M4 4 L15 15 M15 9 V15 H9"),
    "Backspace" to keyVector("Backspace", "M9 5 H21 V19 H9 L2 12 Z M11 9 L17 15 M17 9 L11 15"),
    // Backspace turned round: it deletes the character after the cursor (#219).
    "Delete" to keyVector("Delete", "M15 5 H3 V19 H15 L22 12 Z M7 9 L13 15 M13 9 L7 15"),
    // A clipboard: its clip on top of the board.
    "Paste" to keyVector("Paste", "M9 3 H15 V6 H9 Z M9 4.5 H6 V21 H18 V4.5 H15"),
)

/** The icon [key] is drawn with, or null for a text legend such as ESC or F12. */
internal fun keyIcon(key: String): ImageVector? = keyIcons[key]

/** The test tag of a key's icon ([KeyLegend]): a cap or a chip that holds one is drawn as an icon. */
internal const val KeyIconTag = "key-icon"

/** The test tag of a key's text legend ([KeyLegend]). */
internal const val KeyWordTag = "key-word"

/**
 * Visual legend only: the enclosing control supplies the key's accessible name. An icon of `sizes.keyIcon`, or the
 * key's word in JetBrains Mono SemiBold ([rememberKeyLegendFont]), which follows Android's font scale.
 */
@Composable
internal fun KeyLegend(key: String, color: Color, modifier: Modifier = Modifier) {
    val icon = keyIcon(key)
    if (icon != null) {
        Icon(icon, contentDescription = null, modifier = modifier.size(VeloTheme.sizes.keyIcon).testTag(KeyIconTag), tint = color)
    } else {
        val label = LocalMacroKeys.current.macroLabel(key) ?: keyName(key)
        Text(label, modifier.testTag(KeyWordTag).clearAndSetSemantics {}, style = VeloTheme.type.key.copy(fontFamily = rememberKeyLegendFont()),
            color = color, maxLines = 1, softWrap = false)
    }
}

internal val LocalMacroKeys = compositionLocalOf<List<KeyMacro>> { emptyList() }

/** Layouts store stable IDs, not names or terminal input. Never draw or speak the ID. */
internal fun List<KeyMacro>.macroLabel(key: String): String? =
    if (key.startsWith("Macro.")) firstOrNull { it.id == key }?.label ?: "Missing macro" else null
