package io.github.yhzion.velo.ui.theme

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

/**
 * A text style at the line height a browser gives its font ("normal": the font's own ascent and
 * descent), as the Sidebar, Rail and Pane boards set their rows' text. The type scale's line
 * heights are for paragraphs; a row's line takes no more room than its letters.
 */
fun TextStyle.naturalLines(): TextStyle = copy(lineHeight = TextUnit.Unspecified)

/** The fill behind a tab's row: the pill of the shown tab, else the surface. A row's tile rings its dot in it. */
@Composable @ReadOnlyComposable
fun tabRowFill(selected: Boolean): Color = if (selected) VeloTheme.surface.selected else VeloTheme.surface.surface

/**
 * A tab's row in the sidebar (Controls board, sample-tab-row; Sidebar board, tab-row): the tab's
 * [tile], its [title] over its [subtitle], and [trailing] marks, 12 apart. The shown tab ([selected])
 * has the pill behind it. A tap is [onClick], a long press [onLongClick].
 *
 * [id] names the parts for tests as the board does: `tab-row-<id>`, `tab-title-<id>`,
 * `tab-status-<id>`. [titleContent] draws in the title's place (a waiting program's words that take
 * turns with the name); a screen reader still reads [title], unless [titleSaid] is false (a title
 * that only says again what the tile says, #150). A screen reader reads [subtitleSaid] for the subtitle when it is
 * given: words the line does not draw, such as a progress pie's percent (#251). The row keeps the outside room the
 * list gives it (the board's 8 from the sidebar's edge) in [modifier]. The title is drawn as [drawnTitle], a tab's
 * title with its Nerd Font icons ([rememberTitleText]); [title] is what is said (#670).
 *
 * The row says all of it as its own description, [tileSaid] (the tile's words, for a [tile] that leaves itself out)
 * first, and its texts are hidden (#238): Compose leaves out a node that a later one covers whole, so a row half under
 * the sidebar's Filter field lost its title and its status line.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TabListRow(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, subtitle: String? = null, selected: Boolean = false,
    onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null, id: String? = null,
    titleContent: (@Composable () -> Unit)? = null, titleSaid: Boolean = true, subtitleSaid: String? = null,
    tileSaid: List<String> = emptyList(), drawnTitle: String = title,
    tile: @Composable () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = VeloTheme.surface
    val type = VeloTheme.type
    fun Modifier.part(name: String) = if (id != null) testTag("$name-$id") else this
    val presses = remember { MutableInteractionSource() }
    Box(
        modifier.part("tab-row").fillMaxWidth().heightIn(min = VeloTheme.sizes.tabRow)
            .background(if (selected) c.selected else Color.Transparent, Capsule)
            // The shown tab needs a stronger outline than the nearby filter field (#1188).
            .then(if (selected) Modifier.border(VeloTheme.sizes.selectionRing, c.selectedEdge, Capsule) else Modifier)
            .combinedClickable(presses, null, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
            .semantics {
                contentDescription = (tileSaid + listOfNotNull(title.takeIf { titleSaid }, subtitleSaid ?: subtitle)).joinToString(", ")
                if (selected) this.selected = true
            },
        propagateMinConstraints = true,
    ) {
        Row(
            Modifier.padding(start = VeloTheme.space.s12, end = VeloTheme.space.s6),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
        ) {
            tile()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s2)) {
                // The row says the title and the line; their texts stay for what reads them, hidden from a screen reader.
                if (titleContent != null) Box(Modifier.part("tab-title").fillMaxWidth().clearAndSetSemantics { text = AnnotatedString(title); hideFromAccessibility() }) { titleContent() }
                else Text(rememberTitleText(drawnTitle), Modifier.part("tab-title").fillMaxWidth().semantics { hideFromAccessibility() }, style = type.body.naturalLines(), color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) Text(subtitle, Modifier.part("tab-status").fillMaxWidth()
                    .then(if (subtitleSaid != null) Modifier.clearAndSetSemantics { text = AnnotatedString(subtitleSaid); hideFromAccessibility() }
                        else Modifier.semantics { hideFromAccessibility() }), style = type.caption.naturalLines(), color = c.secondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (trailing != null) trailing()
        }
        PressMark(presses, Capsule)
    }
}

/**
 * What a press shows in a tab's row (its ripple), over the row's parts and cut to its [shape]. The row itself cuts nothing: a waiting tab's
 * icon jumps up to the row's top, where the round corners would take a part of it and of its dot.
 */
@Composable
internal fun BoxScope.PressMark(presses: MutableInteractionSource, shape: Shape) {
    Box(Modifier.matchParentSize().clip(shape).indication(presses, LocalIndication.current))
}
