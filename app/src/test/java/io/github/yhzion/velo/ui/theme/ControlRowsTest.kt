package io.github.yhzion.velo.ui.theme

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.fidelity.HostActivityRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The rows a settings group is built from (#917): a row that takes a tap is never lower than the least touch target,
 * at every size, and so at Small, where the boards' lengths shrink the most.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class ControlRowsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private var size by mutableStateOf(UiSize.Small)
    private var composed = false

    /** A group with one row of each kind in it, on the sheet, at [at]. */
    private fun show(at: UiSize) {
        size = at
        if (!composed) compose.setContent {
            val now = size
            VeloTheme(now) {
                VeloSurface(VeloTheme.colors.sheet) {
                    Column(Modifier.fillMaxSize().background(VeloPalettes.dark.sheet.surface)) {
                        GroupCard(Modifier.fillMaxWidth()) {
                            NavigationRow("Font", {}, tag = "navigation")
                            GroupDivider()
                            SwitchRow("Sound", true, {}, tag = "switch")
                            GroupDivider()
                            SwitchRow("Activity", true, {}, tag = "captioned", subtitle = "A second line under the first")
                            GroupDivider()
                            SettingRow("Size", tag = "setting") { Text("Medium") }
                            GroupDivider()
                            ActionRow("Add Remote…", Icons.Default.Add, {}, tag = "action")
                        }
                    }
                }
            }
        }
        composed = true
        compose.waitForIdle()
    }

    @Test fun aRowThatTakesATapIsNeverUnderTheLeastTouchTargetAtAnySize() {
        show(UiSize.Small)
        val rows = listOf("navigation-row", "switch-row", "captioned-row", "setting-row", "action")
        for (size in UiSize.entries) {
            show(size)
            for (row in rows) compose.onNodeWithTag(row).assertHeightIsAtLeast(MinTouch)
        }
    }
}
