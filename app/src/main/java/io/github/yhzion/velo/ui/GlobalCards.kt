package io.github.yhzion.velo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.SessionBlock
import io.github.yhzion.velo.core.TabInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/*
 * The cards of the tabs the panes do not show (#508, epic #504): the overview's row walks every tab of every session
 * of every connected remote, and a tab of another session, or of another remote, is drawn as a card with its tile, its
 * name, its program and its activity on the card's glass. Its panes are not streaming, and Velo keeps no last picture
 * of them: while the card is on screen it asks its remote for their streams, and draws them in the tab's layout once
 * their latest screen has come (#511).
 */

/**
 * What the card of another session's place shows: the tab's [row] as the sidebar lists it, null for the session's New
 * Tab card; whether its remote is [connected] and how it reads the tab's activity ([readState]); and the names of its
 * [remote] and its [session], for a screen reader. [conn] is the connection of its remote, which streams the tab's
 * panes and draws them (#511): the active remote's for another session of it, another remote's own for its tabs. A
 * card without one stays its tile.
 */
internal class OtherCard(
    val row: TabRow?, val connected: Boolean, val readState: ActivityReadState, val remote: String, val session: String,
    val conn: HostConnection? = null,
)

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
                // No card of another session is drawn.
                override fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean) = false
                override fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean) = CardFace.Tile
            },
            order = { GlobalOrder.Empty }, active = { null }, card = { null }, elsewhere = { _, _ -> false },
        )
    }
}

/** The tile, at the card's full size: the card is drawn scaled, and its tile with it. */
private val OtherTileText = 34.sp
private val OtherLineText = 22.sp

/** The lines under the name on the card of another session's tab: what it runs, then what that does now and where. */
internal fun otherCardLines(row: TabRow, tile: TabTileLook, activity: TabActivity): List<String> =
    listOfNotNull(tileProgram(tile, activity.icon), tabRowSubtitle(activity.indicator, null, row.folder))

/** What a screen reader says for the card of another session's tab: the tab, then its session and its remote. */
internal fun otherCardDescription(name: String, session: String, remote: String): String =
    "${name.ifEmpty { "Tab" }}, session $session on $remote"

/** What a screen reader says for another session's New Tab card. */
internal fun otherNewTabDescription(session: String, remote: String): String = "New Tab in session $session on $remote"

/**
 * What the stage tells the card of another session's tab about where it stands, and gives it to draw its panes with
 * (#511). [rules] say when the card wants its panes' streams and what it draws. [at] is where the card stands in the
 * pane area now, null while no part of it is in the pane area: read as state, it changes with each move of the row, the
 * grid or the drum, and a card that stays where it is for [CARD_REST_MS] is at rest. Its panes are drawn [gap] apart
 * over [input], as the shown session's previews are, and are stills while the row moves ([still]).
 */
@Stable
internal class CardSight(
    val rules: GlobalTabRules, val at: () -> CardBox?, val gap: Dp, val input: TerminalInputView, val still: PaneStill? = null,
)

/** How long a card stands where it is before it is at rest and its panes' streams open, in ms: the row's own quiet time. */
internal const val CARD_REST_MS = ROW_QUIET_MS

/** How often a card that waits for its panes' latest screen looks for it, in ms: within two frames of its coming. */
private const val CARD_WAIT_MS = 32L

/** How often a card that draws its panes looks whether they are still the ones it drew, in ms. */
private const val CARD_WATCH_MS = 250L

/** How long the tile takes to give way to the panes, in ms. */
private const val TILE_FADE_MS = 120

/** The tab [tab] as the pane area draws a tab of the shown session: its panes' layout is the same in both ([TabInfo.layout]). */
internal fun cardWindow(tab: TabInfo): WindowInfo =
    WindowInfo(tab.id, tab.label, tab.icon, tab.layout, tab.zoomed, floating = tab.floating)

/**
 * The terminal blocks the card of the tab [window] draws, in its layout's order: those its streams are asked for.
 * [terminals] are the tab's terminal blocks ([TabInfo.terminalBlocks]). A zoomed tab draws the zoomed pane and the
 * floating ones alone ([WindowPanes]). A pane that is no terminal, or one the tab holds in a minimized layer, is drawn
 * by no stream.
 */
