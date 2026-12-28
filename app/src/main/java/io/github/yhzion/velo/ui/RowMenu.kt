package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.MenuDivider
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * One line of the menu of a row in a file browser a pane shows, as the core lists it (`rex/RowMenu.zig`, #1394): its
 * [title], or a [separator]. [disabledReason] says why it cannot be done now, an empty one too; [copyPath] that choosing
 * it copies the row's path on this device as well. The action itself stays in the core: only what is shown crosses.
 */
@Serializable
internal data class RowMenuItem(
    val title: String = "", val separator: Boolean = false, val disabledReason: String? = null, val copyPath: Boolean = false,
)

/**
 * The core's answer to `rowMenu` for a pane's row: the [rows] of the entry at [path] with the [status] `ok`; `none`
 * when there is no such menu (another kind of pane, a blank or header cell, a refusal, a timeout), and the gesture
 * takes the word or the text tools instead; `stale` when the ask no longer stands, and nothing is done.
 */
@Serializable
internal data class RowMenuAnswer(val status: String = "stale", val path: String = "", val rows: List<RowMenuItem> = emptyList()) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * No text is `stale`. Text that is not an answer is `none`: it came for an ask, so the gesture may take its
         * ordinary behavior, but only while that ask is still current ([PaneRowMenu]); an ask that went stays stale.
         */
        fun parse(text: String?): RowMenuAnswer = when (text) {
            null -> RowMenuAnswer()
            else -> runCatching { json.decodeFromString<RowMenuAnswer>(text) }.getOrElse { RowMenuAnswer(status = "none") }
        }
    }
}

/** What a gesture takes when the row's menu turns out to be none (#1394): the word under a long press, or the text tools at a secondary click. */
internal enum class RowMenuFallback { Word, Tools }

/**
 * A row menu shown over its pane, from [anchor], until one of its [rows] is [run] or it is [dismiss]ed: either
 * happens once, and again does nothing, as a tap on a menu that went does nothing.
 */
internal class RowMenuShown(
    val ticket: Long, val anchor: IntRect, val path: String, val rows: List<RowMenuItem>,
    private val onRun: (RowMenuShown, Int) -> Unit, private val onDismiss: (RowMenuShown) -> Unit,
) {
    private var done = false
    /** The entry's base name, the menu's title. */
    val name: String get() = rowMenuName(path)

    /** The row at [index] of [rows], separators counted, was chosen. */
    fun run(index: Int) {
        if (done) return
        done = true
        onRun(this, index)
    }

    /** The menu went with no choice: Back, Escape, a press outside, a new gesture, the pane's change, the lost connection. */
    fun dismiss() {
        if (done) return
        done = true
        onDismiss(this)
    }
}

/** A backslash is a valid part of a Unix file name. */
internal fun rowMenuName(path: String): String {
    val normalized = if (path.startsWith('/')) path else path.replace('\\', '/')
    return normalized.trimEnd('/').substringAfterLast('/').ifEmpty { path }
}

/**
 * The row menu of a file browser a pane shows (#1394). A gesture [ask]s at its pixel, and the core answers on main.
 * While the ask stands (its ticket is the one awaited, the pane is as it was, and the core says the ticket is
 * current) an answer with a row to choose shows the menu, and any other answer, `none`, takes the gesture's ordinary
 * behavior; an ask that no longer stands does nothing at all, never the ordinary behavior, for it was made for a pane
 * that is gone or superseded. [drop] forgets a waiting answer and closes a shown menu; what ends an awaited ask alone
 * is told at [HostConnection.rowMenuPending]. On main only.
 */
