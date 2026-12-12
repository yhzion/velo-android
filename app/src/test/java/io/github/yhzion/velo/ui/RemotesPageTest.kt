package io.github.yhzion.velo.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A host whose saved remotes are state a test changes, as the app's are: what a page opened for a remote shows is that
 * remote's id, and what the page asks of the host is kept.
 */
private class RemotesHost(val fake: FakeSettingsHost, initial: List<Remote>) : SettingsHost by fake {
    val list = mutableStateOf(initial)
    override val saved: List<Remote> get() = list.value
    var forwardList by mutableStateOf<Map<String, List<ForwardInfo>>>(emptyMap())
    val stopped = mutableListOf<Pair<String, String>>()
    val disconnected = mutableListOf<String>()
    val sent = mutableListOf<Triple<String, String, SshRouteDraft>>()

    override fun forwards(remote: Remote) = forwardList[remote.id].orEmpty()
    override fun stopForward(remote: Remote, block: String) { stopped += remote.id to block }
    override fun disconnectRemote(id: String) { disconnected += id }
    override fun addRemote(label: String, url: String, route: SshRouteDraft): String? {
        remoteWithUrl(list.value, url)?.let { return it.label }
        sent += Triple(label, url, route)
        list.value += Remote("new-${list.value.size}", label.ifEmpty { remoteLabel(url) }, url)
        return null
    }

    @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
        Text(remote.id, Modifier.testTag("probe-id"))
    }
}

