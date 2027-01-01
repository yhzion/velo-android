package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import io.github.yhzion.velo.ui.theme.naturalLines
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.R
import io.github.yhzion.velo.core.DefaultRoute
import io.github.yhzion.velo.ui.theme.GlassIconButton
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.VeloPopover
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.rounded
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

/**
 * The font scale the rail's clock draws with: the system's [fontScale], but no more than [limit],
 * the scale at which the widest clock text still fills the rail's inner width. The rail is a fixed
 * width, so a larger clock would lose a digit at its edge.
 */
internal fun clockFontScale(fontScale: Float, limit: Float): Float = min(fontScale, limit)

/** Between the system's status bar and the clock under it. derived: the mockup the owner chose (v4). */
internal val StatusBarClearance: Dp = 6.dp

/**
 * How far the rail's content starts below the rail's top edge. The system shows its privacy
 * chips (microphone, camera, location) and background work over the status bar even while the
 * bar is hidden, so the clock goes below [statusBar] (the bar's height, hidden or not) with
 * [clearance] to spare. [railTop] is where the rail starts in the window; [least] is the rail's
 * own padding, kept when the status bar is already clear.
 */
internal fun railTopPadding(statusBar: Float, railTop: Float, clearance: Float, least: Float): Float =
    maxOf(least, statusBar + clearance - railTop)

/**
 * The rail's column below its top padding as it is with room, with every control it can show, at Medium: the
 * clock (20), the battery gauge (46), the connection mark (22), the board's 6 under it, five controls (48 each),
 * the tab counter (15), the 6 under the last, and nine gaps of 10 make 445; each part's rounding to pixels can
 * only make the column taller, by up to about 6. A rail that has less room squeezes ([RailColumn]).
 * `RailSqueezeTest` measures the column against this.
 */
internal val RailFullBody: Dp @Composable @ReadOnlyComposable get() = 451.rd

/**
 * Whether the rail is too short for its column as it is with room (#548). The LG Velvet on its side is 393 dp
 * high and its status bar takes about 24, so the rail has about 369 where the column takes 16 and
 * [RailFullBody] more. A squeezed rail keeps its clock, gauge, mark and every control, 2 between them and 12
 * and 2 above and under, with no tab counter: about 357. Shorter still, it scrolls above the fixed Sidebar button.
 */
internal fun railSqueezed(available: Dp, top: Dp, body: Dp): Boolean = available < top + body

/**
 * The rail beside the panes (Rail board), at the edge the Rail position setting puts it ([Workspace] places it; its
 * look and its buttons' order are the same on either side): the clock, the device's battery and network
 * ([BatteryGauge]), the active remote's connection mark ([mark], drawn as the remote's [icon], a status that opens a
 * popover naming [remote] and the [failure] that keeps it down, with "Copy command" for its one-line [fix]),
 * the focused pane's menu (off while [menuEnabled] is false: no pane is focused), the keep-screen-on toggle
 * ([keepScreenOn], the setting of the same name), the free [strip] (empty, or the window wheel of #304,
 * [RailScrubber]), the shown tab's place among the tabs the window wheel walks ([page], [railPage]), then
 * the tab overview, the keyboard when available and the sidebar. It reads the clock, the battery and the network
 * itself and draws them with [RailColumn].
 *
 * [onLongPressSidebar]: while it is given (the Dynamic rail's switch action is the long press on the sidebar button,
 * #300), a long press on the sidebar button calls it, named for assistive services by [moveRailLabel] of
 * [railOnLeft], the side the rail is on now; a tap still opens and closes the sidebar.
 */
@Composable
internal fun WorkspaceRail(
    mark: ConnectionMark, remote: String, failure: String?, keyboard: Boolean, onReconnect: () -> Unit, menuEnabled: Boolean,
    fix: String? = null, onCopyCommand: () -> Unit = {},
    overviewOpen: Boolean, sidebarOpen: Boolean, keepScreenOn: Boolean, onKeepScreenOn: () -> Unit,
    keyboardAvailable: Boolean = true, onMenu: () -> Unit, onKeyboard: () -> Unit, onSidebar: () -> Unit, onOverview: () -> Unit, menu: @Composable () -> Unit,
    page: RailPage? = null,
    onLongPressSidebar: (() -> Unit)? = null, railOnLeft: Boolean = false,
    icon: String, route: DefaultRoute,
    onFullScreen: (() -> Unit)? = null,
    strip: @Composable ColumnScope.() -> Unit = { Spacer(Modifier.weight(1f)) },
) {
    val network = rememberDeviceNetwork(route)
    val battery = rememberBatteryState()
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { val at = System.currentTimeMillis(); now = Date(at); delay(railClockDelayMs(at)) } }
    val locale = Locale.getDefault()
    val clock = remember(locale) { SimpleDateFormat("H:mm", locale) }
    RailColumn(clock.format(now), battery, network, mark, remote, failure, keyboard, onReconnect, menuEnabled, fix, onCopyCommand,
        overviewOpen, sidebarOpen, keepScreenOn, onKeepScreenOn, keyboardAvailable, onMenu, onKeyboard, onSidebar, onOverview, menu, page,
        onLongPressSidebar, railOnLeft, icon, onFullScreen, strip)
}

