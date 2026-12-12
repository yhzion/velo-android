package io.github.yhzion.velo.ui

import android.content.res.Configuration
import android.view.KeyEvent as NativeKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme

/** The folded Fold8's width and the unfolded one's, in dp, at the unfolded screen's height (#918). */
internal const val FoldedWidth = 393
internal const val UnfoldedWidth = 900
internal const val ShellHeight = 894

/**
 * The settings as [SettingsPanel] draws them at [width] dp, which a test changes while they stay composed, as folding
 * the screen does: the configuration says the width, so the panel picks its layout from it. With [layered] the
 * dialogs they open are drawn over them in the same window ([OverlayLayerBox]); without it each opens in a window of
 * its own, as in the app. With [inSheet] the settings themselves are the app's sheet, a window of their own
 * ([SettingsSheet]), whose width is the screen's.
 */
@Composable
internal fun SettingsShellFrame(
    host: SettingsHost, fake: FakeSettingsHost, width: Int, session: SettingsSession, layered: Boolean = true,
    onClose: () -> Unit = {}, start: SettingsRoute = SettingsRoute(), generation: Int = 0, inSheet: Boolean = false,
) {
    val base = LocalConfiguration.current
    val config = remember(width) { Configuration(base).apply { screenWidthDp = width; screenHeightDp = ShellHeight } }
    CompositionLocalProvider(
        LocalConfiguration provides config, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
        LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides fake.keyLayoutRules,
        LocalReorderRules provides FakeReorderRules(),
    ) {
        VeloTheme(UiSize.Medium) {
            val panel = @Composable {
                Box(Modifier.requiredSize(width.dp, ShellHeight.dp)) { SettingsPanel(host, onClose, start, generation, session) }
            }
            when {
                inSheet -> SettingsSheet(host, onClose, start, generation)
                layered -> OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize().background(Color.Black)) { panel() }
                else -> panel()
            }
        }
    }
}

/** A hardware key's press or release as Android delivers it: [repeat] counts the repeats of a held key. */
internal fun hardwareKey(action: Int, code: Int = NativeKeyEvent.KEYCODE_ESCAPE, repeat: Int = 0): KeyEvent =
    KeyEvent(NativeKeyEvent(0L, 0L, action, code, repeat))

/** Escape pressed and released once on this window, as a hardware keyboard sends it. */
internal fun SemanticsNodeInteraction.pressEscape() {
    performKeyPress(hardwareKey(NativeKeyEvent.ACTION_DOWN))
    performKeyPress(hardwareKey(NativeKeyEvent.ACTION_UP))
}

/** The text field of the settings' search, the node that takes typed words. */
internal fun SemanticsNodeInteractionsProvider.searchInput(): SemanticsNodeInteraction =
    onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("settings-search")), useUnmergedTree = true)
