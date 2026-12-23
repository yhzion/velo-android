package io.github.yhzion.velo.ui

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The session this phone made last, on whichever remote, until a sidebar has listed it (#1332). The core tells of one
 * as the server makes it ([io.github.yhzion.velo.core.CoreListener.onCreated]) and never of one that another device
 * made. The app keeps it, not the sidebar: on a phone that closes as the session is made, and is opened later. In
 * memory only.
 */
@Stable
internal class MadeSession {
    /** The server's id of it ([session]), and the address of the connection that made it ([url]). */
    data class Made(val url: String, val session: String)

    var last by mutableStateOf<Made?>(null)
}

/** What keeps the sidebar's list where it is ([ShowMadeSession]): a finger on it, or a screen reader's focus on one of its rows. */
internal class ListHold {
    var finger = false
    var place: LayoutCoordinates? = null

    /** The row of [items] that has the screen reader's focus in [view], above [end] px, where the Filter field's band begins. */
    fun read(view: View, items: List<LazyListItemInfo>, end: Float): LazyListItemInfo? {
        val manager = view.context.getSystemService(AccessibilityManager::class.java)
        if (manager?.isTouchExplorationEnabled != true) return null
        val node = view.accessibilityNodeProvider?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return null
        val top = place?.takeIf { it.isAttached }?.positionInRoot()?.y ?: return null
        val origin = IntArray(2).also(view::getLocationOnScreen)
        val y = Rect().also(node::getBoundsInScreen).centerY() - origin[1] - top
        return items.firstOrNull { y < end && y >= it.offset && y < it.offset + it.size }
    }
}

/** The list's part of a [ListHold]: where it is, and whether a finger is on it, also one that a row or the scroll took. */
internal fun Modifier.listHold(hold: ListHold): Modifier = onPlaced { hold.place = it }.pointerInput(hold) {
    awaitPointerEventScope {
        while (true) hold.finger = awaitPointerEvent().changes.any { it.pressed }
    }
}

/** How long the list keeps the row of a session made here in view, after its first listing, while more of it comes. */
internal const val MADE_SESSION_FOLLOW_MS = 1_000L

/**
 * Brings the session this phone made last ([made]) into view in the sidebar's [list] (#1332), the first time its remote
 * lists it: its header, [height] px tall, above the Filter field's band, [band] px tall. The [rules] say whether the list
 * scrolls, as for a moved row ([ReorderRules.keepInView]), and it goes no further than shows it. For
 * [MADE_SESSION_FOLLOW_MS] it stays in view while the list changes: its tab comes, or one above it.
 *
 * One session scrolls the list once at most. It does not where the row is not listed (its remote is folded, or the
 * filter or Activity is on), nor under the person's finger or their own scroll, nor where the row a screen reader reads
 * would go out of view ([hold]); and nothing makes up for it later. A session that waited as the sidebar opened has that
 * opening only: the list opens on it, and glides to a later one where animations are on ([animated]).
 */
@Composable
internal fun ShowMadeSession(
    made: MadeSession, hosts: List<SidebarHost>, list: LazyListState, index: ItemIndex, rules: ReorderRules, hold: ListHold,
    height: Int, band: Float, animated: Boolean,
) {
    val view = LocalView.current
    val remotes by rememberUpdatedState(hosts)
    val tall by rememberUpdatedState(height)
    val foot by rememberUpdatedState(band)
    val glides by rememberUpdatedState(animated)
    DisposableEffect(made) {
        val waited = made.last
        onDispose { if (made.last === waited) made.last = null }
    }
    LaunchedEffect(made, list, index, rules, hold) {
        fun held() = hold.finger || list.isScrollInProgress
        // Every row lies where [index] has it: the rows of a state that has just come are in the list's next layout.
        suspend fun laidOut() = snapshotFlow { list.layoutInfo }.first { it.visibleItemsInfo.all { row -> index[row.key] == row.index } }
        // False where the list does not have the row, as something hides it, or is held.
        suspend fun show(key: String, glide: Boolean): Boolean {
            // Again after a scroll: a row that came above it meanwhile leaves the list short of it.
            repeat(3) {
                val layout = laidOut()
                val at = index[key]
                if (at == null || held()) return false
                val end = layout.viewportEndOffset - foot
                // A row the list did not lay out is above the view or below it.
                val top = layout.visibleItemsInfo.firstOrNull { it.index == at }?.offset?.toFloat()
                    ?: if (at < (layout.visibleItemsInfo.firstOrNull()?.index ?: 0)) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
                val to = when (rules.keepInView(top, tall.toFloat(), 0f, end)) {
                    KeepInView.Stay -> return true
                    KeepInView.Top -> 0
                    // Its bottom at the view's: the item starts that much above the bottom.
                    KeepInView.Bottom -> (end - tall).toInt()
                }
                hold.read(view, layout.visibleItemsInfo, end)?.let { row ->
                    val after = row.offset + to - top
                    if (after < 0f || after + row.size > end) return true
                }
                if (glide) list.animateScrollToItem(at, -to) else list.scrollToItem(at, -to)
            }
            return true
        }
        val waited = made.last
        snapshotFlow {
            made.last?.let { new -> remotes.firstOrNull { it.lists(new) }?.let { new to "s:${it.remote.id}${new.session}" } }
        }.filterNotNull().collectLatest { (new, key) ->
            made.last = null
            coroutineScope {
                val late = mutableStateOf(false)
                launch {
                    delay(MADE_SESSION_FOLLOW_MS)
                    late.value = true
                }
                while (!late.value && show(key, glides && new != waited)) {
                    val shown = list.layoutInfo
                    val lists = index.lists
                    val place = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
                    snapshotFlow { late.value || list.layoutInfo !== shown }.first { it }
                    // The same rows at another place: the person scrolled, or went elsewhere in the list.
                    if (index.lists == lists && list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset != place) break
                }
            }
        }
    }
}

/** Whether this is the remote that made [made], and its state has the session by now. */
private fun SidebarHost.lists(made: MadeSession.Made) = remote.url == made.url && state.sessions.any { it.id == made.session }