/** What assistive services call the long press that moves the rail ([railOnLeft]: where it is now): the move to the other side. */
internal fun moveRailLabel(railOnLeft: Boolean): String = if (railOnLeft) "Move rail to right" else "Move rail to left"

/** The shown tab's place among the tabs the rail counts: [number] of [count], from 1. */
internal data class RailPage(val number: Int, val count: Int) {
    /** The counter's text (Rail board: "2 / 4"). */
    val text: String get() = "$number / $count"
    /** What a screen reader says for it. */
    val description: String get() = "Tab $number of $count"
}

/**
 * The shown tab's place among [tabs], every tab the rail's wheel walks in its order (#510: of every session of every
 * connected remote, each told apart by its [WheelWindow.key]); null without a shown tab or with a single tab. While the
 * rail's wheel turns, [front] is the index of the tab in front, and the counter follows it.
 */
internal fun railPage(tabs: List<String>, shown: String?, front: Int = -1): RailPage? {
    val at = if (front in tabs.indices) front else tabs.indexOf(shown)
    return if (at < 0 || tabs.size < 2) null else RailPage(at + 1, tabs.size)
}

/** A minute of the wall clock, in ms. */
internal const val RAIL_CLOCK_MINUTE_MS = 60_000L
/** How long after a minute's turn the rail's clock reads the time again, so that the minute has turned when it is formatted. */
internal const val RAIL_CLOCK_TURN_MS = 20L

/**
 * How long the rail's clock waits before it reads the time again ([WorkspaceRail]): until the wall clock's next
 * minute, and [RAIL_CLOCK_TURN_MS] past it. Its label ("H:mm") changes once a minute, so of the ticks fifteen
 * seconds apart three redrew it for nothing. A tick that comes before the minute has turned finds the same minute
 * and waits for the rest of it, a millisecond or so.
 */
internal fun railClockDelayMs(nowMs: Long): Long = RAIL_CLOCK_MINUTE_MS - Math.floorMod(nowMs, RAIL_CLOCK_MINUTE_MS) + RAIL_CLOCK_TURN_MS

/** A length the Rail board gives, at the current size ([VeloTheme.medium]). */
private val Int.rd: Dp @Composable @ReadOnlyComposable get() = VeloTheme.medium(this.dp)

