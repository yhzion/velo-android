package io.github.yhzion.velo.ui

import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.RetainedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.BottomBarBackground
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.VeloTheme

/**
 * Only this window handles copy-mode keys. The terminal keeps its IME target but has no writable editor.
 * `/` opens the pane's search in a window of its own, which takes the keyboard; the match it moves to is the
 * copy-mode cursor (the core's rule). Esc closes the search back to copy mode, and Esc again leaves it.
 */
@Composable
internal fun PaneCopyMode(
    conn: HostConnection,
    block: String,
    label: String,
    searching: Boolean? = null,
    onSearchingChange: ((Boolean) -> Unit)? = null,
    close: () -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    var localSearching by retain { mutableStateOf(false) }
    var localQuery by retain { mutableStateOf("") }
    // The fallback bar (no workspace host) owns its options like the host does (#928).
    var localOptions by remember { mutableIntStateOf(0) }
    var localOptionsExpanded by remember { mutableStateOf(false) }
    val hosted = searching != null && onSearchingChange != null
    val isSearching = searching ?: localSearching
    fun setSearching(open: Boolean) {
        if (onSearchingChange != null) onSearchingChange(open) else localSearching = open
    }
    // The key whose press was `/`: its release opens the search, whatever Shift is doing by then.
    var slashKey by remember { mutableIntStateOf(KeyEvent.KEYCODE_UNKNOWN) }
    fun copy() = copyToClipboard(context, conn.selectedText(block))
    fun selectAll() { conn.selectAll(block) }
    // An activity made again goes on in it: what is selected stays (#1367).
    RetainedEffect(conn, block) {
        conn.copyModeKey(block, KeyEvent.KEYCODE_UNKNOWN, false)
        onRetire { conn.copyModeKey(block, KeyEvent.KEYCODE_ESCAPE, false) }
    }
    if (isSearching) {
        if (!hosted) {
            OverlayHost({ setSearching(false) }, dims = false) {
                PaneSearchBar(
                    conn = conn,
                    block = block,
                    label = label,
                    query = localQuery,
                    onQueryChange = { localQuery = it },
                    onClose = { setSearching(false) },
                    modifier = Modifier.align(Alignment.TopCenter),
                    options = localOptions,
                    onOptionsChange = { localOptions = it },
                    optionsExpanded = localOptionsExpanded,
                    onOptionsExpandedChange = { localOptionsExpanded = it },
                )
            }
        }
        return
    }
    OverlayHost(close, keepImeTarget = true, dims = false) {
        OverlaySurface(Modifier.align(Alignment.BottomCenter).onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            if (key.action == KeyEvent.ACTION_UP && key.keyCode == slashKey) {
                slashKey = KeyEvent.KEYCODE_UNKNOWN
                setSearching(true)
                return@onPreviewKeyEvent true
            }
            if (key.action == KeyEvent.ACTION_DOWN && !key.isCtrlPressed && !key.isAltPressed &&
                (key.keyCode == KeyEvent.KEYCODE_SLASH && !key.isShiftPressed || key.unicodeChar == '/'.code)) {
                slashKey = key.keyCode
                return@onPreviewKeyEvent true
            }
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END -> {
                    if (key.action == KeyEvent.ACTION_DOWN) conn.copyModeKey(block, key.keyCode, key.isShiftPressed)
                    true
                }
                KeyEvent.KEYCODE_A -> if (key.hasModifiers(KeyEvent.META_CTRL_ON)) {
                    if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) selectAll()
                    true
                } else false
                KeyEvent.KEYCODE_C -> if (key.hasModifiers(KeyEvent.META_CTRL_ON)) {
                    if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) copy()
                    true
                } else false
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (key.action == KeyEvent.ACTION_UP) close()
                    true
                }
                else -> false
            }
        }.focusRequester(focus).focusable()) {
            BottomBarBackground(VeloTheme.surface.surface)
            Row(Modifier.padding(horizontal = VeloTheme.sizes.overlayPadding), verticalAlignment = Alignment.CenterVertically) {
                // Two lines at most, so the bar keeps its height on a phone: the buttons beside it name Find, Select all,
                // Copy and Exit, so the hint names only what no button shows.
                Text("$label · Copy mode\nShift+arrows select", Modifier.weight(1f), style = VeloTheme.type.caption,
                    color = VeloTheme.surface.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                RowIconButton(Icons.Default.Search, "Find in pane", { setSearching(true) })
                RowIconButton(Icons.Default.SelectAll, "Select all", ::selectAll)
                RowIconButton(Icons.Default.ContentCopy, "Copy selection", ::copy)
                RowIconButton(Icons.Default.Close, "Exit copy mode", close)
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
