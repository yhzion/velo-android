package io.github.yhzion.velo.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.FontSlot
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.faceChoices
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FontSlotPickerTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private fun show(host: SettingsHost) {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) { TerminalFontSettings(host) }
            }
        }
    }

    private val list get() = compose.onNodeWithTag("font-picker-content")

    private fun open(slot: FontSlot) {
        list.performScrollToIndex(0)
        compose.onNodeWithTag("font-slot-menu").performClick()
        compose.onNodeWithText(slot.label).performClick()
    }

    @Test fun automaticClearsAnUnavailableFaceEvenIfItAlreadyLooksSelected() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext())
        val prefs = host.context.getSharedPreferences("unavailable-face", Context.MODE_PRIVATE)
        val slot = FontSlot.Bold
        val face = TerminalFont.CASCADIA_CODE.faceChoices().first()
        Settings(prefs).saveFace(slot, face)
        val missing = Settings(prefs) { null }
        assertNull(missing.styleFaces[slot])
        show(object : SettingsHost by host { override val settings = missing })
        open(slot)
        list.performScrollToNode(hasText("Automatic"))
        compose.onNodeWithText("Automatic").assertIsSelected().performClick()
        compose.runOnIdle {
            assertFalse(prefs.contains(slot.preference))
            assertNull(Settings(prefs).styleFaces[slot]) // Face is available again.
        }
    }

    @Test fun automaticIsDisabledUntilThePendingImportSelectsItsFace() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext())
        val pending = ArrayDeque<Runnable>()
        var pause = false
        show(object : SettingsHost by host {
            override val io = Executor { if (pause) pending.addLast(it) else it.run() }.asCoroutineDispatcher()
            override fun importFont(uri: Uri) = listOf(TerminalFont.CASCADIA_CODE)
        })
        open(FontSlot.Italic)
        compose.onNodeWithTag("font-import-button").performClick()
        compose.runOnIdle {
            val activity = shadowOf(compose.activity)
            pause = true
            activity.receiveResult(activity.nextStartedActivityForResult.intent, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://test/font")))
        }
        list.performScrollToNode(hasText("Automatic"))
        compose.onNodeWithText("Automatic").assertIsNotEnabled()
        compose.runOnIdle {
            pause = false
            while (pending.isNotEmpty()) pending.removeFirst().run()
        }
        compose.onNodeWithText("Automatic").assertIsEnabled()
        compose.runOnIdle { assertEquals(TerminalFont.CASCADIA_CODE.faceChoices().single { it.style == FontSlot.Italic.style }.id, host.settings.styleFaces[FontSlot.Italic]?.id) }
    }

    @Test fun chooseAndResetFacesWithoutChangingTheNormalFont() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext())
        var refreshes = 0
        val recordingHost = object : SettingsHost by host {
            override fun pushFont() { refreshes++ }
        }
        show(recordingHost)
        fun pick(label: String) {
            list.performScrollToNode(hasText(label))
            compose.onNodeWithText(label).performClick().assertIsSelected()
        }
        for (slot in FontSlot.entries) {
            open(slot)
            pick("Cascadia Code Regular")
        }
        open(FontSlot.Bold)
        pick("Automatic")
        compose.runOnIdle {
            assertEquals(4, refreshes)
            assertEquals(TerminalFont.JETBRAINS, host.settings.font)
            assertEquals(setOf(FontSlot.Italic, FontSlot.BoldItalic), host.settings.styleFaces.keys)
        }
    }
}
