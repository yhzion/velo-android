package io.github.yhzion.velo.ui

import android.os.Handler
import android.os.Looper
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
import androidx.compose.ui.unit.IntRect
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
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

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
    val pageOrder: () -> GlobalOrder = { GlobalOrder.Empty },
) {
    /** What the cards of the other sessions' tabs hold of their remotes ([CardHold], #511). */
    val holds = CardHolds()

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
                override fun cardLook(was: CardLook, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean) = CardLook.None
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
 * (#511). [global]'s rules say when the card wants its panes' streams and what it draws, and its holds keep what the
 * card asked for ([CardHold]). [at] is where the card stands in the pane area now, null while no part of it is in the
 * pane area: read as state, it changes with each move of the row, the grid or the drum, and a card that stays where it
 * is for [CARD_REST_MS] is at rest. Its panes are drawn [gap] apart over [input], as the shown session's previews are,
 * and are stills while the row moves ([still]).
 */
@Stable
internal class CardSight(
    val global: GlobalSource, val at: () -> CardBox?, val gap: Dp, val input: TerminalInputView, val still: PaneStill? = null,
) {
    val rules: GlobalTabRules get() = global.rules
}

/**
 * What the card of one tab of another session holds of its remote (#511): the streams it asked for, under [owner]. It
 * outlives the card's composition by [CARD_GRACE_MS] for the frame that a move from the drum to the row takes: the row
 * the button reopens while the drum closes composes the tab's card anew a frame after the drum's card left, and its
 * streams are not closed and opened again for that. In the other direction the card itself lets its streams go at the
 * pane area's edge before it leaves the composition, and the drum's card asks for them anew once it has stood; the
 * grace holds nothing there. A change of the row's anchor keeps the card composed since #531, so it is no longer a
 * reason for the grace. The card that comes back draws its tile until its panes have drawn on its new surfaces, as
 * any card does. A card whose session becomes the shown one goes for good: by the time its hold lets go, the core
 * streams that session's panes for itself.
 */
@Stable
internal class CardHold(val conn: HostConnection, val session: String, val tab: String) {
    val owner = Any()
    /** The card wants its panes' streams ([GlobalTabRules.cardWants]). */
    var wanted by mutableStateOf(false)
    internal var cards = 0
    /** How many cards have been composed over the hold, and how many of those have left ([CardHolds.take], [CardHolds.leave]):
     * a card composed for one frame and disposed shows in the two, which [cards], the number now, does not say (#531). */
    internal var taken = 0
        internal set
    internal var left = 0
        internal set
    internal var leaving: Runnable? = null
}

/** The holds of the cards of the other sessions' tabs, each by its remote's connection, its session and its tab. */
internal class CardHolds {
    private data class Key(val conn: HostConnection, val session: String, val tab: String)

    private val held = HashMap<Key, CardHold>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /**
     * The hold of [tab] of [session] on [conn]: the one a card left less than [CARD_GRACE_MS] ago, or a new one. Read
     * in composition, it keeps nothing: a hold is kept from [take], when its card is in the composition.
     */
    fun of(conn: HostConnection, session: String, tab: String): CardHold = held[Key(conn, session, tab)] ?: CardHold(conn, session, tab)

    /** A card is composed over [hold]. */
    fun take(hold: CardHold) {
        hold.leaving?.let(main::removeCallbacks)
        hold.leaving = null
        held[Key(hold.conn, hold.session, hold.tab)] = hold
        hold.cards++
        hold.taken++
    }

    /** A card over [hold] left the composition: with no card over it [CARD_GRACE_MS] later, its streams go. */
    fun leave(hold: CardHold) {
        hold.left++
        if (--hold.cards > 0) return
        val drop = Runnable {
            hold.leaving = null
            if (hold.cards > 0) return@Runnable
            held.remove(Key(hold.conn, hold.session, hold.tab), hold)
            hold.wanted = false
            hold.conn.dropStreams(hold.owner)
        }
        hold.leaving = drop
        main.postDelayed(drop, CARD_GRACE_MS)
    }
}

/** How long a card stands where it is before it is at rest and its panes' streams open, in ms: the row's own quiet time. */
internal const val CARD_REST_MS = ROW_QUIET_MS

/**
 * How long a hold outlives its card, in ms ([CardHold]): a card the stage composes anew is back with the next frame,
 * which a screen that runs slowly while nothing moves may draw late. Only a card that wanted its streams when it left
 * the composition keeps them for this long; one that leaves the pane area lets go at once.
 */
internal const val CARD_GRACE_MS = CARD_REST_MS

/** How often a card that waits for its panes' latest screen looks for it, in ms: within two frames of its coming. */
private const val CARD_WAIT_MS = 32L

/** How many looks a card takes [CARD_WAIT_MS] apart, about a second of them: after those its screen is late (a remote that connects again, a stream that fails), and it looks [CARD_WATCH_MS] apart. */
private const val CARD_EAGER_LOOKS = 32

/** How often a card that draws its panes looks whether they are still the ones it drew, in ms. */
private const val CARD_WATCH_MS = 250L

/** How long the tile takes to give way to the panes, in ms. */
private const val TILE_FADE_MS = 120

/** The tab [tab] as the pane area draws a tab of the shown session: its panes' layout is the same in both ([TabInfo.layout]). */
internal fun cardWindow(tab: TabInfo): WindowInfo =
    WindowInfo(tab.id, tab.label, tab.icon, tab.layout, tab.zoomed, floating = tab.floating, floatingLayouts = tab.floatingLayouts)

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
 * Whether the panes of one card hold their latest screen and have drawn it, from what the core says of each of the
 * tab's terminal blocks when [read] is called with them: [isReady] (its pane holds the snapshot of its stream),
 * [swaps] (the frames its pane has put on a surface) and [generation] (which pane of the block this is; the core
 * numbers its panes from 1, so 0 says the core holds no pane for the block — a pane whose entry went before the state
 * that says so did, and the card reads it as a pane on its way out, not as one made anew (#532)). What a look
 * finds is the core's rule ([step], [GlobalTabRules.cardLook]); this holds what the looks found, by block, so the
 * panes that stay keep it when the tab's panes change (#532). Plain, on the main thread.
 * [ready]: the panes the card keeps stand — none lost its screen, and the tab has panes; a pane that came is waited
 * for, not held against them. [drawn]: every pane the card counts holds its screen and has drawn a frame since it
 * joined the ones to draw, so with the surface this card gave it — a frame a pane put up before its stream was
 * restored is the renderer's empty grid, not its drawing (#532). [keeping]: the panes that stay keep what they drew,
 * and [waiting] names the blocks covered in their places till a frame of the screen each holds has come. [screen]
 * counts the times the card made its pane views
 * anew: for the panes' first screen, and whenever a pane that stayed was made anew, for its surface went with the old
 * pane (#532) — known by its generation now, which the pane moves before its first frame too, where a count of frames
 * that went back saw nothing. A pane that came joins at the look that saw it, at zero: the view it draws on is made
 * in the composition that brought it, so the frame it drew there is the one the card waits for (a stream that came
 * quickly). A pane whose count stands high from frames it drew for another surface of the pane joins at zero all the
 * same, and is covered meanwhile by its view — the view holds no frame of the pane until its new surface presents
 * (#532).
 */
internal class CardFrames(
    private val isReady: (String) -> Boolean, private val swaps: (String) -> Long, private val generation: (String) -> Long,
    private val step: (was: CardLook, allReady: Boolean, remade: Boolean, came: Boolean, lost: Boolean, advanced: Boolean) -> CardLook,
) {
    private var look = CardLook.None
    val ready: Boolean get() = look.ready
    val drawn: Boolean get() = look.drawn
    /** The panes that came wait covered in their places alone ([GlobalTabRules.cardLook], #532). */
    val keeping: Boolean get() = look.keeping
    /** The blocks whose panes the card waits for under that cover. */
    var waiting: Set<String> = emptySet()
        private set
    var screen = 0
        private set
    /** What each pane the card counts held when it joined them: which pane it is, the frames it owes from, and whether it held its screen at the last look. */
    private class Counted(val generation: Long, val from: Long, var hadScreen: Boolean)
    private val counted = HashMap<String, Counted>()

    fun read(blocks: List<String>) {
        val was = look
        // A pane that left the tab's layout counts no more.
        counted.keys.retainAll(blocks)
        // One read of the core per block, so that one look sees one core state: a sweep between
        // two reads could make the same look take a block for present and gone at once (#532).
        val generations = HashMap<String, Long>(blocks.size * 2)
        for (block in blocks) generations[block] = generation(block)
        // A block the tab's list still names, and for which the core holds no pane (its generation reads 0: the core
        // numbers its panes from 1), is a pane on its way out — its entry went with the view that closed it, before
        // the state that says so has reached this card (#532). The card reads the panes that stay alone until the
        // state lands.
        val staying = blocks.filter { generations[it] != 0L }
        // What the tab's panes did since the last look is seen only when this look had panes to compare with.
        val came = was.ready && blocks.any { it !in counted && generations[it] != 0L }
        val remade = was.ready && counted.any { (block, pane) -> generations.getValue(block) != pane.generation && generations.getValue(block) != 0L }
        val lost = was.ready && counted.any { (block, pane) -> pane.hadScreen && !isReady(block) && generations.getValue(block) != 0L }
        if (came) for (block in blocks) if (block !in counted && generations[block] != 0L) counted[block] = Counted(generations.getValue(block), 0, isReady(block))
        // A pane counts as drawn only while it holds its screen: a pane that came can put its
        // first frame up before its stream is restored — the render thread draws as soon as the
        // surface arrives, the snapshot is restored later — and that frame is the renderer's
        // empty grid, not the pane's screen (#532). So with this look advanced, either every
        // counted pane holds its screen, or the tab holds no pane at all.
        val advanced = was.ready && staying.all { block ->
            val pane = counted[block] ?: return@all false
            isReady(block) && swaps(block) > pane.from
        }
        look = step(was, staying.isNotEmpty() && staying.all(isReady), remade, came, lost, advanced)
        // What each pane holds now is what the next look compares with.
        for ((block, pane) in counted) pane.hadScreen = isReady(block)
        // The panes that came are covered alone, each until its first frame has come — and one
        // that put a frame up before its stream was restored stays covered till the screen it
        // holds is real, for the frame it has is the renderer's empty grid (#532).
        waiting = if (look.keeping) counted.filter { (block, pane) -> !isReady(block) || swaps(block) <= pane.from }.keys else emptySet()
        if (look.fresh) {
            // The panes to draw start their count now: frames from before are not their drawing for this card.
            counted.clear()
            for (block in staying) counted[block] = Counted(generations.getValue(block), swaps(block), isReady(block))
            screen++
            waiting = emptySet()
        }
    }
}

/** What the card of another session's tab draws now ([face]), and with what: the tab as a [window], its views those of the [screen] that came, and, while the panes that stay [keep] what they drew, the blocks covered in the places of the panes that came (#532). */
private class CardLive(val face: CardFace, val window: WindowInfo, val screen: Int, val keep: Boolean, val covers: Set<String>)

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
    // The tab as its remote places it now: a split, a pane closed or a zoom between two looks is seen at the next
    // one, and the looks keep what they found of the panes that stay (#532).
    val placed by rememberUpdatedState(drawn)
    // What the card asked for is its hold's, which a card composed anew in its place finds again.
    val holds = sight.global.holds
    val hold = remember(holds, conn, session, tab) { holds.of(conn, session, tab) }
    DisposableEffect(holds, hold) {
        holds.take(hold)
        onDispose { holds.leave(hold) }
    }
    val wanted = hold.wanted
    var face by remember(hold) { mutableStateOf(CardFace.Tile) }
    var screen by remember(hold) { mutableIntStateOf(0) }
    var keep by remember(hold) { mutableStateOf(false) }
    var covers by remember(hold) { mutableStateOf(emptySet<String>()) }
    // An app that left the screen draws no card: its streams go, as the shown session's surfaces do.
    val started by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val onScreen = started.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(hold, sight, onScreen) {
        // To the pixel: the end of a spring moves the card by less for most of a second, and that is no move.
        snapshotFlow { if (onScreen) sight.at()?.let { IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt()) } else null }
            .collectLatest { at ->
                hold.wanted = sight.rules.cardWants(at != null, false, hold.wanted)
                if (at == null || hold.wanted) return@collectLatest
                delay(CARD_REST_MS)
                hold.wanted = sight.rules.cardWants(true, true, hold.wanted)
            }
    }
    DisposableEffect(conn, hold, session, blocks, wanted) {
        conn.wantStreams(hold.owner, if (wanted) blocks.mapTo(LinkedHashSet()) { SessionBlock(session, it) } else emptySet())
        onDispose {}
    }
    // Not keyed on the blocks: the looks outlive a change of the tab's panes, and wait for the pane that came alone
    // (#532). A card composed anew makes a new look, and draws its tile until its panes have drawn on its surfaces.
    LaunchedEffect(conn, hold, wanted) {
        val frames = CardFrames(conn::paneReady, conn::swaps, conn::generation) { was, allReady, remade, came, lost, advanced ->
            now.rules.cardLook(was, allReady, remade, came, lost, advanced)
        }
        // The tab's panes changing wakes the wait at once: the look that counts a pane that came runs where the
        // change's apply ends the wait, not a watch later, and the cover stands in its place one composition after
        // the one that brought the pane — the pane's place shows nothing for that frame or two, and the tile does
        // not come back over the panes that stay (#532).
        val repaned = snapshotFlow { placed.blocks }.drop(1)
        // The screens that came after the first look: the views of the first are made when the panes are first drawn.
        var seen = -1
        var looks = 0
        while (true) {
            if (wanted) frames.read(placed.blocks)
            if (seen < 0) seen = frames.screen else if (frames.screen != seen) {
                seen = frames.screen
                screen++
            }
            val drew = now.rules.cardFace(wanted, frames.ready, frames.drawn)
            // Each step towards the panes is waited for anew.
            if (drew != face) looks = 0
            face = drew
            keep = frames.keeping
            covers = frames.waiting
            // Nothing is waited for while the card is not asked for its panes. A tab with no terminal pane has no
            // screen to wait for, and one may come (a pane shown again, #532).
            if (!wanted) break
            // A screen that has not come within a second is looked for as seldom as one that is drawn is watched;
            // a change of the tab's panes is looked for at once.
            withTimeoutOrNull(if (face == CardFace.Panes || ++looks > CARD_EAGER_LOOKS) CARD_WATCH_MS else CARD_WAIT_MS) { repaned.first() }
        }
    }
    return CardLive(face, drawn.window, screen, keep, covers)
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
                        // A pane that came waits under its own cover (#532): the panes that stay keep what they drew.
                        WindowPanes(conn, live.window, focused = null, sight.gap, radius, sight.input, preview = true, controls = false,
                            haptics = false, handles = null, returning = emptySet(), focusMark = { 0f }, onFinger = {}, onFocus = {},
                            covered = if (live.keep) live.covers else emptySet())
                    }
                }
            }
        }
        // Over the panes until each has drawn its screen: a surface with no frame yet shows nothing of the tab. The
        // panes that came wait without it, covered in their places alone (#532), and the panes that stay keep what
        // they drew while they do.
        AnimatedVisibility(live == null || (live.face != CardFace.Panes && !live.keep), Modifier.fillMaxSize(), enter = EnterTransition.None,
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
                    tag = "other-card-name-${row.tab}", fill = false, drawnTitle = row.title)
                for (line in otherCardLines(row, tile, activity)) {
                    Text(line, color = colors.secondary, style = caption.copy(fontSize = OtherLineText, lineHeight = 1.2.em), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
