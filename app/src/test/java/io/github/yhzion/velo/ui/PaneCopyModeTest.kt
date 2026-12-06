package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.rememberFakeConnection
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneCopyModeTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun paneMenuOpensLocalControlsAndEscapeEndsThem() {
        val block = "block:two"
        val window = WindowInfo("tab", layout = LayoutNode(block = block))
        lateinit var context: Context
        ShadowVeloCore.events.clear()
        ShadowVeloCore.keys.clear()
        compose.setContent {
            context = LocalContext.current
            val conn = rememberFakeConnection(UiState(status = "connected", window = window.id, windows = listOf(window)))
            var menu by remember { mutableStateOf(true) }
            var target by remember { mutableStateOf<String?>(null) }
            VeloTheme {
                Box {
                    PaneMenu(window, block, { menu = false }, conn, onCopyMode = { target = it }, onAutoSplit = {}, onFind = {},
                        onNotifications = {}, onClose = {}, onCloseOthers = { _, _ -> }, onCompose = { _, _ -> }, showing = { it }, keyboard = true,
                        expanded = menu, onMoveToNewTab = {}, onForwardPort = {})
                    target?.let { PaneCopyMode(conn, it, "Pane 1") { target = null } }
                }
            }
        }
        compose.onNodeWithText("Copy mode").performScrollTo().performClick()
        val copy = compose.onNodeWithContentDescription("Copy selection")
        copy.performKeyInput {
            pressKey(Key.PageUp)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) }
            pressKey(Key.MoveHome)
            withKeyDown(Key.ShiftLeft) { pressKey(Key.MoveEnd) }
        }
        compose.runOnIdle {
            assertEquals(listOf("copy-mode $block 0 false", "copy-mode $block ${KeyEvent.KEYCODE_PAGE_UP} false",
                "copy-mode $block ${KeyEvent.KEYCODE_DPAD_RIGHT} true", "copy-mode $block ${KeyEvent.KEYCODE_MOVE_HOME} false",
                "copy-mode $block ${KeyEvent.KEYCODE_MOVE_END} true"), ShadowVeloCore.events.filter { it.startsWith("copy-mode") })
            copyToClipboard(context, "previous clip")
            ShadowVeloCore.selection = ""
        }
        // A selection that disappeared since the move must not copy the screen or clobber a clip.
        copy.performClick()
        compose.runOnIdle {
            assertEquals("previous clip", clipboardText(context))
            ShadowVeloCore.selection = "chosen range"
        }
        copy.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) }; pressKey(Key.Escape) }
        copy.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("chosen range", clipboardText(context))
            assertEquals("", ShadowVeloCore.selection)
            assertEquals(emptyList<Any>(), ShadowVeloCore.keys)
        }
    }
}
