package io.github.yhzion.velo.ui

import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.VeloTheme

/** Only this window handles copy-mode keys. The terminal keeps its IME target but has no writable editor. */
@Composable
internal fun PaneCopyMode(conn: HostConnection, block: String, label: String, close: () -> Unit) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    fun copy() = copyToClipboard(context, conn.selectedText(block))
    DisposableEffect(conn, block) {
        conn.copyModeKey(block, KeyEvent.KEYCODE_UNKNOWN, false)
        onDispose { conn.copyModeKey(block, KeyEvent.KEYCODE_ESCAPE, false) }
    }
    OverlayHost(close, keepImeTarget = true, dims = false) {
        OverlaySurface(Modifier.align(Alignment.BottomCenter).onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END -> {
                    if (key.action == KeyEvent.ACTION_DOWN) conn.copyModeKey(block, key.keyCode, key.isShiftPressed)
                    true
                }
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
            Row(Modifier.padding(horizontal = VeloTheme.sizes.overlayPadding), verticalAlignment = Alignment.CenterVertically) {
                Text("$label · Copy mode\nArrows, PgUp/PgDn or Home/End to move. Hold Shift to select. Ctrl+C to copy. Esc to exit.",
                    Modifier.weight(1f), style = VeloTheme.type.caption, color = VeloTheme.surface.text)
                RowIconButton(Icons.Default.ContentCopy, "Copy selection", ::copy)
                RowIconButton(Icons.Default.Close, "Exit copy mode", close)
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
