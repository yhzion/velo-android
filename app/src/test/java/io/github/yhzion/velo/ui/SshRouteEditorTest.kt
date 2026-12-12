package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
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
import org.junit.Assert.assertNotEquals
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
 * The Advanced rows of an ssh login (#886) live in an ssh remote's details, open on what is kept, and keep each change at once:
 * "Add Remote…" has none of them (D4) and sends no route. The proxy has no password field: a note says that Velo asks when the
 * proxy requires sign-in (#922).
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
    /** Each confirm of "Add Remote…": its label, its URL and the route it sent. */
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

    /** The colours the details are drawn with, read from the surface of the popover they are drawn on: the grey of a neutral value, the warning colour and the red of a refusal. */
    private var secondary = Color.Unspecified
    private var warning = Color.Unspecified
    private var danger = Color.Unspecified

    private fun showDetailsOf(remote: Remote) {
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                secondary = VeloTheme.colors.overlay.secondary
                warning = VeloTheme.colors.overlay.warning
                danger = VeloTheme.colors.overlay.dangerText
                RemoteDetailsPanel(app, remote) {}
            }
        }
    }

    /** The details of the saved ssh remote [lab], beside the saved ssh remote [edge] and an https one, with the Advanced rows [expand]ed. */
    private fun labDetails(expand: Boolean = true) {
        startApp()
        assertNull(app.pairRemote("bastion", edge))
        assertNull(app.pairRemote("studio", "https://studio.example"))
        assertNull(app.pairRemote("lab", lab))
        showDetailsOf(app.saved.last())
        if (expand) click("remote-details-advanced-row")
    }

    /** What the phone keeps for [lab]'s route now. */
    private fun kept() = app.store.sshRoute(lab)

    /** Every value of each preferences file the app opens by name (`AppController.PREFS`, `SshSecrets.PREFS`, `rex_servers`, `app_updates`), as one text. */
    private fun phoneText() = listOf("velo", SshSecrets.PREFS, "rex_servers", "app_updates").flatMap { name ->
        context.getSharedPreferences(name, Application.MODE_PRIVATE).all.entries.map { (k, v) -> "$name:$k=$v" }
    }.joinToString("\n")

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasContentDescription(label))
    private fun click(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performClick()
    private fun addHop(hop: String) {
        field("Jump host").performTextInput(hop)
        click("remote-details-jump-add")
    }
    private fun isAHeading(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

    /** The colour the text [tag] is drawn in. */
    private fun colorOf(tag: String): Color {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single().layoutInput.style.color
    }

    @Test fun addRemoteHasNoAdvancedRowsForAnyAddressAndSendsNoRoute() {
        open(lab)
        compose.onNodeWithTag("add-remote-advanced-row").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-jump-host-field").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-confirm").assertIsEnabled().performClick()
        assertEquals(listOf(Triple("", lab, SshRouteDraft())), confirmed)
        assertNull(HostStore(prefs).sshRoute(lab))
        assertEquals(1, dismissed)
    }

    @Test fun aTypedHopIsAddedInItsOrderAndKeptAtOnce() {
        labDetails()
        // An `ssh://` typed before a hop, as one pastes an address, is left out: it is the same login.
        addHop(" ssh://me@gate ")
        addHop("me@hop:2222")
        compose.onNodeWithText("me@gate", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("me@hop:2222", useUnmergedTree = true).assertExists()
        assertEquals(SshRoute(listOf("me@gate", "me@hop:2222")), kept())
    }

    @Test fun aRemovedHopIsNotKept() {
        labDetails()
        addHop("me@gate")
        addHop("me@hop")
        compose.onNodeWithContentDescription("Remove me@gate").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Remove me@gate").assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove me@hop").assertExists()
        assertEquals(SshRoute(listOf("me@hop")), kept())
    }

    @Test fun aRefusedHopShowsItsErrorAndIsNotAdded() {
        labDetails()
        field("Jump host").performTextInput("me:pw@gate")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("Remove the password from the jump host.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        field("Jump host").performTextReplacement("-oProxyCommand=x@gate")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("Check the format of the jump host: user@host, or user@host:2222 with its port.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        assertNull(kept())
        // A hop that is a login is taken again, and added.
        field("Jump host").performTextReplacement("me@gate")
        compose.onNodeWithTag("remote-details-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-jump-add").assertIsEnabled()
        click("remote-details-jump-add")
        assertEquals(SshRoute(listOf("me@gate")), kept())
    }

    @Test fun aHopTypedWithoutAUserIsAskedForAsUserAtHostNotToldAUsernameIsMissing() {
        labDetails()
        // While the user is being typed, the sentence shows the form the field asks for, and no login nobody typed.
        field("Jump host").performTextInput("al")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("Enter the jump host as user@host.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        field("Jump host").performTextInput("ice@gate")
        compose.onNodeWithTag("remote-details-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-jump-add").assertIsEnabled()
    }

    @Test fun aSavedSshRemoteIsPickedAsAJumpHostByItsLoginAndAMovedHopKeepsItsNewPlace() {
        labDetails()
        compose.onNodeWithText(JUMP_PICKS_TITLE, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("bastion", useUnmergedTree = true).assertExists()
        // Only an ssh remote other than this one is offered: not the https one, not lab itself.
        compose.onNodeWithTag("remote-details-jump-pick-1", useUnmergedTree = true).assertDoesNotExist()
        click("remote-details-jump-pick-0")
        compose.onNodeWithText("ops@edge.example", useUnmergedTree = true).assertExists()
        // Not one a hop names already.
        compose.onNodeWithTag("remote-details-jump-pick-0", useUnmergedTree = true).assertDoesNotExist()
        addHop("me@gate")
        compose.onNodeWithContentDescription("Move me@gate Up").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Move me@gate Up").assertIsNotEnabled()
        assertEquals(SshRoute(listOf("me@gate", edge)), kept())
    }

    @Test fun pickingASavedRemoteKeepsAHopBeingTypedToBeAddedAfterIt() {
        labDetails()
        field("Jump host").performTextInput("me@gate")
        click("remote-details-jump-pick-0")
        // The hop being typed is still in its field, and is kept once it is added: after the one picked.
        field("Jump host").assertTextEquals("me@gate")
        assertEquals(SshRoute(listOf(edge)), kept())
        click("remote-details-jump-add")
        assertEquals(SshRoute(listOf(edge, "me@gate")), kept())
    }

    @Test fun aProxyHasNoPasswordFieldAndSaysThatVeloAsksWhenItRequiresSignIn() {
        labDetails()
        compose.onNodeWithTag("remote-details-proxy-host-field").assertDoesNotExist()
        click("remote-details-proxy-socks5")
        // Blank, its fields show no error, as a blank address does, and say under the host what they wait for.
        compose.onNodeWithTag("remote-details-proxy-host-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-proxy-host-help").assertTextEquals("Enter the proxy's host and port.")
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        assertNull(kept())
        field("Proxy host").performTextInput("proxy.example")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertTextEquals("Enter the proxy's port.")
        compose.onNodeWithTag("remote-details-proxy-host-help").assertDoesNotExist()
        field("Proxy port").performTextInput("1080")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertDoesNotExist()
        field("Proxy username").performTextInput("alice")
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertDoesNotExist()
        // No field for a password, only the note; nothing of the kind reaches the preferences.
        field("Proxy password").assertDoesNotExist()
        compose.onNodeWithText(PROXY_SIGNIN_NOTE, useUnmergedTree = true).assertExists()
        assertEquals("If the proxy asks for a password, Velo asks you then and never keeps it on this phone.", PROXY_SIGNIN_NOTE)
        assertEquals(SshRoute(proxy = SshProxy(ProxyScheme.Socks5, "proxy.example", 1080, "alice")), kept())
        assertFalse(phoneText().contains("password"))
    }

    @Test fun needsAttentionIsInTheRedWhileAFieldIsRefusedAndTheWarningColourWhileItOnlyWaits() {
        labDetails()
        click("remote-details-proxy-socks5")
        // Only blank: nothing is refused, the rows wait for the host and port.
        val waiting = colorOf("remote-details-advanced-value")
        field("Proxy host").performTextInput("-proxy")
        compose.onNodeWithTag("remote-details-proxy-host-error").assertExists()
        val refused = colorOf("remote-details-advanced-value")
        // Each is its own colour: swapping the two, or drawing either in the neutral grey, fails.
        assertEquals(warning, waiting)
        assertEquals(danger, refused)
        assertNotEquals(warning, danger)
        assertNotEquals(secondary, warning)
        assertNotEquals(secondary, danger)
    }

    @Test fun aProxyFieldsProblemSitsUnderItsOwnFieldAndAnIpv6HostIsTakenWithoutBrackets() {
        labDetails()
        click("remote-details-proxy-http")
        field("Proxy port").performTextInput("99999")
        compose.onNodeWithTag("remote-details-proxy-host-error").assertTextEquals("Enter the proxy's host.")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertTextEquals("Check the proxy's port: a number from 1 to 65535.")
        field("Proxy host").performTextInput("-proxy")
        compose.onNodeWithTag("remote-details-proxy-host-error").assertTextEquals("Check the proxy host: a name or an IP address, such as proxy.example or 2001:db8::1.")
        field("Proxy port").performTextReplacement("1080")
        compose.onNodeWithTag("remote-details-proxy-port-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-proxy-host-error").assertExists()
        assertNull(kept())
        field("Proxy host").performTextReplacement("::1")
        compose.onNodeWithTag("remote-details-proxy-host-error").assertDoesNotExist()
        assertEquals(SshProxy(ProxyScheme.Http, "::1", 1080, ""), kept()!!.proxy)
        // A host with one colon is an address with its port, which is no host: refused, where an IPv6 one is taken.
        for (host in listOf("10.0.0.1:3128", "cafe:8080")) {
            field("Proxy host").performTextReplacement(host)
            compose.onNodeWithTag("remote-details-proxy-host-error").assertTextEquals(PROXY_HOST_ERROR)
            // What was kept before stays.
            assertEquals(SshProxy(ProxyScheme.Http, "::1", 1080, ""), kept()!!.proxy)
        }
        field("Proxy host").performTextReplacement("::1")
        compose.onNodeWithTag("remote-details-proxy-host-error").assertDoesNotExist()
        field("Proxy username").performTextInput("-alice")
        compose.onNodeWithTag("remote-details-proxy-username-error").assertTextEquals(PROXY_USERNAME_ERROR)
        assertEquals("", kept()!!.proxy!!.username)
        field("Proxy username").performTextReplacement("alice")
        compose.onNodeWithTag("remote-details-proxy-username-error").assertDoesNotExist()
        assertEquals(SshProxy(ProxyScheme.Http, "::1", 1080, "alice"), kept()!!.proxy)
    }

    @Test fun aHopThatIsAlreadyThereOrTheRemoteItselfIsNotAdded() {
        labDetails()
        addHop("me@gate")
        // However it is spelled.
        field("Jump host").performTextInput("me@Gate:22")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("me@gate is already a jump host.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        field("Jump host").performTextReplacement("me@lab.example")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("me@lab.example is this remote's own address, so it cannot be its own jump host.")
        compose.onNodeWithTag("remote-details-jump-add").assertIsNotEnabled()
        field("Jump host").performTextReplacement("me@hop")
        compose.onNodeWithTag("remote-details-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-jump-add").assertIsEnabled()
        assertEquals(SshRoute(listOf("me@gate")), kept())
    }

    @Test fun anAdvancedRowSaysThatSomethingNeedsAttentionWhileAHopBeingTypedIsRefused() {
        labDetails()
        field("Jump host").performTextInput("me:pw@gate")
        compose.onNodeWithTag("remote-details-jump-host-error").assertExists()
        // Open, the reason is under the row, where the keyboard may hide it: the row says so as well.
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-jump-host-error").assertDoesNotExist()
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertTextEquals(NEEDS_ATTENTION)
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-jump-host-error").assertTextEquals("Remove the password from the jump host.")
        field("Jump host").performTextReplacement("me@gate")
        // Sound again: the row says nothing more, open or closed.
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertDoesNotExist()
        click("remote-details-advanced-row")
        compose.onNodeWithTag("remote-details-advanced-value", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun anAddressAlreadySavedIsSaidAtOnceAndAddStaysOffForIt() {
        open(edge)
        compose.onNodeWithTag("add-remote-address-error").assertTextEquals("Already added as bastion")
        compose.onNodeWithTag("add-remote-confirm").assertIsNotEnabled()
        // Spelled another way, it is the same address.
        field("Address").performTextReplacement(" SSH://ops@EDGE.example:22 ")
        compose.onNodeWithTag("add-remote-address-error").assertTextEquals("Already added as bastion")
        field("Address").performTextReplacement(lab)
        compose.onNodeWithTag("add-remote-address-error").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-confirm").assertIsEnabled()
        assertEquals(0, confirmed.size)
    }

    @Test fun theRowsSayHowProxyAndJumpHostsConnectAndTheirCaptionsAreHeadings() {
        labDetails()
        compose.onNodeWithText("Velo connects through the proxy first, then the jump hosts.", substring = true, useUnmergedTree = true).assertExists()
        isAHeading("remote-details-jump-picks-title")
        compose.onNodeWithText(JUMP_PICKS_TITLE, useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        isAHeading("remote-details-proxy-title")
        compose.onNodeWithText("Proxy", useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test fun theProxyChoiceIsNamedForAScreenReader() {
        labDetails()
        compose.onNodeWithTag("remote-details-proxy", useUnmergedTree = true).assertContentDescriptionEquals("Proxy")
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

        field("Proxy host").performTextReplacement("proxy3.example")
        assertEquals(SshProxy(ProxyScheme.Socks5, "proxy3.example", 1080, "alice"), app.store.sshRoute(lab)!!.proxy)
        assertFalse(phoneText().contains("password"))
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

    @Test fun inTheSettingsTheDetailsAreAPageOfThreeGroupsWithNoPopoverAndNoDoneButton() {
        startApp()
        assertNull(app.pairRemote("lab", lab))
        assertNull(app.pairRemote("web", "https://web.example"))
        val shown = mutableStateOf(app.saved.first())
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalSettingsSession provides rememberSettingsSession(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = shown.value.id))) {
                    RemoteDetailsPanel(app, shown.value) {}
                }
            }
        }
        for (header in listOf("diagnostics", "security", "automation")) compose.onNodeWithTag("remote-details-$header-header", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(DIAGNOSTICS, useUnmergedTree = true).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText(SECURITY_ROUTE, useUnmergedTree = true).assertExists()
        compose.onNodeWithText(AUTOMATION, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Done").assertDoesNotExist()
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        // The jump hosts, proxy and what the phone keeps for the login are in the security group, links and New Tab with in automation.
        compose.onNodeWithTag("remote-details-advanced-row", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("remote-details-open-links-row", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("tab-start-add", useUnmergedTree = true).assertExists()

        // An address that is no ssh login has no security group.
        shown.value = app.saved.last()
        compose.waitForIdle()
        compose.onNodeWithTag("remote-details-security-header", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("remote-details-automation-header", useUnmergedTree = true).assertExists()
    }
}