/** The rail as [WorkspaceRail] describes it, with the [clock]'s text, the [battery] (null: not known yet) and the [network] given. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RailColumn(
    clock: String, battery: BatteryState?, network: DeviceNetwork,
    mark: ConnectionMark, remote: String, failure: String?, keyboard: Boolean, onReconnect: () -> Unit, menuEnabled: Boolean,
    fix: String?, onCopyCommand: () -> Unit,
    overviewOpen: Boolean, sidebarOpen: Boolean, keepScreenOn: Boolean, onKeepScreenOn: () -> Unit,
    keyboardAvailable: Boolean, onMenu: () -> Unit, onKeyboard: () -> Unit, onSidebar: () -> Unit, onOverview: () -> Unit, menu: @Composable () -> Unit,
    page: RailPage?,
    onLongPressSidebar: (() -> Unit)? = null, railOnLeft: Boolean = false,
    icon: String,
    onFullScreen: (() -> Unit)? = null,
    strip: @Composable ColumnScope.() -> Unit,
) {
    val sizes = VeloTheme.sizes
    // "00:00" is the widest text the clock can show, so one measurement at scale 1 bounds every time of day.
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val clockStyle = VeloTheme.type.clock.naturalLines()
    val clockWidth = remember(measurer, clockStyle, density.density) {
        measurer.measure("00:00", clockStyle, maxLines = 1, softWrap = false, density = Density(density.density, 1f)).size.width
    }
    val clockLimit = with(density) { (sizes.rail - sizes.gapCompact * 2).toPx() } / clockWidth
    val clockDensity = Density(density.density, clockFontScale(density.fontScale, clockLimit))
    val statusBar = WindowInsets.statusBarsIgnoringVisibility.getTop(density).toFloat()
    var railTop by remember { mutableStateOf(0f) }
    val roomyTop = with(density) { railTopPadding(statusBar, railTop, StatusBarClearance.toPx(), 16.rd.toPx()).toDp() }
    BoxWithConstraints(Modifier.testTag("rail").semantics { isTraversalGroup = true }.width(sizes.rail).fillMaxHeight().onGloballyPositioned { railTop = it.positionInWindow().y }
        .clip(rounded(30.rd)).background(VeloTheme.surface.surface)) {
        // A squeezed rail starts its clock 12 down, a roomy one 16; each keeps below the status bar's clearance.
        val fullBody = RailFullBody + if (onFullScreen != null) sizes.control + 10.rd else 0.dp
        val squeezed = railSqueezed(maxHeight, roomyTop, fullBody)
        val top = with(density) {
            railTopPadding(statusBar, railTop, StatusBarClearance.toPx(), (if (squeezed) 12 else 16).rd.toPx()).toDp()
        }
        val spacing = Arrangement.spacedBy(if (squeezed) 2.rd else 10.rd)
        Column(Modifier.fillMaxSize().padding(bottom = (if (squeezed) 2 else 6).rd),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = spacing) {
            // The keyboard can leave too little room for all the controls. Only those above Sidebar scroll.
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = top),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = spacing) {
                CompositionLocalProvider(LocalDensity provides clockDensity) {
                    Text(clock, Modifier.testTag("rail-clock"), color = VeloTheme.surface.text, style = clockStyle, maxLines = 1)
                }
                if (battery != null) BatteryGauge(battery, network, Modifier.testTag("rail-battery"), faceModifier = Modifier.testTag("rail-battery-level"))
                ConnectionStatus(mark, icon, remote, failure, onReconnect, fix, onCopyCommand)
                // The board's 6 between the status above and the controls under it, where the rail has room for it.
                if (!squeezed) Spacer(Modifier.height(6.rd))
                Box {
                    GlassIconButton(Icons.Default.MoreHoriz, "Pane menu", onMenu, Modifier.testTag("rail-pane-menu"), enabled = menuEnabled)
                    menu()
                }
                GlassIconButton(if (keepScreenOn) CupFull else CupEmpty, "Keep screen on", onKeepScreenOn, Modifier.testTag("rail-keep-screen-on"),
                    selected = keepScreenOn)
                // What is left between the top and the bottom buttons: it takes the room, however little.
                strip()
                // The tab's place among the window's tabs, where the rail has room: a short rail gives it up for its buttons (#548).
                if (page != null && !squeezed) Text(page.text, Modifier.testTag("rail-page-counter").clearAndSetSemantics { contentDescription = page.description },
                    color = VeloTheme.surface.secondary, style = VeloTheme.type.caption.naturalLines(), maxLines = 1)
                onFullScreen?.let { GlassIconButton(Icons.Default.Fullscreen, EnterTabFullScreen, it, Modifier.testTag("rail-enter-full-screen")) }
                GlassIconButton(Icons.Default.GridView, "Overview", onOverview, Modifier.testTag("rail-overview"), selected = overviewOpen)
                if (keyboardAvailable) GlassIconButton(if (keyboard) Icons.Default.KeyboardHide else Icons.Default.Keyboard, "Keyboard", onKeyboard,
                    Modifier.testTag("rail-keyboard"), selected = keyboard)
            }
            // The same glyph as the sidebar's own Toggle Sidebar button: both buttons do one thing, so they look alike.
            GlassIconButton(ImageVector.vectorResource(R.drawable.ic_toolbar_sidebar), "Sidebar", onSidebar, Modifier.testTag("rail-sidebar"),
                selected = sidebarOpen, onLongClick = onLongPressSidebar, onLongClickLabel = onLongPressSidebar?.let { moveRailLabel(railOnLeft) })
        }
    }
}

/**
 * The connection of the active remote, as a status under the clock: its [icon] drawn as the
 * state's mark ([ConnectionMarkIcon]), with no button around it. A tap says which remote it is and how it is
 * doing, with the [failure] that keeps it down when one is known, and offers "Reconnect" when
 * its phase does, and "Copy command" when the failure has a one-line [fix] (convenience C).
 */
