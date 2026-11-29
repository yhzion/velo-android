package io.github.yhzion.velo.ui

import android.app.Application
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.descendants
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class PaneTapKeyboardTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun firstTapSelectsThePaneAndTheNextOpensTheKeyboard() {
        val window = WindowInfo("w", layout = LayoutNode(dir = "row", first = LayoutNode(block = "a"), second = LayoutNode(block = "b")))
        var focused by mutableStateOf("a")
        lateinit var input: TerminalInputView
        compose.setContent {
            val conn = rememberFakeConnection(UiState())
            val context = LocalContext.current
            input = remember { TerminalInputView(context).apply { workspaceAcceptsInput = true } }
            VeloTheme {
                Box {
                    AndroidView({ input }, Modifier.size(1.dp))
                    WindowPanes(conn, window, focused, 4.dp, 4.dp, input, preview = false, controls = true,
                        haptics = false, handles = null, returning = emptySet(), focusMark = { 1f },
                        onFinger = {}, onFocus = { focused = it })
                }
            }
        }
        fun checkPane(block: String, keyboardUp: Boolean) = compose.runOnIdle {
            assertEquals(block, focused)
            assertEquals(keyboardUp, shadowOf(input.context.getSystemService(InputMethodManager::class.java)).isSoftInputVisible)
        }
        // Robolectric lays out the SurfaceViews without delivering the native surface callback.
        compose.runOnIdle {
            (input.rootView as ViewGroup).descendants.filterIsInstance<PaneSurfaceView>().forEach {
                it.surfaceChanged(it.holder, android.graphics.PixelFormat.OPAQUE, it.width, it.height)
            }
        }
        checkPane("a", false)
        compose.onNodeWithTag("pane-2").performTouchInput { click() }
        checkPane("b", false)
        compose.onNodeWithTag("pane-2").performTouchInput { click() }
        checkPane("b", true)
        compose.onNodeWithTag("pane-1").performTouchInput { click() }
        checkPane("a", true)
    }
}
