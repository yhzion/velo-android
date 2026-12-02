package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.TabTile
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.naturalLines
import io.github.yhzion.velo.ui.theme.tileBox

/** The caption's tile, the board's 18. */
internal const val CaptionTile = 18f

/**
 * The caption under the panes (WsBar*, WsClosed*, WsOpen* boards, pane-caption): the shown tab's caption
 * ([TabCaption]), titled with which machine the keys go to and the tab's name. Its text is the board's caption type
 * at the chosen UI size, whatever the focused pane's text size (#46). It lies on the backdrop between the panes and
 * the key bar, 40 high as the board draws it. In the [compact] pane style it is as high as its line, or as the
 * tile's box when it draws a tile.
 *
 * While the tab is zoomed ([zoom]) its end shows "Full Screen n/m" and the tab's minimap ([ZoomMinimap]), which
 * names a pane with [paneName] and calls [onZoom] with the pane to zoom instead, while [connected]; the minimap
 * stands for the panes, so the tile draws one (#141).
 */
@Composable
internal fun PaneCaption(
    row: TabRow?, connected: Boolean, readState: ActivityReadState, host: String, modifier: Modifier = Modifier,
    compact: Boolean = false, zoom: ZoomMap? = null, paneName: (String) -> String = { "" }, onZoom: (String) -> Unit = {},
) = VeloSurface(VeloTheme.colors.backdrop) {
    val activity = row?.let { readState.activity(it, connected) }
    val tile = if (row != null && activity != null) tabTile(row, activity).let { if (zoom != null) it.copy(panes = 1) else it } else null
    // Laid out by its face, the tile's layers step above the face: the compact row keeps the tile's box high,
    // as before, so they stay in the compact gap above it and off the pane, but for a fraction of a pixel.
    val least = when {
        !compact -> VeloTheme.medium(40.dp)
        tile != null -> VeloTheme.medium(tileBox(CaptionTile).dp)
        else -> 0.dp
    }
    TabCaption(
        tile, activity, listOf(host, row?.name.orEmpty()).filter(String::isNotEmpty).joinToString(" · "),
        VeloTheme.colors.textOnRaised, VeloTheme.type.caption.naturalLines(), tag = "pane-caption",
        modifier.testTag("pane-caption").fillMaxWidth().heightIn(min = least)
            .padding(horizontal = VeloTheme.medium(8.dp)),
        // The board's name for the caption's tile, which the fidelity tool pairs with the boards' elements.
        tileTag = "caption-tab-tile",
        dotsBackdrop = VeloTheme.colors.backdrop.surface,
        trailing = zoom?.let { map ->
            {
                val unit = VeloTheme.medium(1.dp)
                // The screen reader hears it from the minimap, a button.
                Text(zoomLabel(map), Modifier.testTag("caption-zoom-label").clearAndSetSemantics { },
                    color = VeloTheme.surface.accent, style = VeloTheme.type.caption.naturalLines(), maxLines = 1)
                // As high as the board's 30 in the caption's 40; in the compact row, as high as the tile's box it keeps.
                ZoomMinimap(map, unit, height = if (compact) tileBox(CaptionTile) else MinimapHeight, enabled = connected,
                    name = paneName, onZoom = onZoom)
            }
        },
    )
}

/** The minimap's height in the caption, the board's 30 (`.mini`). */
private const val MinimapHeight = 30f

/**
 * A tab's caption (pane-caption board): its [tile] laid out by its face, then [title], then what its program does
 * now ([rowMark]), as [activity] ([ActivityReadState.activity]) shows them. The caption under the panes and the
 * names under the overview's cards draw it. The tile's dot and pane count are ringed in the surface it lies on.
 *
 * The tile, the gap after it and the marks are the board's beside its caption type, grown with [style]'s size, so
 * a larger name has larger ones. With [fill] the title takes what the row leaves and the marks sit at the row's
 * end; without it they follow the title. [tag] names its parts for tests: `-title`, `-working` and `-attention`
 * after it; the tile is tagged [tileTag]. [trailing] follows the marks, the same gap apart.
 */
@Composable
internal fun TabCaption(
    tile: TabTileLook?, activity: TabActivity?, title: String, color: Color, style: TextStyle, tag: String,
    modifier: Modifier = Modifier, fill: Boolean = true, tileTag: String = "$tag-tile",
    dotsBackdrop: Color? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    // One board unit beside this text: the caption type's, or more for a larger name.
    val scale = style.fontSize.value / VeloTheme.type.caption.fontSize.value
    val unit = VeloTheme.medium(1.dp) * scale
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(unit * 8),
    ) {
        if (tile != null) {
            TabTile(tile.brand, panes = tile.panes, behind = tile.behind, size = unit * CaptionTile, dot = tile.dot,
                ring = VeloTheme.surface.surface, tag = tileTag, byFace = true, stop = true,
                contentDescription = tabTileDescription(tile, activity?.icon),
                // With the pie, the working dots and their words give way: the tile says the program works.
                stateDescription = activity?.badge?.let { "Unread, ${it.description}" }
                    ?: activity?.indicator?.description?.takeIf { tile.progress != null },
                progress = tile.progress)
        }
        // The pie's percent is said with the title and drawn nowhere, so a new percent is quiet (#251).
        val titleSaid = tile?.let { progressSaid(it, title, PercentAt.Last) }
        Text(title, Modifier.weight(1f, fill).testTag("$tag-title")
            .then(if (titleSaid != null) Modifier.clearAndSetSemantics { text = AnnotatedString(titleSaid) } else Modifier), color = color, style = style, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        when (if (tile != null) rowMark(activity?.indicator, tile) else rowMark(activity?.indicator)) {
            RowMark.Working -> WorkingDots(unit * 4, unit * 3, Modifier.testTag("$tag-working"),
                description = activity?.indicator?.description ?: TabIndicator.Working.description, surfaceBackdrop = dotsBackdrop)
            RowMark.Waiting -> Box(
                Modifier.testTag("$tag-attention").size(unit * 8).background(VeloTheme.surface.warning, CircleShape)
                    .semantics { contentDescription = activity?.indicator?.description.orEmpty() },
            )
            RowMark.Offline -> OfflineMark(VeloTheme.sizes.statusIcon * scale)
            null -> Unit
        }
        trailing?.invoke(this)
    }
}
