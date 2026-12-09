package io.github.yhzion.velo.ui

import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ConnectionFailure
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.publish
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class PairingRecoveryTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    @Test fun aPhoneWithoutACameraCanStillPairByAddress() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        var added: String? = null
        compose.setContent {
            VeloTheme(size = UiSize.Medium) {
                PairingScreen(add = { url -> added = url; null }, onDone = {}, onBack = {})
            }
        }
        compose.onNodeWithText("Scan QR code").performClick()
        compose.onNodeWithText(CameraUnavailableMessage).assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("https://fixture.example.ts.net")
        compose.onNodeWithText("Add", ignoreCase = false).performClick()
        assertEquals("https://fixture.example.ts.net", added)
    }

    @Test fun loggingInOpensTheScannedHostEvenWhenAnotherHostWasActive() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val uri = "https://login.tailscale.com/a/fixture"
        val remote = "https://fixture.example.ts.net"
        val other = "https://first.example.ts.net"
        var opened: String? = null
        // Deliver the two states normally received from the native Tailscale node.
        val publish = Tailnet::class.java.getDeclaredMethod("publish", TailnetState::class.java).apply { isAccessible = true }
        try {
            app.addRemote("First", other)
            val scanned = checkNotNull(RemoteAddressInput().scan(listOf(remote)).acceptedUrl)
            assertNull(app.pairRemote("", scanned))
            val target = checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
            target.onError("connect_failed", "could not reach the server", "")
            publish.invoke(Tailnet, TailnetState.NeedsLogin(uri))
            compose.setContent {
                CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) { opened = uri }
                }) {
                    VeloTheme(size = UiSize.Medium) { PairingConnection(app, target, app::finishPairing) }
                }
            }
            compose.onNodeWithText("Log in to Tailscale").performClick()
            assertEquals(uri, opened)
            assertEquals(other, app.active?.url)
            compose.runOnIdle {
                publish.invoke(Tailnet, TailnetState.Running("phone", emptyList()))
                target.publish(UiState(status = "connected"))
            }
            compose.waitForIdle()
            assertEquals(remote, app.active?.url)
            assertNull(app.pairingRemoteId)
            assertEquals(2, app.saved.size)
        } finally {
            app.destroy()
            publish.invoke(Tailnet, TailnetState.Off)
        }
    }

    @Test fun onlyAHostThatCouldNotBeReachedOffersLogin() {
        val unreachable = ConnectionFailure("connect_failed", "could not reach the server")
        val tailnet = "tailnet.example"
        assertTrue(pairingOffersLogin(unreachable, TailnetState.Off, "rex.tailnet.example", tailnet, false))
        assertTrue(pairingOffersLogin(ConnectionFailure("unreachable", "unreachable"), TailnetState.LoggedOut, "rex.tailnet.example", tailnet, false))
        assertFalse(pairingOffersLogin(ConnectionFailure("connect_failed", "refused (HTTP 403)"), TailnetState.Off, "rex.tailnet.example", tailnet, false))
        // A login server answered: an account, not a tailnet, fixes these (#641).
        assertFalse(pairingOffersLogin(ConnectionFailure("connect_failed", "the server refused the connection (HTTP 403): anonymous may not act as bob"), TailnetState.Off, "rex.tailnet.example", tailnet, false))
        assertFalse(pairingOffersLogin(ConnectionFailure("connect_failed", "the server refused the connection (HTTP 400): it needs an account in the address, one of: nobody, user"), TailnetState.Off, "rex.tailnet.example", tailnet, false))
        assertFalse(pairingOffersLogin(unreachable, TailnetState.Running("device", emptyList()), "rex.tailnet.example", tailnet, false))
        assertFalse(pairingOffersLogin(null, TailnetState.Off, "rex.tailnet.example", tailnet, false))
    }

    @Test fun aTailnetNameIsOfferedTheSignIn() {
        val unreachable = ConnectionFailure("unreachable", "unreachable")
        assertTrue(pairingOffersLogin(unreachable, TailnetState.Off, "host.tail1234.ts.net", "", false))
        assertTrue(pairingOffersLogin(unreachable, TailnetState.Off, "rex.rex.example", "rex.example", false))
        assertFalse("another VPN's name is not on the tailnet", pairingOffersLogin(unreachable, TailnetState.Off, "rex.example.com", "rex.example", false))
        assertFalse("a name that only ends like the tailnet is another one", pairingOffersLogin(unreachable, TailnetState.Off, "rex.notrex.example", "rex.example", false))
    }

    @Test fun aSharedAddressIsOfferedTheSignInOnlyOnAPhoneThatHadATailnet() {
        val unreachable = ConnectionFailure("unreachable", "unreachable")
        assertTrue(pairingOffersLogin(unreachable, TailnetState.Off, "100.101.12.7", "", true))
        assertFalse(pairingOffersLogin(unreachable, TailnetState.Off, "100.101.12.7", "", false))
        assertFalse("just outside 100.64.0.0/10", pairingOffersLogin(unreachable, TailnetState.Off, "100.128.0.1", "", true))
        assertFalse("just outside 100.64.0.0/10", pairingOffersLogin(unreachable, TailnetState.Off, "100.63.255.255", "", true))
    }

    @Test fun aHostOnAnotherVpnIsNotOfferedTheTailscaleSignIn() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        val publish = Tailnet::class.java.getDeclaredMethod("publish", TailnetState::class.java).apply { isAccessible = true }
        fun connection(url: String): HostConnection {
            assertNull(app.pairRemote("", url))
            return checkNotNull(app.savedConnection(checkNotNull(app.pairingRemoteId)))
        }
        try {
            val other = connection("https://rex.othervpn.example")
            val tailnet = connection("https://rex.tailnet.example")
            other.onError("unreachable", "unreachable", "")
            tailnet.onError("unreachable", "unreachable", "")
            publish.invoke(Tailnet, TailnetState.Off)
            app.settings.tailnetControl.sawTailnet("tailnet.example", running = false)
            val shown = mutableStateOf(other)
            compose.setContent {
                VeloTheme(size = UiSize.Medium) { PairingConnection(app, shown.value, app::finishPairing) }
            }
            compose.waitForIdle()
            compose.onNodeWithText("Log in to Tailscale").assertDoesNotExist()
            compose.runOnIdle { shown.value = tailnet }
            compose.waitForIdle()
            compose.onNodeWithText("Log in to Tailscale").assertExists()
        } finally {
            app.destroy()
            publish.invoke(Tailnet, TailnetState.Off)
        }
    }
}
