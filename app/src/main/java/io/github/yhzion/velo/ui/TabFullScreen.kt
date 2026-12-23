package io.github.yhzion.velo.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.R
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GlassIconButton
import io.github.yhzion.velo.ui.theme.MenuDivider
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.naturalLines

internal const val EnterTabFullScreen = "Enter Tab Full Screen"
internal const val ExitTabFullScreen = "Exit Tab Full Screen"
internal const val ShowTabOverview = "Show Tab Overview"
internal const val FourFingerSetting = "Four-finger full screen"
internal const val FourFingerHint = "Spread to enter. Pinch to exit. Buttons and menus still work when off."
internal const val FourFingerTag = "workspace-four-finger-full-screen"
internal const val FullScreenKeyboardSetting = "Show keyboard in tab full screen"
internal const val FullScreenKeyboardHint = "Allow the Android keyboard and Velo key bar in tab full screen."
internal const val FullScreenKeyboardTag = "keyboard-in-tab-full-screen"

internal val LocalFullScreenPaneTap = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalPaneSelectionChanged = staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }
internal const val FullScreenControlsDelayMs = 3000
/** The room between the minimized capsules' row and the tab controls that end their line (#1250). */
internal val FullScreenControlsGap = 8.dp

/** An IME shown before entering belongs to this visit to this input target, not to the next tab. */
internal data class FullScreenImeTarget(
    val connection: HostConnection, val session: String?, val window: String?, val block: String?,
    val link: Int, val visit: Long,
)

@Composable
internal fun rememberTouchExploration(): Boolean {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var exploring by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        exploring = manager?.isTouchExplorationEnabled == true
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return exploring
}

/**
 * The tab controls of tab full screen (#1250): one floating `⋯` whose menu exits full screen, opens the command palette,
 * Tab Overview or the sidebar, and shows or hides the keyboard. It stands at the end of the minimized capsules' line
 * ([fullScreenControlsPlace]). It fades in while [visible] and out after, drawn without a tap or the focus while it
 * goes. [onFocus] says whether it holds the keyboard focus, which keeps it shown.
 */
@Composable
internal fun FullScreenTabControls(
    visible: Boolean, expanded: Boolean, onExpanded: (Boolean) -> Unit, onFocus: (Boolean) -> Unit, onExit: () -> Unit,
    onOverview: (() -> Unit)?, onPalette: () -> Unit, onSidebar: () -> Unit, keyboard: Boolean, onKeyboard: (() -> Unit)?,
    modifier: Modifier = Modifier,
) = AnimatedVisibility(visible, modifier, enter = fadeIn(tween(100)), exit = fadeOut(tween(180))) {
    val size = VeloTheme.sizes.control.coerceAtLeast(MinTouch)
    VeloSurface(VeloTheme.colors.chrome) {
        if (visible) Box {
            val reportFocus by rememberUpdatedState(onFocus)
            DisposableEffect(Unit) { onDispose { reportFocus(false) } }
            GlassIconButton(Icons.Default.MoreHoriz, "Tab controls", { onExpanded(true) },
                Modifier.size(size).testTag("full-screen-tab-controls").onFocusChanged { reportFocus(it.isFocused) })
            VeloMenu(expanded, onDismissRequest = { onExpanded(false) }, keepImeTarget = true) {
                fun action(run: () -> Unit): () -> Unit = { onExpanded(false); run() }
                MenuItem(ExitTabFullScreen, action(onExit), icon = Icons.Default.FullscreenExit)
                MenuDivider()
                MenuItem("Command Palette", action(onPalette), icon = Icons.Default.Search)
                onOverview?.let { MenuItem(ShowTabOverview, action(it), icon = Icons.Default.GridView) }
                MenuItem("Show Sidebar", action(onSidebar), icon = ImageVector.vectorResource(R.drawable.ic_toolbar_sidebar))
                onKeyboard?.let { toggle ->
                    MenuItem(if (keyboard) "Hide Keyboard" else "Show Keyboard", action(toggle),
                        icon = if (keyboard) Icons.Default.KeyboardHide else Icons.Default.Keyboard)
                }
            }
        } else Box(Modifier.size(size).glass(Capsule), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MoreHoriz, null, Modifier.size(VeloTheme.sizes.icon), tint = VeloTheme.surface.onGlass)
        }
    }
}

internal val fullScreenOverviewRoom: Dp
    @Composable get() = maxOf(VeloTheme.medium(62.dp), VeloTheme.sizes.control.coerceAtLeast(MinTouch) + 8.dp)

@Composable
internal fun FullScreenOverviewHeader(overview: OverviewState, onExit: () -> Unit, modifier: Modifier = Modifier) {
    val room = fullScreenOverviewRoom
    val enabled by remember(overview) { derivedStateOf { overview.progress == 1f && overview.isOpen } }
    BoxWithConstraints(modifier.fillMaxWidth().height(room).graphicsLayer {
        alpha = overview.progress
        translationY = -size.height * .6f * (1f - alpha)
    }.background(VeloTheme.colors.backdrop.surface).pointerInput(Unit) {}) {
        val wide = maxWidth >= VeloTheme.medium(400.dp) && LocalDensity.current.fontScale < 1.3f
        VeloSurface(VeloTheme.colors.chrome) {
            Row(Modifier.fillMaxWidth().height(room).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back to tab", overview::close,
                    Modifier.size(VeloTheme.sizes.control.coerceAtLeast(MinTouch)).testTag("overview-full-screen-back"), enabled = enabled)
                Text("Tab Overview", Modifier.weight(1f).semantics { heading() }, color = VeloTheme.colors.backdrop.text,
                    style = VeloTheme.type.pageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (wide) VeloButton(ExitTabFullScreen, onExit, enabled = enabled,
                    icon = rememberVectorPainter(Icons.Default.FullscreenExit), tag = "overview-full-screen-exit")
                else GlassIconButton(Icons.Default.FullscreenExit, ExitTabFullScreen, onExit,
                    Modifier.size(VeloTheme.sizes.control.coerceAtLeast(MinTouch)).testTag("overview-full-screen-exit"), enabled = enabled)
            }
        }
    }
}

/**
 * Where the tab controls stand in the pane area (#1250): its top right, on the line of the minimized capsules at a top
 * corner ([insets]), centred on a capsule's height, as far in from the right edge as the capsules. The capsules at a top
 * corner end [FullScreenControlsGap] before them ([fullScreenCapsuleInsets]), so neither covers the other, and both
 * keep their places whether the controls show or not.
 */
@Composable
internal fun BoxScope.fullScreenControlsPlace(insets: CapsuleInsets): Modifier {
    val edge = VeloTheme.sizes.control.coerceAtLeast(MinTouch)
    return Modifier.align(AbsoluteAlignment.TopRight)
        .absolutePadding(top = insets.top + (MinimizedCapsuleHeight - edge) / 2, right = insets.side)
}

/** [insets] that keep the tab controls and their gap at the right end of a top corner's row in tab full screen (#1250). */
@Composable
internal fun fullScreenCapsuleInsets(insets: CapsuleInsets): CapsuleInsets =
    insets.copy(reserve = VeloTheme.sizes.control.coerceAtLeast(MinTouch) + FullScreenControlsGap)