/**
 * The Remotes page of the settings (#922): a tap on a saved remote opens its own details by its id, whatever was
 * reordered, removed or added before; the quick menu keeps its actions; Add Remote… keeps what was typed through a fold
 * and asks before it drops it, and offers the details of an ssh remote it added; a forwarded port is stopped after a
 * question; and the touch targets stay 48 dp tall at the smallest interface size.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w900dp-h894dp-420dpi")
class RemotesPageTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val alpha = Remote("a", "Alpha", "https://alpha.example")
    private val beta = Remote("b", "Beta", "ssh://me@beta.example")
    private val gamma = Remote("c", "Gamma", "https://gamma.example")
    private lateinit var host: RemotesHost
    private lateinit var session: SettingsSession
    private var width by mutableStateOf(FoldedWidth)

    private fun show(remotes: List<Remote> = listOf(alpha, beta, gamma), at: Int = FoldedWidth, route: SettingsRoute = SettingsRoute(SettingsCategory.Remotes)) {
        width = at
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            host = remember { RemotesHost(fake, remotes) }
            session = rememberSettingsSession(route)
            SettingsShellFrame(host, fake, width, session, start = route)
        }
        compose.waitForIdle()
    }

    private fun title() = compose.onNodeWithTag("settings-page-title")
    private fun open(name: String) = compose.onNodeWithTag("saved-remote-open-$name", useUnmergedTree = true).performScrollTo().performClick()
    private fun back() { compose.onNodeWithTag("settings-back").performClick(); compose.waitForIdle() }
    private fun field(prefix: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("$prefix-field")))
    private fun addRemote() = compose.onNodeWithTag("remotes-add-remote-row").performScrollTo().performClick()

    @Test fun aTapOnASavedRemoteOpensItsOwnDetailsWhateverHappenedToTheListBefore() {
        show()
        open("Beta")
        title().assertTextEquals("Beta")
        compose.onNodeWithTag("probe-id").assertTextEquals("b")
        back()

        // Reordered: the same row names the same remote, wherever it stands now.
        compose.runOnIdle { host.list.value = listOf(gamma, alpha, beta) }
        compose.waitForIdle()
        open("Alpha")
        compose.onNodeWithTag("probe-id").assertTextEquals("a")
        back()

        // Another one removed: the rows after it do not take its place.
        compose.runOnIdle { host.list.value = listOf(gamma, beta) }
        compose.waitForIdle()
        open("Beta")
        compose.onNodeWithTag("probe-id").assertTextEquals("b")
        back()
        compose.onNodeWithTag("saved-remote-open-Alpha", useUnmergedTree = true).assertDoesNotExist()

        // One added: it opens as itself.
        compose.runOnIdle { host.list.value = host.list.value + Remote("n", "Newest", "https://new.example") }
        compose.waitForIdle()
        open("Newest")
        compose.onNodeWithTag("probe-id").assertTextEquals("n")
    }

    @Test fun theQuickMenuKeepsItsActionsAndDetailsOpensTheSamePage() {
        show()
        compose.onNodeWithTag("saved-remote-menu-Alpha").performScrollTo().performClick()
        for (item in listOf("rename", "change-icon", "details", "disconnect", "remove")) compose.onNodeWithTag("remote-menu-$item").assertExists()
        compose.onNodeWithTag("remote-menu-disconnect").performClick()
        assertEquals(listOf("a"), host.disconnected)

        compose.onNodeWithTag("saved-remote-menu-Gamma").performScrollTo().performClick()
        compose.onNodeWithTag("remote-menu-details").performClick()
        compose.waitForIdle()
        title().assertTextEquals("Gamma")
        compose.onNodeWithTag("probe-id").assertTextEquals("c")
    }

    @Test fun addRemoteKeepsWhatWasTypedWhenTheScreenFoldsAndUnfolds() {
        show(at = UnfoldedWidth)
        addRemote()
        field("add-remote-label").performTextInput("Studio")
        field("add-remote-address").performTextInput("https://studio.example")

        width = FoldedWidth
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertExists()
        field("add-remote-label").assert(hasText("Studio"))
        field("add-remote-address").assert(hasText("https://studio.example"))

        width = UnfoldedWidth
        compose.waitForIdle()
        field("add-remote-label").assert(hasText("Studio"))
        field("add-remote-address").assert(hasText("https://studio.example"))
    }

    @Test fun theAddRemoteDraftBelongsToTheSessionAndNotToThePageThatDrewIt() {
        show()
        addRemote()
        field("add-remote-label").performTextInput("Studio")
        field("add-remote-address").performTextInput("https://studio.example")
        // The page is drawn again from nothing (as when a layout rebuilds it): the session still holds the draft.
        compose.runOnIdle { session.openLevel(SettingsLevel.Device) }
        compose.waitForIdle()
        compose.runOnIdle { session.select(SettingsCategory.Remotes) }
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertExists()
        field("add-remote-label").assert(hasText("Studio"))
        field("add-remote-address").assert(hasText("https://studio.example"))
    }

    @Test fun leavingAddRemoteWithSomethingTypedAsksFirstByCancelAndByATapBesideIt() {
        show()
        addRemote()
        field("add-remote-address").performTextInput("https://studio.example")
        for (leave in listOf("add-remote-cancel", "dialog-scrim")) {
            // The scrim is the whole window under the dialog: a tap at its corner is a tap beside the dialog.
            if (leave == "dialog-scrim") compose.onNodeWithTag(leave).performTouchInput { click(androidx.compose.ui.geometry.Offset(4f, 4f)) }
            else compose.onNodeWithTag(leave).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("add-remote-discard-confirm").assertExists()
            // Keep editing: the dialog and what is in it stay.
            compose.onNodeWithTag("add-remote-discard-cancel").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("add-remote-dialog").assertExists()
            field("add-remote-address").assert(hasText("https://studio.example"))
        }
        compose.onNodeWithTag("add-remote-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-discard-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertDoesNotExist()
        assertTrue(host.sent.isEmpty())

        // Opened again it is empty; and an empty one closes without a question.
        addRemote()
        field("add-remote-address").assert(hasText(""))
        compose.onNodeWithTag("add-remote-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("add-remote-dialog").assertDoesNotExist()
        compose.onNodeWithTag("add-remote-discard-confirm").assertDoesNotExist()
    }

    @Test fun anAddressASavedRemoteHasIsRefusedAtOnce() {
        show()
        addRemote()
        field("add-remote-address").performTextInput("https://alpha.example")
        compose.onNodeWithTag("add-remote-address-error").assertTextEquals("Already added as Alpha")
        compose.onNodeWithTag("add-remote-confirm").assertIsNotEnabled()
    }

    @Test fun anSshRemoteJustAddedOffersItsDetailsAndAnotherAddressDoesNot() {
        show()
        addRemote()
        field("add-remote-address").performTextInput("https://web.example")
        compose.onNodeWithTag("add-remote-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).assertDoesNotExist()

        addRemote()
        field("add-remote-label").performTextInput("Lab")
        field("add-remote-address").performTextInput("ssh://me@lab.example")
        compose.onNodeWithTag("add-remote-confirm").assertIsEnabled().performClick()
        compose.waitForIdle()
        // No jump host or proxy is asked in the dialog: nothing is sent for them.
        assertEquals(SshRouteDraft(), host.sent.last().third)
        compose.onNodeWithTag("remotes-added-details-label", useUnmergedTree = true).assertTextEquals(addedRemoteCommand(host.saved.last()))

        // The list changes under the offer: it still opens the remote that was added.
        compose.runOnIdle { host.list.value = host.list.value.reversed() }
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        title().assertTextEquals("Lab")
        compose.onNodeWithTag("probe-id").assertTextEquals(host.saved.first { it.label == "Lab" }.id)
    }

    @Test fun theOfferGoesWhenItsRemoteIsRemoved() {
        show()
        addRemote()
        field("add-remote-address").performTextInput("ssh://me@lab.example")
        compose.onNodeWithTag("add-remote-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).assertExists()
        compose.runOnIdle { host.list.value = host.list.value.filter { it.label != "lab.example" && !it.url.contains("lab.example") } }
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun stoppingAForwardedPortAsksFirstAndOnlyTheAnswerStopsIt() {
        show()
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 3000, 13000))) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000").performScrollTo().performClick()
        compose.onNodeWithText(stopForwardTitle("localhost:3000")).assertIsDisplayed()
        assertTrue(host.stopped.isEmpty())
        compose.onNodeWithTag("stop-forward-cancel").performClick()
        compose.waitForIdle()
        assertTrue(host.stopped.isEmpty())

        compose.onNodeWithContentDescription("Stop forwarding localhost:3000").performScrollTo().performClick()
        compose.onNodeWithTag("stop-forward-confirm").performClick()
        assertEquals(listOf("a" to "blk-1"), host.stopped)
    }

    @Test fun theProgramCopyRowPointsToTheLinkSettingsOfEachRemote() {
        show()
        compose.onNodeWithTag("remotes-program-copy-note").performScrollTo().assertTextEquals(REMOTE_PROGRAM_COPY_NOTE)
    }

    /** [content] at the smallest interface size, where a size that follows it falls under 48 dp unless it has a floor. */
    private fun small(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
            VeloTheme(UiSize.Small) { content() }
        }
    }

    private fun heightOf(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().height
    private fun widthOf(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().width

    @Test fun theQrButtonOfAddRemoteIsAtLeast48dpAtTheSmallestSize() {
        small { AddRemoteDialog(add = { _, _, _ -> null }, onDismiss = {}, saved = emptyList()) }
        assertTrue(heightOf("add-remote-scan-qr").toString(), heightOf("add-remote-scan-qr") >= 48.dp)
        assertTrue(widthOf("add-remote-scan-qr").toString(), widthOf("add-remote-scan-qr") >= 48.dp)
    }

    @Test fun theStackedCopyButtonsOfTheNodesAddressesAreAtLeast48dpAtTheSmallestSize() {
        small {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context).apply { tailnetState = TailnetState.Running("phone", listOf("100.64.0.7", "fd7a::7")) } }
            DeviceSettings(fake)
        }
        for (id in listOf("ipv4", "ipv6")) {
            assertTrue("$id ${heightOf("tailscale-address-$id-copy")}", heightOf("tailscale-address-$id-copy") >= 48.dp)
            assertTrue("$id ${widthOf("tailscale-address-$id-copy")}", widthOf("tailscale-address-$id-copy") >= 48.dp)
            assertTrue("$id row ${heightOf("tailscale-address-$id")}", heightOf("tailscale-address-$id") >= 48.dp)
        }
    }

    @Test fun copyingAnAddressSaysCopiedForAMomentAndOnlyForThatAddress() {
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    val context = LocalContext.current
                    val fake = remember { FakeSettingsHost(context).apply { tailnetState = TailnetState.Running("phone", listOf("100.64.0.7", "fd7a::7")) } }
                    Column(Modifier.verticalScroll(rememberScrollState())) { DeviceSettings(fake) }
                }
            }
        }
        fun says(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        assertEquals(null, says("tailscale-address-ipv4-copied"))
        compose.onNodeWithTag("tailscale-address-ipv4-copy").performScrollTo().performClick()
        assertEquals("Copied", says("tailscale-address-ipv4-copied"))
        assertEquals(null, says("tailscale-address-ipv6-copied"))
        compose.mainClock.advanceTimeBy(2_500)
        assertEquals(null, says("tailscale-address-ipv4-copied"))
    }

    @Test fun sendLogsSaysThatChangingItRestartsTheNode() {
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { Column(Modifier.verticalScroll(rememberScrollState())) { DeviceSettings(FakeSettingsHost(LocalContext.current)) } }
            }
        }
        compose.onNodeWithTag("tailscale-send-logs-note").performScrollTo().assertTextEquals(SEND_LOGS_RESTART_NOTE)
    }

    @Test fun renamingStartsWithTheOldNameSelectedSoTypingReplacesIt() {
        var renamed: String? = null
        compose.setContent { VeloTheme(UiSize.Medium) { RenameDialog("Rename Remote", "Alpha", allowEmpty = false, onRename = { renamed = it }, onDismiss = {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("Omega")
        compose.onNodeWithText("Rename").performClick()
        assertEquals("Omega", renamed)
    }

    @Test fun aBlankNameCannotRenameARemote() {
        var renamed: String? = null
        compose.setContent { VeloTheme(UiSize.Medium) { RenameDialog("Rename Remote", "Alpha", allowEmpty = false, onRename = { renamed = it }, onDismiss = {}) } }
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        compose.onNodeWithText("Rename").assertIsNotEnabled()
        assertEquals(null, renamed)
    }

    @Test fun aKeyBeingOpenedAndItsPassphraseQuestionSurviveFoldingAndLeavingThePage() {
        show(at = FoldedWidth, route = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.SshKey))
        compose.runOnIdle {
            val form = session.slot(KeyFormSlot) { KeyForm() }
            form.locked = "-----BEGIN OPENSSH PRIVATE KEY-----\nKEY 1\n-----END OPENSSH PRIVATE KEY-----\n"
            form.busy = true
        }
        compose.waitForIdle()
        // Said once: by the passphrase question, which covers the page.
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Enter Passphrase").assertExists()

        width = UnfoldedWidth
        compose.waitForIdle()
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Enter Passphrase").assertExists()

        // Leaving the page and coming back finds the same work, not a page that forgot it.
        compose.runOnIdle { session.openLevel(SettingsLevel.Device) }
        compose.waitForIdle()
        compose.runOnIdle { session.openLevel(SettingsLevel.SshKey) }
        compose.waitForIdle()
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Enter Passphrase").assertExists()
        // The question answered away, the page itself says that the key is still being worked on, and then says nothing.
        compose.runOnIdle { session.slot(KeyFormSlot) { KeyForm() }.locked = null }
        compose.waitForIdle()
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.runOnIdle { session.slot(KeyFormSlot) { KeyForm() }.busy = false }
        compose.waitForIdle()
        compose.onNodeWithTag("ssh-busy", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun aNewTabStartWithoutACommandIsRefusedAndOneWithoutANameTakesTheCommandAsItsName() {
        val store = io.github.yhzion.velo.HostStore(io.github.yhzion.velo.FakePrefs())
        val remote = store.saveRemote("Lab", "https://lab.example")!!
        compose.setContent { VeloTheme(UiSize.Medium) { Column(Modifier.verticalScroll(rememberScrollState())) { TabStartsEditor(store, remote) } } }
        compose.onNodeWithTag("tab-start-add").performScrollTo().assertIsNotEnabled()
        // Only spaces: said under the field, nothing added.
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("tab-start-value-field"))).performTextInput("   ")
        compose.onNodeWithTag("tab-start-value-error").assertTextEquals(TAB_START_BLANK)
        compose.onNodeWithTag("tab-start-add").assertIsNotEnabled()
        assertTrue(store.tabStarts(remote.id).isEmpty())
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("tab-start-value-field"))).performTextReplacement("fish")
        compose.onNodeWithTag("tab-start-value-error").assertDoesNotExist()
        compose.onNodeWithTag("tab-start-add").assertIsEnabled().performClick()
        assertEquals(listOf("fish"), store.tabStarts(remote.id).map { it.name })
    }
}