internal class PaneRowMenu(
    private val view: PaneSurfaceView, private val conn: HostConnection,
    private val word: (Float, Float) -> Boolean, private val tools: (Float, Float) -> Unit,
    private val extend: (Float, Float) -> Unit, private val release: () -> Unit,
) {
    /** The ticket whose answer is awaited; 0 while none is. */
    private var waiting = 0L
    private var waitingBlock = ""
    private var waitingX = 0f
    private var waitingY = 0f
    private var waitingFallback = RowMenuFallback.Word
    private var shown: RowMenuShown? = null

    /**
     * How the connection ends this ask while its answer is awaited ([HostConnection.rowMenuPending]).
     */
    private val cancel: () -> Unit = { drop() }
    /**
     * The first and the latest point beyond a tap the finger reached while a word's answer is awaited ([drag]), and
     * whether it left: a `none` answer gives the word the drag's range.
     */
    private var dragFirstX = 0f
    private var dragFirstY = 0f
    private var dragLastX = 0f
    private var dragLastY = 0f
    private var dragged = false
    private var lifted = false

    val open: Boolean get() = shown != null

    /**
     * Asks for the menu of the row at the view's pixel ([x], [y]). False when the pane takes none: the caller does
     * what it did before. True while the answer is awaited; [otherwise] is taken only when the answer says none.
     */
    fun ask(x: Float, y: Float, otherwise: RowMenuFallback): Boolean {
        drop()
        val block = view.block
        val ticket = if (block.isEmpty() || view.onRowMenu == null) 0L else conn.rowMenuAt(block, x, y)
        if (ticket == 0L) return false
        // The pane takes the keys, as the text tools make it; the ask is for the pane as it stood then.
        view.onTextFocus()
        if (!live(block)) {
            conn.rowMenuClose(ticket)
            return true
        }
        waiting = ticket
        waitingBlock = block
        waitingX = x
        waitingY = y
        waitingFallback = otherwise
        dragged = false
        lifted = false
        conn.rowMenuPending = cancel
        conn.rowMenu(ticket) { answer -> answered(ticket, answer) }
        return true
    }

    /** Forgets a waiting answer and closes a shown menu: a new gesture, a scroll, the pane's change, the view's going. */
    fun drop() {
        unheld()
        val ticket = waiting
        waiting = 0L
        // The ticket read is the one closed, never one asked since.
        if (ticket != 0L) conn.rowMenuClose(ticket)
        shown?.dismiss()
    }

    /**
     * The connection holds this ask no longer ([HostConnection.rowMenuPending]): its answer came, or it went; never
     * the one another pane asks.
     */
    private fun unheld() {
        if (conn.rowMenuPending === cancel) conn.rowMenuPending = null
    }

    /**
     * While a word's answer is awaited, the finger that asked went beyond a tap to the view's pixel ([x], [y]): the
     * first such point and the latest are kept, and [up] says it left there. A `none` answer then takes the word with
     * the drag's range, as a long press whose word is known at once does. Nothing for another fallback.
     */
    fun drag(x: Float, y: Float, up: Boolean) {
        if (waiting == 0L || waitingFallback != RowMenuFallback.Word) return
        if (!dragged) {
            dragged = true
            dragFirstX = x
            dragFirstY = y
        }
        dragLastX = x
        dragLastY = y
        lifted = up
    }

    /** [block] is shown by the view as it was asked for: on the window, no preview, not unavailable. */
    private fun live(block: String) = view.block == block && view.isAttachedToWindow && !view.preview && !view.unavailable

    private fun answered(ticket: Long, answer: RowMenuAnswer) {
        // An ask that was dropped or superseded does nothing: no menu, no word, no tools.
        if (waiting != ticket) return
        unheld()
        waiting = 0L
        val block = waitingBlock
        // So one whose pane went, or that the core says went stale.
        if (!live(block) || !conn.rowMenuCurrent(ticket)) return conn.rowMenuClose(ticket)
        if (answer.status == "stale") return conn.rowMenuClose(ticket)
        val x = waitingX
        val y = waitingY
        val fallback = waitingFallback
        if (answer.status == "ok" && answer.rows.any { !it.separator }) {
            shown = RowMenuShown(ticket, view.screenPixel(x, y), answer.path, answer.rows, ::run, ::closed)
            view.onRowMenu?.invoke(shown)
            return
        }
        // None: the core forgets the ask, and the gesture takes what it always took.
        conn.rowMenuClose(ticket)
        when (fallback) {
            // The drag kept while the answer was awaited is the word's: from its first point, which chose the end, to
            // its last, and ended where the finger left.
            RowMenuFallback.Word -> if (word(x, y) && dragged) {
                extend(dragFirstX, dragFirstY)
                if (dragLastX != dragFirstX || dragLastY != dragFirstY) extend(dragLastX, dragLastY)
                if (lifted) release()
            }
            RowMenuFallback.Tools -> tools(x, y)
        }
    }

    /** A row of [menu] at [index] was chosen: the core sends its action once, and only after that is the path copied here. */
    private fun run(menu: RowMenuShown, index: Int) {
        shown = null
        view.onRowMenu?.invoke(null)
        val row = menu.rows.getOrNull(index)
        // No row, a separator, a row that cannot be done now, or a menu the core says went: nothing was sent, and the
        // core is told the menu closed. Otherwise the core sent the row's action once.
        if (row == null || row.separator || row.disabledReason != null || !conn.rowMenuRun(menu.ticket, index)) return conn.rowMenuClose(menu.ticket)
        // Only now, and only for a row that copies the path, does this device's clipboard take it: on this choice alone.
        if (row.copyPath) copyToClipboard(view.context, menu.path)
    }

    private fun closed(menu: RowMenuShown) {
        shown = null
        view.onRowMenu?.invoke(null)
        conn.rowMenuClose(menu.ticket)
    }
}

/** The view's pixel ([x], [y]) as a rectangle of the screen one pixel wide: where an overlay opens for it. */
internal fun PaneSurfaceView.screenPixel(x: Float, y: Float): IntRect {
    val origin = IntArray(2).also(::getLocationOnScreen)
    val left = origin[0] + x.roundToInt()
    val top = origin[1] + y.roundToInt()
    return IntRect(left, top, left + 1, top + 1)
}

/**
 * The menu of a row in a file browser a pane shows (#1394), at the pixel the gesture touched: the entry's name as it
 * is, then its rows in the server's order. Nothing is done by opening it; a row is sent when it is tapped. It goes with
 * the connection: the core forgot the menu then, and a new link does not bring it back.
 */
@Composable
internal fun RowMenuOverlay(shown: RowMenuShown?, connected: Boolean) {
    if (shown == null) return
    if (!connected) {
        LaunchedEffect(shown) { shown.dismiss() }
        return
    }
    VeloMenu(true, onDismissRequest = shown::dismiss, anchor = { shown.anchor }, keepImeTarget = true, modifier = Modifier.dismissWithEscape(shown::dismiss)) {
        val words = Modifier.padding(horizontal = VeloTheme.sizes.rowPadding, vertical = VeloTheme.sizes.menuPadding)
        // A name a person or a program gave can be of any length: one line, as it is.
        if (shown.name.isNotEmpty()) Text(shown.name, words, color = VeloTheme.surface.secondary, style = VeloTheme.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        MenuDivider()
        for ((index, row) in shown.rows.withIndex()) {
            if (row.separator) MenuDivider() else MenuItem(row.title, { shown.run(index) }, enabled = row.disabledReason == null,
                note = row.disabledReason?.takeIf { it.isNotEmpty() }, lines = 1)
        }
    }
}
