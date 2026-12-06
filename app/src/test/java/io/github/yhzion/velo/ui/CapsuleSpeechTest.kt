package io.github.yhzion.velo.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a screen reader hears of the capsule over paused panes (#343): the connection's state once, in the capsule's
 * text, and not again in the mark beside it. The text stays a polite live region, so a change of state while the cover
 * stays (Reconnecting… to Connection failed) is read out from the same node. The rail's mark still says
 * "Connection: <state>" (ConnectionMarkIconTest).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class CapsuleSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val manager = ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
    private val iconRules = FakeRemoteIconRules(parsed = FakeRemoteIconRules.DesignIcons.associate { it.id to it.id })
    private lateinit var view: View
    private var status by mutableStateOf("reconnecting")
    private var noNetwork by mutableStateOf(false)

    /** A screen reader is on, before anything is composed. */
    @Before fun screenReaderOn() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    private fun show() {
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalRemoteIconRules provides iconRules) {
                VeloTheme(UiSize.Medium) {
                    Box(Modifier.size(393.dp, 400.dp)) { InputPausedCover(connectionMark(status, removed = false, noNetwork = noNetwork), 8.dp, "server") }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Every node in the view that has words of its own, with those words. */
    private fun spoken(): List<Pair<AccessibilityNodeInfo, List<String>>> = compose.runOnIdle {
        val provider = view.accessibilityNodeProvider
        val result = mutableListOf<Pair<AccessibilityNodeInfo, List<String>>>()
        fun walk(id: Int) {
            val info = provider.createAccessibilityNodeInfo(id) ?: return
            Speech.words(info).takeIf { it.isNotEmpty() }?.let { result += info to it }
            for (c in 0 until info.childCount) Speech.childVirtualId(info, c)?.let(::walk)
        }
        walk(AccessibilityNodeProvider.HOST_VIEW_ID)
        result
    }

    private fun nodesSaying(word: String) = spoken().filter { (_, words) -> words.any { it.contains(word) } }

    @Test fun theCapsuleSaysTheStateOnce() {
        show()
        val reconnecting = statusText("reconnecting")
        val saying = nodesSaying(reconnecting)
        assertEquals("one node says \"$reconnecting\": ${spoken().map { it.second }}", 1, saying.size)
        assertEquals(listOf("Reconnecting… · Input is paused"), saying.single().second)
        assertEquals("no node says the mark's \"Connection: …\"", emptyList<Any>(), nodesSaying("Connection: "))
    }

    @Test fun theLiveRegionStaysAndSaysTheNewState() {
        show()
        val before = nodesSaying(statusText("reconnecting")).single().first
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, before.liveRegion)
        status = "error"
        compose.waitForIdle()
        val failed = statusText("error")
        val after = nodesSaying(failed)
        assertEquals("one node says \"$failed\": ${spoken().map { it.second }}", 1, after.size)
        assertEquals("the same node holds the new text", Speech.virtualId(before), Speech.virtualId(after.single().first))
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, after.single().first.liveRegion)
        assertEquals(listOf("Connection failed · Input is paused"), after.single().second)
        noNetwork = true // No new status from the core.
        compose.waitForIdle()
        assertEquals(listOf("No network · Input is paused"), nodesSaying("No network").single().second)
    }
}
