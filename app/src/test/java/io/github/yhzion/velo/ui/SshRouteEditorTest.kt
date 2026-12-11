package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.core.PROXY_HOST_ERROR
import io.github.yhzion.velo.core.PROXY_USERNAME_ERROR
import io.github.yhzion.velo.core.ProxyScheme
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshProxy
import io.github.yhzion.velo.core.SshRoute
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.route
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val lab = "ssh://me@lab.example"
private const val edge = "ssh://ops@edge.example"

/**
 * The Advanced rows of an ssh login (#886): in "Add Remote…" they are there only for an address the core takes as an ssh login and
 * only what is on screen is judged, and what they hold is saved with the remote, never with the proxy's password; in an ssh remote's
 * details they are open on what is kept and keep each change at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class SshRouteEditorTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController

    private val prefs = FakePrefs()
    private val store = HostStore(prefs)
    private val bastion = store.saveRemote("bastion", edge)!!
    private val studio = store.saveRemote("studio", "https://studio.example")!!
    /** Each confirm of "Add Remote…": its label, its URL and what the Advanced rows held. */
    private val confirmed = mutableListOf<Triple<String, String, SshRouteDraft>>()
    private var dismissed = 0

    @After fun stop() {
        if (::app.isInitialized) app.destroy()
    }

    /** "Add Remote…" as Settings opens it, confirming into [store] as the app does: the remote saved, then its route. */
    private fun open(address: String = "") {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                AddRemoteDialog(add = { label, url, route ->
                    confirmed += Triple(label, url, route)
                    val remote = store.saveRemote(label, url)
                    if (remote == null) remoteWithUrl(store.remotes(), url)?.label else { store.saveSshRoute(url, route); null }
                }, onDismiss = { dismissed++ }, address = address, saved = listOf(bastion, studio))
            }
        }
    }

    private fun startApp() {
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
    }

    private fun showDetailsOf(remote: Remote) {
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, remote) {} } }
    }

    /** Every value of each preferences file the app opens by name (`AppController.PREFS`, `SshSecrets.PREFS`, `rex_servers`, `app_updates`), as one text. */
    private fun phoneText() = listOf("velo", SshSecrets.PREFS, "rex_servers", "app_updates").flatMap { name ->
        context.getSharedPreferences(name, Application.MODE_PRIVATE).all.entries.map { (k, v) -> "$name:$k=$v" }
    }.joinToString("\n")

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasContentDescription(label))
    private fun click(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
    private fun confirm() = compose.onNodeWithTag("add-remote-confirm")
    private fun addHop(hop: String) {
        field("Jump host").performTextInput(hop)
        click("add-remote-jump-add")
    }
    private fun isAHeading(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    private fun addOpen() {
        open(lab)
        click("add-remote-advanced-row")
    }

    @Test fun advancedIsShownOnlyForAnAddressTheCoreTakesAsAnSshLogin() {
        open("https://studio.example")
        compose.onNodeWithTag("add-remote-advanced-row").assertDoesNotExist()
        confirm().assertIsEnabled()
        field("Address").performTextReplacement(lab)
        compose.onNodeWithTag("add-remote-advanced-row").assertExists()
        // An ssh address without a user is not taken, so it has no Advanced rows either, as no other address has.
        for (address in listOf("ssh://lab.example", "ssh://", "ftp://lab.example", "")) {
            field("Address").performTextReplacement(address)
            compose.onNodeWithTag("add-remote-advanced-row").assertDoesNotExist()
        }
        assertEquals(0, confirmed.size)
    }

    @Test fun aTypedHopIsAddedInItsOrderAndSavedWithTheRemote() {
        addOpen()
        // An `ssh://` typed before a hop, as one pastes an address, is left out: it is the same login.
        addHop(" ssh://me@gate ")
        addHop("me@hop:2222")
        compose.onNodeWithText("me@gate", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("me@hop:2222", useUnmergedTree = true).assertExists()
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf(Triple("", lab, SshRouteDraft(jumps = listOf("me@gate", "me@hop:2222")))), confirmed)
        assertEquals(SshRoute(listOf("me@gate", "me@hop:2222")), HostStore(prefs).sshRoute(lab))
        assertEquals(1, dismissed)
    }

    @Test fun aRemovedHopIsNotSaved() {
        addOpen()
        addHop("me@gate")
        addHop("me@hop")
        compose.onNodeWithContentDescription("Remove me@gate").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remove me@gate").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove me@hop").assertExists()
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf("me@hop"), confirmed.single().third.jumps)
        assertEquals(SshRoute(listOf("me@hop")), HostStore(prefs).sshRoute(lab))
    }

    @Test fun aRefusedHopShowsItsErrorAndKeepsAddDisabled() {
        addOpen()
        field("Jump host").performTextInput("me:pw@gate")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("Remove the password from the jump host.")
        compose.onNodeWithTag("add-remote-jump-add").assertIsNotEnabled()
        confirm().assertIsNotEnabled()
        field("Jump host").performTextReplacement("-oProxyCommand=x@gate")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("Check the format of the jump host: user@host, or user@host:2222 with its port.")
        compose.onNodeWithTag("add-remote-jump-add").assertIsNotEnabled()
        confirm().assertIsNotEnabled()
        // A hop that is a login is taken again, and Add with it.
        field("Jump host").performTextReplacement("me@gate")
        compose.onNodeWithTag("add-remote-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-jump-add").assertIsEnabled()
        confirm().assertIsEnabled().performClick()
        // A hop typed and not added is added by the confirm, so it loses nothing that was typed.
        assertEquals(SshRouteDraft(jumps = listOf("me@gate")), confirmed.single().third)
    }

    @Test fun aHopTypedWithoutAUserIsAskedForAsUserAtHostNotToldAUsernameIsMissing() {
        addOpen()
        // While the user is being typed, the sentence shows the form the field asks for, and no login nobody typed.
        field("Jump host").performTextInput("al")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("Enter the jump host as user@host.")
        compose.onNodeWithTag("add-remote-jump-add").assertIsNotEnabled()
        confirm().assertIsNotEnabled()
        field("Jump host").performTextInput("ice@gate")
        compose.onNodeWithTag("add-remote-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-jump-add").assertIsEnabled()
        confirm().assertIsEnabled()
    }

    @Test fun aSavedSshRemoteIsPickedAsAJumpHostByItsLoginAndAMovedHopKeepsItsNewPlace() {
        addOpen()
        compose.onNodeWithText(JUMP_PICKS_TITLE, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("bastion", useUnmergedTree = true).assertExists()
        // Only an ssh remote is offered: not the https one.
        compose.onNodeWithTag("add-remote-jump-pick-1", useUnmergedTree = true).assertDoesNotExist()
        click("add-remote-jump-pick-0")
        compose.onNodeWithText("ops@edge.example", useUnmergedTree = true).assertExists()
        // Not one a hop names already.
        compose.onNodeWithTag("add-remote-jump-pick-0", useUnmergedTree = true).assertDoesNotExist()
        addHop("me@gate")
        compose.onNodeWithContentDescription("Move me@gate Up").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move me@gate Up").assertIsNotEnabled()
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf("me@gate", edge), confirmed.single().third.jumps)
        assertEquals(SshRoute(listOf("me@gate", edge)), HostStore(prefs).sshRoute(lab))
    }

    @Test fun pickingASavedRemoteKeepsAHopBeingTypedToBeAddedAfterIt() {
        addOpen()
        field("Jump host").performTextInput("me@gate")
        click("add-remote-jump-pick-0")
        // The hop being typed is still in its field: the confirm adds it after the one picked.
        field("Jump host").assertTextEquals("me@gate")
        compose.onNodeWithText("bastion", useUnmergedTree = true).assertExists()
        confirm().assertIsEnabled().performClick()
        assertEquals(listOf(edge, "me@gate"), confirmed.single().third.jumps)
        assertEquals(SshRoute(listOf(edge, "me@gate")), HostStore(prefs).sshRoute(lab))
    }

    @Test fun aProxyIsSavedWithoutItsPasswordWhichNeverReachesThePreferences() {
        addOpen()
        compose.onNodeWithTag("add-remote-proxy-host-field").assertDoesNotExist()
        click("add-remote-proxy-socks5")
        // Blank, its fields show no error, as a blank address does, and say under the host what they wait for; the proxy still keeps Add disabled.
        compose.onNodeWithTag("add-remote-proxy-host-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-proxy-host-help").assertTextEquals("Enter the proxy's host and port.")
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        confirm().assertIsNotEnabled()
        field("Proxy host").performTextInput("proxy.example")
        compose.onNodeWithTag("add-remote-proxy-port-error").assertTextEquals("Enter the proxy's port.")
        compose.onNodeWithTag("add-remote-proxy-host-help").assertDoesNotExist()
        field("Proxy port").performTextInput("1080")
        compose.onNodeWithTag("add-remote-proxy-port-error").assertDoesNotExist()
        field("Proxy username").performTextInput("alice")
        confirm().assertIsEnabled()
        field("Proxy password").performTextInput("hunter2")
        compose.onNodeWithText("Velo does not use this password and never keeps it on this phone; it asks when a proxy requires sign-in.", useUnmergedTree = true).assertExists()
        field("Proxy password").assertTextEquals("•••••••")
        confirm().assertIsEnabled().performClick()
        // First what no store may hold, then the rest: the password is in no preference, and the address carries none.
        assertFalse(prefs.all.entries.joinToString("\n") { (k, v) -> "$k=$v" }.contains("hunter2"))
        assertEquals(lab, confirmed.single().second)
        assertEquals(
            SshRouteDraft(scheme = ProxyScheme.Socks5, host = "proxy.example", port = "1080", username = "alice", password = "hunter2"),
            confirmed.single().third,
        )
        assertEquals(SshRoute(proxy = SshProxy(ProxyScheme.Socks5, "proxy.example", 1080, "alice")), HostStore(prefs).sshRoute(lab))
    }

    @Test fun aProxyFieldsProblemSitsUnderItsOwnFieldAndAnIpv6HostIsTakenWithoutBrackets() {
        addOpen()
        click("add-remote-proxy-http")
        field("Proxy port").performTextInput("99999")
        compose.onNodeWithTag("add-remote-proxy-host-error").assertTextEquals("Enter the proxy's host.")
        compose.onNodeWithTag("add-remote-proxy-port-error").assertTextEquals("Check the proxy's port: a number from 1 to 65535.")
        field("Proxy host").performTextInput("-proxy")
        compose.onNodeWithTag("add-remote-proxy-host-error").assertTextEquals("Check the proxy host: a name or an IP address, such as proxy.example or 2001:db8::1.")
        field("Proxy port").performTextReplacement("1080")
        compose.onNodeWithTag("add-remote-proxy-port-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-proxy-host-error").assertExists()
        field("Proxy host").performTextReplacement("::1")
        compose.onNodeWithTag("add-remote-proxy-host-error").assertDoesNotExist()
        confirm().assertIsEnabled()
        // A host with one colon is an address with its port, which is no host: refused, where an IPv6 one is taken.
        for (host in listOf("10.0.0.1:3128", "cafe:8080")) {
            field("Proxy host").performTextReplacement(host)
            compose.onNodeWithTag("add-remote-proxy-host-error").assertTextEquals(PROXY_HOST_ERROR)
            confirm().assertIsNotEnabled()
        }
        field("Proxy host").performTextReplacement("::1")
        compose.onNodeWithTag("add-remote-proxy-host-error").assertDoesNotExist()
        confirm().assertIsEnabled()
        field("Proxy username").performTextInput("-alice")
        confirm().assertIsNotEnabled()
        compose.onNodeWithTag("add-remote-proxy-username-error").assertTextEquals(PROXY_USERNAME_ERROR)
        field("Proxy username").performTextReplacement("alice")
        compose.onNodeWithTag("add-remote-proxy-username-error").assertDoesNotExist()
        confirm().assertIsEnabled().performClick()
        assertEquals(SshProxy(ProxyScheme.Http, "::1", 1080, "alice"), HostStore(prefs).sshRoute(lab)!!.proxy)
    }

    @Test fun aHopThatIsAlreadyThereOrTheAddressItselfIsNotAdded() {
        addOpen()
        addHop("me@gate")
        // However it is spelled.
        field("Jump host").performTextInput("me@Gate:22")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("me@gate is already a jump host.")
        compose.onNodeWithTag("add-remote-jump-add").assertIsNotEnabled()
        confirm().assertIsNotEnabled()
        field("Jump host").performTextReplacement("me@lab.example")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("me@lab.example is this remote's own address, so it cannot be its own jump host.")
        compose.onNodeWithTag("add-remote-jump-add").assertIsNotEnabled()
        confirm().assertIsNotEnabled()
        field("Jump host").performTextReplacement("me@hop")
        compose.onNodeWithTag("add-remote-jump-host-error").assertDoesNotExist()
        confirm().assertIsEnabled()
        // A hop added first, then the address changed to its login: the hop added says so on its row, and the Advanced row says so too.
        field("Address").performTextReplacement("ssh://me@Gate:22")
        compose.onNodeWithTag("add-remote-jump-0-problem", useUnmergedTree = true).assertTextEquals("me@gate is this remote's own address, so it cannot be its own jump host.")
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        confirm().assertIsNotEnabled()
        // The hop being typed is sound: its field says nothing, and it can still be added.
        compose.onNodeWithTag("add-remote-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-jump-add").assertIsEnabled()
        field("Address").performTextReplacement(lab)
        compose.onNodeWithTag("add-remote-jump-0-problem", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertDoesNotExist()
        confirm().assertIsEnabled()
    }

    @Test fun anErrorInTheRowsKeepsAddDisabledForItsSshAddressAndForNoOther() {
        addOpen()
        click("add-remote-proxy-socks5")
        field("Proxy host").performTextInput("-proxy")
        compose.onNodeWithTag("add-remote-proxy-host-error").assertExists()
        confirm().assertIsNotEnabled()
        // Another address has no rows, so nothing of them is judged for it: Add goes on, and nothing of them is kept for it.
        field("Address").performTextReplacement("https://other.example")
        compose.onNodeWithTag("add-remote-advanced-row").assertDoesNotExist()
        confirm().assertIsEnabled().performClick()
        assertEquals("https://other.example", confirmed.single().second)
        assertEquals("-proxy", confirmed.single().third.host)
        assertNull(store.sshRoute("https://other.example"))
        assertEquals(1, dismissed)
    }

    @Test fun anAdvancedRowSaysThatSomethingNeedsAttentionWhileItsRowsCannotBeConfirmed() {
        addOpen()
        field("Jump host").performTextInput("me:pw@gate")
        compose.onNodeWithTag("add-remote-jump-host-error").assertExists()
        // Open, the reason is under the row, where the keyboard may hide it: the row says so as well.
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        confirm().assertIsNotEnabled()
        click("add-remote-advanced-row")
        compose.onNodeWithTag("add-remote-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        confirm().assertIsNotEnabled()
        click("add-remote-advanced-row")
        compose.onNodeWithTag("add-remote-jump-host-error").assertTextEquals("Remove the password from the jump host.")
        field("Jump host").performTextReplacement("me@gate")
        // Sound again: the row says nothing more, open or closed.
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertDoesNotExist()
        click("add-remote-advanced-row")
        compose.onNodeWithTag("add-remote-advanced-value", useUnmergedTree = true).assertDoesNotExist()
        confirm().assertIsEnabled()
    }

    @Test fun anAddressAlreadySavedSaysThatNothingOfTheRowsIsKept() {
        open(edge)
        compose.onNodeWithTag("add-remote-route-not-saved").assertDoesNotExist()
        click("add-remote-advanced-row")
        addHop("me@gate")
        compose.onNodeWithTag("add-remote-route-not-saved").assertDoesNotExist()
        confirm().assertIsEnabled().performClick()
        compose.onNodeWithTag("add-remote-address-error").assertTextEquals("Already added as bastion")
        compose.onNodeWithTag("add-remote-route-not-saved").assertTextEquals(notSavedNote("bastion"))
        assertEquals(0, dismissed)
        assertNull(store.sshRoute(edge))
    }

    @Test fun theRowsSayHowProxyAndJumpHostsConnectAndTheirCaptionsAreHeadings() {
        addOpen()
        compose.onNodeWithText("Velo connects through the proxy first, then the jump hosts.", substring = true, useUnmergedTree = true).assertExists()
        isAHeading("add-remote-jump-picks-title")
        compose.onNodeWithText(JUMP_PICKS_TITLE, useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        isAHeading("add-remote-proxy-title")
        compose.onNodeWithText("Proxy", useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test fun theProxyChoiceIsNamedForAScreenReader() {
        addOpen()
        compose.onNodeWithTag("add-remote-proxy", useUnmergedTree = true).assertContentDescriptionEquals("Proxy")
    }

    @Test fun aRemoteIsSavedWithItsRouteOnlyOnceItselfIsSaved() {
        startApp()
        val draft = SshRouteDraft(jumps = listOf("me@gate"))
        assertNull(app.pairRemote("lab", lab, draft))
        assertEquals(draft.route(), app.store.sshRoute(lab))
        // An address a saved remote already has: nothing changes, the route included.
        assertEquals("lab", app.pairRemote("again", " SSH://me@LAB.example:22 ", SshRouteDraft(jumps = listOf("me@hop"))))
        assertEquals(draft.route(), app.store.sshRoute(lab))
        // An address that is no ssh login keeps no route.
        assertNull(app.addRemote("web", "https://web.example", SshRouteDraft(jumps = listOf("me@gate"))))
        assertNull(app.store.sshRoute("https://web.example"))
        assertFalse(phoneText().contains("sshRoute:https"))
    }

    @Test fun anEmptyRouteSavesNothingAndAddingRemotesLeavesThePoolsOwnFileAsTheAppLeftIt() {
        // Only the app's side runs here: the pool that owns the file is native, and does not run in this test.
        val dir = File(context.filesDir, "ssh").apply { mkdirs() }
        val file = File(dir, ENDPOINTS_FILE).apply { writeText("""{"version":1,"ssh_sockets":{"$lab":"/run/user/1000/rex.sock"}}""") }
        val endpoints = file.readBytes()
        startApp()
        // No jump host and no proxy is the login by its own address: there is nothing to keep.
        assertNull(app.pairRemote("lab", lab, SshRouteDraft()))
        assertNull(app.store.sshRoute(lab))
        assertFalse(phoneText().contains("sshRoute:"))
        assertNull(app.pairRemote("gate", "ssh://me@gate", SshRouteDraft(jumps = listOf("me@hop"))))
        assertEquals(SshRoute(jumps = listOf("me@hop")), app.store.sshRoute("ssh://me@gate"))
        assertTrue(endpoints.contentEquals(file.readBytes()))
    }

    @Test fun aRemovedRemotesRouteGoesWithItAndSavingTheLoginAgainFindsNothingStale() {
        startApp()
        assertNull(app.pairRemote("lab", lab, SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Http, host = "proxy.example", port = "3128", username = "alice")))
        assertEquals(SshRoute(listOf("me@gate"), SshProxy(ProxyScheme.Http, "proxy.example", 3128, "alice")), app.store.sshRoute(lab))

        app.removeRemote(app.saved.single().id)
        // Nothing of it stays on the phone after "It is removed from this phone only."
        assertNull(app.store.sshRoute(lab))
        assertFalse(phoneText().contains("sshRoute:"))

        // Saved again by an Add Remote… that touched no row: there is nothing stale to find or to clear.
        assertNull(app.pairRemote("lab", lab))
        assertNull(app.store.sshRoute(lab))
        showDetailsOf(app.saved.single())
        compose.onNodeWithTag("remote-details-advanced-row").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
    }

    @Test fun theDetailsOfAnSshRemoteOpenOnWhatIsKeptAndKeepEachChangeAtOnce() {
        startApp()
        val kept = SshRouteDraft(jumps = listOf("me@gate"), scheme = ProxyScheme.Socks5, host = "proxy.example", port = "1080", username = "alice")
        assertNull(app.pairRemote("lab", lab, kept))
        assertEquals(kept.route(), app.store.sshRoute(lab))
        showDetailsOf(app.saved.single())
        compose.onNodeWithTag("remote-details-advanced-row").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithText("me@gate", useUnmergedTree = true).assertExists()
        // The remote itself is not offered as its own jump host.
        compose.onNodeWithTag("remote-details-jump-pick-0", useUnmergedTree = true).assertDoesNotExist()

        compose.onNodeWithContentDescription("Remove me@gate").performScrollTo().performClick()
        assertEquals(SshRoute(proxy = kept.route()!!.proxy), app.store.sshRoute(lab))
        // A hop is kept by Add jump host, not while it is typed.
        field("Jump host").performTextInput("me@new")
        assertEquals(emptyList<String>(), app.store.sshRoute(lab)!!.jumps)
        click("remote-details-jump-add")
        assertEquals(SshRoute(listOf("me@new"), kept.route()!!.proxy), app.store.sshRoute(lab))
        field("Proxy host").performTextReplacement("proxy2.example")
        assertEquals(SshProxy(ProxyScheme.Socks5, "proxy2.example", 1080, "alice"), app.store.sshRoute(lab)!!.proxy)

        // A change that cannot be kept shows what is wrong with it, and leaves what was kept. A hop being typed that is refused
        // holds back nothing else.
        field("Jump host").performTextInput("-oProxyCommand=x@edge")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("Check the format of the jump host: user@host, or user@host:2222 with its port.")
        assertEquals(SshRoute(listOf("me@new"), SshProxy(ProxyScheme.Socks5, "proxy2.example", 1080, "alice")), app.store.sshRoute(lab))
        field("Proxy port").performTextReplacement("")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertTextEquals("Enter the proxy's port.")
        assertEquals(SshProxy(ProxyScheme.Socks5, "proxy2.example", 1080, "alice"), app.store.sshRoute(lab)!!.proxy)
        assertEquals(listOf("me@new"), app.store.sshRoute(lab)!!.jumps)
        // The row says that something needs attention while the port is blank, closed or open.
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertExists()
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        // The port again, so that the proxy can be kept once more: the row still waits on the hop being typed, which is refused.
        field("Proxy port").performTextInput("1080")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        // With the hop being typed sound again, nothing is wrong, and the row says nothing.
        field("Jump host").performTextReplacement("me@later")
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertDoesNotExist()

        // The password typed here does reach the store's save, as the host is changed after it, and is kept nowhere. First what no
        // store may hold, in each of the app's preferences files, so that a store which kept it fails that assertion and no other.
        field("Proxy password").performTextInput("s3cret-again")
        field("Proxy host").performTextReplacement("proxy3.example")
        assertFalse(phoneText().contains("s3cret-again"))
        assertEquals(SshProxy(ProxyScheme.Socks5, "proxy3.example", 1080, "alice"), app.store.sshRoute(lab)!!.proxy)
    }

    @Test fun aJumpHostWhoseRemoteWasRemovedSaysSoAndTheChainKeepsItsLogin() {
        startApp()
        assertNull(app.pairRemote("edge", edge))
        assertNull(app.pairRemote("lab", lab, SshRouteDraft(jumps = listOf("me@gate"))))
        showDetailsOf(app.saved.last())
        // The other saved ssh remote is offered, and picking it keeps its login as that remote's URL spells it.
        click("remote-details-jump-pick-0")
        assertEquals(SshRoute(jumps = listOf("me@gate", edge)), app.store.sshRoute(lab))
        compose.onNodeWithText("edge", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(JUMP_REMOVED_NOTE, useUnmergedTree = true).assertDoesNotExist()

        app.removeRemote(app.saved.first().id)
        compose.waitForIdle()
        // The hop still names the login, so the chain keeps it; its row says the remote is gone.
        assertEquals(SshRoute(jumps = listOf("me@gate", edge)), app.store.sshRoute(lab))
        compose.onNodeWithText("ops@edge.example", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(JUMP_REMOVED_NOTE, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("edge", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("remote-details-jump-pick-0", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun theDetailsRefuseAHopThatIsAlreadyThereOrTheRemoteItself() {
        startApp()
        assertNull(app.pairRemote("edge", edge))
        assertNull(app.pairRemote("lab", lab, SshRouteDraft(jumps = listOf("me@gate"))))
        showDetailsOf(app.saved.last())
        field("Jump host").performTextInput("me@GATE")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("me@gate is already a jump host.")
        field("Jump host").performTextReplacement("me@lab.example")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("me@lab.example is this remote's own address, so it cannot be its own jump host.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        assertEquals(SshRoute(jumps = listOf("me@gate")), app.store.sshRoute(lab))
    }

    @Test fun theDetailsOpenCollapsedWhileNothingIsKeptAndHaveNoAdvancedRowForAnotherRemote() {
        startApp()
        assertNull(app.pairRemote("lab", lab))
        assertNull(app.pairRemote("web", "https://web.example"))
        val panelFor = mutableStateOf(app.saved.first())
        compose.setContent { VeloTheme(UiSize.Medium) { RemoteDetailsPanel(app, panelFor.value) {} } }
        compose.onNodeWithTag("remote-details-advanced-row").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithTag("remote-details-jump-host-field").assertDoesNotExist()
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-jump-host-field").assertExists()
        compose.onNodeWithTag("remote-details-advanced-row").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithTag("remote-details-jump-0").assertDoesNotExist()

        panelFor.value = app.saved.last()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-details-advanced-row").assertDoesNotExist()
    }
}
