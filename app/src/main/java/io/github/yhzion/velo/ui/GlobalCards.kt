package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.ui.theme.TileBrand
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

/*
 * The cards of the tabs the panes do not show (#508, epic #504): the overview's row walks every tab of every session
 * of every connected remote, and a tab of another session, or of another remote, is drawn as a card with its tile, its
 * name, its program and its activity on the card's glass. Its panes are not streaming, and Velo keeps no last picture
 * of them (#511 draws their latest screen once it has come).
 */

/**
 * What the card of another session's place shows: the tab's [row] as the sidebar lists it, null for the session's New
 * Tab card; whether its remote is [connected] and how it reads the tab's activity ([readState]); and the names of its
 * [remote] and its [session], for a screen reader.
 */
internal class OtherCard(val row: TabRow?, val connected: Boolean, val readState: ActivityReadState, val remote: String, val session: String)

/**
 * Every tab of every connected remote, as the overview walks them (#508). The workspace makes it, since it knows every
 * remote; a JVM test passes its own. [rules] say the feel of passing from one place to the next. [order] is the order
 * now, with each session's New Tab card: read while the row is composed, and again when a card is landed on. [active]
 * is the row id of the remote the panes show. [card] is what a place of another session shows, read where the card is
 * drawn; null once the place is gone. [elsewhere] shows a place of another remote: that remote becomes the active one
 * and is told to show the place's tab, or to make a tab in its session for a New Tab card; with an [Arrival] the
 * overview stays open there. False when that remote could not be gone to.
 */
internal class GlobalSource(
    val rules: GlobalTabRules,
    val order: () -> GlobalOrder,
    val active: () -> String?,
    val card: (GlobalSlot) -> OtherCard?,
    val elsewhere: (slot: GlobalSlot, arrival: Arrival?) -> Boolean,
) {
    companion object {
        /** No remote but the connection's own: the row is the shown session's, as before #508. */
        val None = GlobalSource(
            // One session's cards alone: every pass is within it.
            rules = object : GlobalTabRules {
                override fun order(input: String) = GlobalOrder.Empty
                override fun feel(fromGroup: Int, toGroup: Int) = PassFeel.Tick
            },
            order = { GlobalOrder.Empty }, active = { null }, card = { null }, elsewhere = { _, _ -> false },
        )
    }
}

/** The tile, at the card's full size: the card is drawn scaled, and its tile with it. */
private val OtherTileText = 34.sp
private val OtherLineText = 22.sp

/** The lines under the name on the card of another session's tab: what it runs, then what that does now and where. */
internal fun otherCardLines(row: TabRow, tile: TabTileLook, activity: TabActivity): List<String> {
    val program = if (tile.brand != TileBrand.Terminal) tile.brand.label
    else row.program.substringAfterLast('/').ifEmpty { tile.brand.label }
    return listOfNotNull(program, tabRowSubtitle(activity.indicator, null, row.folder))
}

/** What a screen reader says for the card of another session's tab: the tab, then its session and its remote. */
internal fun otherCardDescription(name: String, session: String, remote: String): String =
    "${name.ifEmpty { "Tab" }}, session $session on $remote"

/** What a screen reader says for another session's New Tab card. */
internal fun otherNewTabDescription(session: String, remote: String): String = "New Tab in session $session on $remote"

/**
 * The card of a tab of another session (#508): the tab's tile and name, what it runs and what that does now, on the
 * card's glass. Drawn at the pane area's size, as a tab's panes are, and scaled with its card ([radius] is the card's
 * corner at that size). It takes no touch of its own: the stage's gestures tap it.
 * [card]: the tab, its remote's connection and how its activity is read ([OtherCard], whose row is not null here).
 */
@Composable
internal fun OtherTabCard(card: OtherCard, radius: Dp, modifier: Modifier = Modifier) {
    val row = card.row ?: return
    // The glass of the strip's chips, which stand for the same sessions above the row: chrome's.
    VeloSurface(VeloTheme.colors.chrome) {
        val colors = VeloTheme.surface
        val activity = card.readState.activity(row, card.connected)
        val tile = tabTile(row, activity)
        val caption = VeloTheme.type.caption
        Box(modifier.fillMaxSize().clip(rounded(radius)).background(colors.glass).testTag("other-card-${row.tab}"), contentAlignment = Alignment.Center) {
            Column(Modifier.padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                TabCaption(tile, activity, row.name, colors.text, caption.copy(fontSize = OtherTileText, lineHeight = 1.2.em),
                    tag = "other-card-name-${row.tab}", fill = false)
                for (line in otherCardLines(row, tile, activity)) {
                    Text(line, color = colors.secondary, style = caption.copy(fontSize = OtherLineText, lineHeight = 1.2.em), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