internal fun cardBlocks(window: WindowInfo, terminals: List<String>): List<String> {
    val drawn = window.zoomed?.let { zoomed -> listOf(zoomed) + drawnFloating(window).map { it.block } } ?: tabBlocks(window)
    return drawn.filter { it in terminals }.distinct()
}

/** A tab as its card draws it: its panes' places ([window]) and the terminal [blocks] among them ([cardBlocks]). */
internal data class CardTab(val window: WindowInfo, val blocks: List<String>)

/**
 * The tab [tab] of [session] as the remote of [state] places its panes; null while that remote does not list it. The
 * core writes a tab's own layout for the sessions a remote does not show (#506); the session it shows (another remote
 * than the active one shows one too) is laid out in the state's windows.
 */
internal fun cardTab(state: UiState, session: String, tab: String): CardTab? {
    val info = state.sessions.firstOrNull { it.id == session }?.tabs?.firstOrNull { it.id == tab } ?: return null
    val window = if (session == state.session) state.windows.firstOrNull { it.id == tab } ?: return null else cardWindow(info)
    return CardTab(window, cardBlocks(window, info.terminalBlocks))
}

/**
 * Whether the panes of one card hold their latest screen and have drawn it, from what the core says of each of
 * [blocks] when [read]: [isReady] (its pane holds the snapshot of its stream) and [swaps] (the frames its pane has put
 * on a surface). Plain, on the main thread.
 * [ready]: every pane holds its screen. [drawn]: every pane has drawn a frame since they all did, so with the surface
 * this card gave it. [screen] counts the times the panes became the ones to draw: the card makes their views anew for
 * each, since a pane takes a surface only once it is there. A pane whose frames went back is another pane of the same
 * block, made since (its stream started over in the core): it has no surface, and the views are made anew for it.
 */
internal class CardFrames(private val blocks: List<String>, private val isReady: (String) -> Boolean, private val swaps: (String) -> Long) {
    var ready = false
        private set
    var drawn = false
        private set
    var screen = 0
        private set
    private var from = LongArray(0)
    private var last = LongArray(0)

    fun read() {
        val now = LongArray(blocks.size) { swaps(blocks[it]) }
        if (blocks.isEmpty() || !blocks.all(isReady)) {
            ready = false
            drawn = false
            return
        }
        val remade = ready && now.indices.any { now[it] < last[it] }
        if (!ready || remade) {
            ready = true
            drawn = false
            screen++
            from = now
        } else if (!drawn) drawn = now.indices.all { now[it] > from[it] }
        last = now
    }
}

/** What the card of another session's tab draws now ([face]), and with what: the tab as a [window], its views those of the [screen] that came. */
private class CardLive(val face: CardFace, val window: WindowInfo, val screen: Int)

/**
 * The card of the tab [tab] of [session] asks [conn] for the streams of its panes while it is on screen, and says what it
 * draws (#511). The streams are asked for once the card has stood in the pane area for [CARD_REST_MS], and kept while it
 * stays there ([GlobalTabRules.cardWants]); they are dropped when it leaves the pane area, when the app leaves the
 * screen, and when the card goes (the overview closed, its session is the one shown now). Nothing is taken and no size
 * is asked for: the panes are previews (decision D7). A block of the session its remote shows streams anyway, and
 * asking for it changes nothing. Null while the remote does not list the tab.
 */
