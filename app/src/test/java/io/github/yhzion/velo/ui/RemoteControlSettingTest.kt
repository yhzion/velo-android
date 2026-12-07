package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.ShadowTailnetNative
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A saved remote's "Links and questions from Rex" (#557, where #546 had one switch for every remote): off until the
 * person turns it on in the remote's details, kept on this phone by the remote's id, and this remote's core hears
 * each change (`setting{remoteControl}`). The Programs may copy switch of the same Settings card (#650) is tested
 * beside it: [programsMayCopyIsOffUntilThePersonTurnsItOnAndEveryCoreHearsIt].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class, ShadowTailnetNative::class], instrumentedPackages = [CorePackage])
class RemoteControlSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController
    private val url = "https://peer.example.ts.net"
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @After fun close() {
        if (::app.isInitialized) app.destroy()
        ConnectionEnds.forget(url)
    }

    private fun appPrefs() = context.getSharedPreferences("velo", Context.MODE_PRIVATE)

    @Test fun theSwitchIsOffUntilThePersonTurnsItOnAndThisRemotesCoreHearsIt() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        app.addRemote("example-label", url)
        val remote = app.saved.single()
        val conn = checkNotNull(app.connectionOf(remote))
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, remote) {} } }
        compose.onNodeWithTag("remote-details-open-links-label", useUnmergedTree = true).assertTextEquals(REMOTE_OPEN_LINKS)
        compose.onNodeWithTag("remote-details-open-links-caption", useUnmergedTree = true).assertTextEquals(REMOTE_OPEN_LINKS_LINE)
        compose.onNodeWithTag("remote-details-open-links-row").assertIsOff()
        // Off, the app answers a request of this remote itself even if its core let one through ([urlOpenStop]).
        assertFalse(app.store.openLinks(remote.id))
        assertFalse(conn.openLinks)
        ShadowVeloCore.commands.clear()
        conn.receiveUrlOpen(conn, UrlOpenRequest("call:1", "https://example.com/"))
        idle()
        assertTrue(ShadowVeloCore.commands.any { "\"op\":\"urlOpened\"" in it && "\"outcome\":\"off\"" in it })

        ShadowVeloCore.commands.clear()
        compose.onNodeWithTag("remote-details-open-links-row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-details-open-links-row").assertIsOn()
        assertTrue(app.store.openLinks(remote.id))
        assertTrue(conn.openLinks)
        // This remote's core heard it alone: on, it declares the action.
        assertTrue(ShadowVeloCore.commands.any { "\"key\":\"remoteControl\",\"value\":true" in it })

        // On, with the workspace on screen, the app hands a request of this remote to the workspace
        // and answers nothing itself.
        app.resumedActivities++
        val taken = mutableListOf<String>()
        app.urlOpenTaker = { _, request -> taken += request.call }
        ShadowVeloCore.commands.clear()
        conn.receiveUrlOpen(conn, UrlOpenRequest("call:2", "https://example.com/"))
        assertEquals(listOf("call:2"), taken)
        assertFalse(ShadowVeloCore.commands.any { "\"op\":\"urlOpened\"" in it })
        app.urlOpenTaker = null
        app.resumedActivities--

        // Kept on this phone by the remote's id: a restarted app reads it back.
        assertTrue(HostStore(appPrefs()).openLinks(remote.id))
        // A remote added after it is off, and hears nothing of the other's switch.
        ShadowVeloCore.commands.clear()
        app.addRemote("another-example", "http://192.0.2.42")
        idle()
        val later = app.saved.last()
        assertFalse(app.store.openLinks(later.id))
        assertFalse(checkNotNull(app.connectionOf(later)).openLinks)
        assertFalse(ShadowVeloCore.commands.any { "\"key\":\"remoteControl\",\"value\":true" in it })

        compose.runOnIdle { }
        compose.onNodeWithTag("remote-details-open-links-row").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-details-open-links-row").assertIsOff()
        assertFalse(app.store.openLinks(remote.id))
        assertFalse(conn.openLinks)
        assertTrue(ShadowVeloCore.commands.any { "\"key\":\"remoteControl\",\"value\":false" in it })
    }

    @Test fun programsMayCopyIsOffUntilThePersonTurnsItOnAndEveryCoreHearsIt() {
        val pushed = mutableListOf<Pair<String, Any>>()
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                fake = FakeSettingsHost(context)
                object : SettingsHost by fake {
                    override fun pushSetting(key: String, value: Any) { pushed += key to value }
                }
            }
            val layer = remember { OverlayLayer() }
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes))
                    }
                }
            }
        }
        compose.waitForIdle()
        assertFalse(fake.settings.programCopy)
        val copy = compose.onNodeWithTag("remotes-program-copy-row").performScrollTo()
        compose.onNodeWithTag("remotes-program-copy-label", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_COPY)
        compose.onNodeWithTag("remotes-program-copy-caption", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_COPY_LINE)
        copy.assertIsOff().performClick()
        compose.waitForIdle()
        copy.assertIsOn()
        assertTrue(fake.settings.programCopy)
        // Every core hears it: the same one setting goes out of the app's own hand.
        assertEquals(listOf<Pair<String, Any>>("programCopy" to true), pushed)
        // Kept: the next start reads it back.
        assertTrue(Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).programCopy)

        copy.performClick()
        compose.waitForIdle()
        copy.assertIsOff()
        assertFalse(fake.settings.programCopy)
        assertFalse(Settings(fake.context.getSharedPreferences("fidelity-settings", android.content.Context.MODE_PRIVATE)).programCopy)
        assertEquals(listOf<Pair<String, Any>>("programCopy" to true, "programCopy" to false), pushed)
    }
}