@Composable
private fun ConnectionStatus(mark: ConnectionMark, icon: String, remote: String, failure: String?, onReconnect: () -> Unit, fix: String?, onCopyCommand: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // The mark at the Rail board's 22; the touch target reaches the least size around it, over the gauge
        // above, which takes no tap ([androidx.compose.ui.platform.ViewConfiguration.minimumTouchTargetSize]).
        Box(Modifier.testTag("rail-connection").size(22.rd).clickable(role = Role.Button, onClickLabel = "Show connection") { open = true },
            contentAlignment = Alignment.Center) {
            ConnectionMarkIcon(mark, icon, size = 22.rd)
        }
        VeloPopover(open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = VeloTheme.sizes.menuMinWidth)) {
            Text(remote, color = VeloTheme.surface.text, style = VeloTheme.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val tint = when (mark.level) {
                ConnectionLevel.Up -> VeloTheme.surface.ok
                ConnectionLevel.Busy -> VeloTheme.surface.warning
                ConnectionLevel.Down -> VeloTheme.surface.danger
            }
            Text(mark.word, color = tint, style = VeloTheme.type.caption)
            failure?.let { Text(it, color = VeloTheme.surface.secondary, style = VeloTheme.type.caption) }
            if (mark.canReconnect) MenuItem("Reconnect", { open = false; onReconnect() }, icon = Icons.Default.Refresh)
            if (fix != null) MenuItem(COPY_COMMAND, { open = false; onCopyCommand() }, icon = Icons.Default.ContentCopy)
        }
    }
}

/** The colour of a connection [level]: the rail's mark, the capsule's and the sidebar's dot share it. */
internal fun levelStatus(level: ConnectionLevel): Status = when (level) {
    ConnectionLevel.Up -> Status.Ok
    ConnectionLevel.Busy -> Status.Warning
    ConnectionLevel.Down -> Status.Danger
}

/** How much of its ink the connection glyph keeps while it connects: dimmed, the same hue. derived: the owner asked for one colour. */
internal const val ConnectingAlpha = 0.45f

/**
 * The connection [mark] drawn as the remote's chosen [icon] (its saved `Remote.icon`, read by [remoteIconDrawable]:
 * none chosen is the laptop), in one colour ([ink], the text of the surface it is on): the shape says the level, not
 * a colour (RailMark board, #325). Connected, the icon as is; connecting, at [ConnectingAlpha]; down, a slash across
 * it ([slashed]). The rail and the capsule over paused panes both draw it, so the two cannot show different marks for
 * one connection. A reader hears the connection, not the icon.
 */
@Composable
internal fun ConnectionMarkIcon(mark: ConnectionMark, icon: String, modifier: Modifier = Modifier, ink: Color = VeloTheme.surface.text,
                                size: Dp = VeloTheme.sizes.iconSmall) {
    // This is the link to the remote, not the device's network (the battery gauge shows that).
    val tint = if (mark.level == ConnectionLevel.Busy) ink.copy(alpha = ConnectingAlpha) else ink
    val slash = if (mark.level == ConnectionLevel.Down) Modifier.slashed(ink) else Modifier
    Icon(painterResource(remoteIconDrawable(icon, forDevice = false)), "Connection: ${mark.word}", modifier.size(size).then(slash), tint = tint)
}

/** The down mark's slash on the icon's 24 grid: from (3,3) to (21,21), [SlashStroke] wide, round ends. */
private val SlashFrom = Offset(3f, 3f)
private val SlashTo = Offset(21f, 21f)
internal const val SlashStroke = 1.8f
/** The band around the slash where the icon's lines are cut away: 1.5 on each side of it. */
internal const val SlashCut = SlashStroke + 2 * 1.5f

/**
 * Draws a slash in [ink] across what it is applied to, with the lines under it cut away [SlashCut] wide. The cut is
 * transparent, not the ground's colour, so the mark looks the same over any surface: the icon is drawn into a layer of
 * its own, the band is cleared there, and the slash is drawn last.
 */
private fun Modifier.slashed(ink: Color): Modifier = graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
    drawContent()
    val unit = size.width / 24f
    val from = SlashFrom * unit
    val to = SlashTo * unit
    drawLine(Color.Black, from, to, strokeWidth = SlashCut * unit, cap = StrokeCap.Round, blendMode = BlendMode.Clear)
    drawLine(ink, from, to, strokeWidth = SlashStroke * unit, cap = StrokeCap.Round)
}