@Composable
private fun cardLive(conn: HostConnection, session: String, tab: String, sight: CardSight): CardLive? {
    // Without the titles: a new title of the tab draws the tile again, not the panes.
    val steady = conn.steady
    val drawn = remember(steady, session, tab) { cardTab(steady, session, tab) } ?: return null
    val blocks = drawn.blocks
    val now by rememberUpdatedState(sight)
    val owner = remember(conn) { Any() }
    var wanted by remember(conn) { mutableStateOf(false) }
    var face by remember(conn) { mutableStateOf(CardFace.Tile) }
    var screen by remember(conn) { mutableIntStateOf(0) }
    val started by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val onScreen = started.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(conn, sight, onScreen) {
        snapshotFlow { if (onScreen) sight.at() else null }.collectLatest { at ->
            wanted = sight.rules.cardWants(at != null, false, wanted)
            if (at == null || wanted) return@collectLatest
            delay(CARD_REST_MS)
            wanted = sight.rules.cardWants(true, true, wanted)
        }
    }
    DisposableEffect(conn, owner) { onDispose { conn.dropStreams(owner) } }
    DisposableEffect(conn, owner, session, blocks, wanted) {
        conn.wantStreams(owner, if (wanted) blocks.mapTo(LinkedHashSet()) { SessionBlock(session, it) } else emptySet())
        onDispose {}
    }
    LaunchedEffect(conn, blocks, wanted) {
        val frames = CardFrames(blocks, conn::paneReady, conn::swaps)
        var seen = 0
        while (true) {
            if (wanted) frames.read()
            if (frames.screen != seen) {
                seen = frames.screen
                screen++
            }
            face = now.rules.cardFace(wanted, frames.ready, frames.drawn)
            if (!wanted) break
            delay(if (face == CardFace.Panes) CARD_WATCH_MS else CARD_WAIT_MS)
        }
    }
    return CardLive(face, drawn.window, screen)
}

/**
 * The card of a tab of another session (#508): the tab's tile and name, what it runs and what that does now, on the
 * card's glass, until the latest screen of its panes has come; then its panes, in the tab's layout (#511). Drawn at the
 * pane area's size, as a tab's panes are, and scaled with its card ([radius] is the card's corner at that size). It takes
 * no touch of its own: the stage's gestures tap it.
 * [card]: the tab, its remote's connection and how its activity is read ([OtherCard], whose row is not null here).
 * [sight]: where the stage draws the card, by which it asks for its panes' streams while it is on screen ([cardLive]);
 * a card without one, or without a connection, is its tile. The row, the grid and the drum only draw this card: the
 * streams follow by its rules.
 */
@Composable
internal fun OtherTabCard(card: OtherCard, radius: Dp, modifier: Modifier = Modifier, sight: CardSight? = null) {
    val row = card.row ?: return
    val conn = card.conn
    val live = if (conn != null && sight != null) cardLive(conn, row.session, row.tab, sight) else null
    Box(modifier.fillMaxSize().testTag("other-card-${row.tab}")) {
        if (live != null && conn != null && sight != null && live.face != CardFace.Tile) {
            // The views of this screen's panes: a pane takes a surface only once it is there, so they are made when it is.
            key(live.screen) {
                Box(Modifier.fillMaxSize().testTag("other-card-panes-${row.tab}")) {
                    CompositionLocalProvider(LocalPaneStill provides sight.still) {
                        // Previews, as the shown session's other tabs are in the overview: nothing is taken or sized for them.
                        WindowPanes(conn, live.window, focused = null, sight.gap, radius, sight.input, preview = true, controls = false,
                            haptics = false, handles = null, returning = emptySet(), focusMark = { 0f }, onFinger = {}, onFocus = {})
                    }
                }
            }
        }
        // Over the panes until each has drawn its screen: a surface with no frame yet shows nothing of the tab.
        AnimatedVisibility(live == null || live.face != CardFace.Panes, Modifier.fillMaxSize(), enter = EnterTransition.None,
            exit = fadeOut(tween(TILE_FADE_MS))) {
            OtherTile(card, row, radius)
        }
    }
}

/** The tile of the card of another session's tab ([OtherTabCard]): its tile and name, what it runs and what that does now, on the card's glass. */
@Composable
private fun OtherTile(card: OtherCard, row: TabRow, radius: Dp) {
    // The glass of the strip's chips, which stand for the same sessions above the row: chrome's.
    VeloSurface(VeloTheme.colors.chrome) {
        val colors = VeloTheme.surface
        val activity = card.readState.activity(row, card.connected)
        val tile = tabTile(row, activity)
        val caption = VeloTheme.type.caption
        Box(Modifier.fillMaxSize().clip(rounded(radius)).background(colors.glass).testTag("other-card-tile-${row.tab}"), contentAlignment = Alignment.Center) {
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
