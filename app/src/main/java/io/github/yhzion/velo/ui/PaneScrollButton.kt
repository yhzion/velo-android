package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.PaneJump
import io.github.yhzion.velo.core.PaneScrolls
import io.github.yhzion.velo.ui.theme.GlassIconButton
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTheme

/** How far the panes' own controls at the lower edge rise, to stay clear of the row of minimized capsules ([noticeLift]). */
internal val LocalCapsuleLift = compositionLocalOf { 0.dp }

/**
 * The round arrow at the lower end corner of the pane [block] while it is scrolled back into its history ([PaneScrolls]);
 * a tap goes to the newest output ([onBottom]). It stands above the capsules' row and, on a [floating] pane, above the
 * resize grip, and is not drawn in a pane with no room for it there. While text is chosen in the pane ([selecting]) it
 * gives way to the selection's handles. It never takes the keyboard focus, so the terminal keeps its keys and the
 * keyboard stays; the palette has the same command for a hardware keyboard.
 */
@Composable
internal fun BoxScope.PaneScrollButton(conn: HostConnection, block: String, floating: Boolean, selecting: () -> Boolean, onBottom: () -> Unit) {
    val shown by remember(conn, block) { derivedStateOf { PaneScrolls.isBack(conn, block) && !selecting() } }
    if (!shown) return
    val edge = VeloTheme.sizes.overlayPadding
    val size = VeloTheme.sizes.control.coerceAtLeast(MinTouch)
    val under = (edge + LocalCapsuleLift.current).coerceAtLeast(if (floating) GripTarget else 0.dp)
    BoxWithConstraints(Modifier.matchParentSize(), contentAlignment = Alignment.BottomEnd) {
        if (maxHeight >= size + under && maxWidth >= size + edge) VeloSurface(VeloTheme.colors.chrome) {
            GlassIconButton(Icons.Default.ArrowDownward, jumpLabel(PaneJump.Bottom), onBottom,
                Modifier.padding(end = edge, bottom = under).focusProperties { canFocus = false }.size(size).testTag("pane-scroll-bottom-$block"))
        }
    }
}
