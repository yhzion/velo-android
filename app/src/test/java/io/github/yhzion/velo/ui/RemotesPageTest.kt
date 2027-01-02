package io.github.yhzion.velo.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.semantics.SemanticsActions
import java.util.concurrent.atomic.AtomicInteger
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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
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
import android.content.Context
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AddedRemoteOffer
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.SshKeyTool
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.keyFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.math.abs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SavedForward
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.toSaved
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.VeloPalettes
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import org.junit.Assert.assertEquals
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
 * A host whose saved remotes are state a test changes, as the app's are: what a page opened for a remote shows is that
 * remote's id, and what the page asks of the host is kept.
 */
private class RemotesHost(val fake: FakeSettingsHost, initial: List<Remote>) : SettingsHost by fake {
    val list = mutableStateOf(initial)
    override val saved: List<Remote> get() = list.value
    var forwardList by mutableStateOf<Map<String, List<ForwardInfo>>>(emptyMap())
    var kept by mutableStateOf<Map<String, List<SavedForward>>>(emptyMap())
    var failures by mutableStateOf<Map<SavedForward, ForwardAnswer>>(emptyMap())
    val retried = mutableListOf<Triple<String, String, SavedForward>>()
    val stopped = mutableListOf<String>()
    val disconnected = mutableListOf<String>()
    val sent = mutableListOf<Triple<String, String, SshRouteDraft>>()

    override fun forwards(remote: Remote) = forwardList[remote.id].orEmpty()
    // Each remote of the page reaches a server of its own, "on-" and the remote's id.
    override fun forwardNow(forward: ForwardInfo) =
        forwardList.values.flatten().firstOrNull { it.isNow(forward) } ?: forward.takeIf { it.toSaved() in savedForwards(it.server.orEmpty()) }
    override fun stopForward(forward: ForwardInfo) { stopped += forward.block }
    override fun forwardsServer(remote: Remote) = "on-${remote.id}"
    override fun savedForwards(server: String) = kept[server].orEmpty()
    override fun restoreFailure(remote: Remote, forward: SavedForward) = failures[forward]
    override fun saveForward(server: String, forward: SavedForward, on: Boolean) {
        kept += server to savedForwards(server).filterNot(forward::excludes) + listOfNotNull(forward.takeIf { on })
    }
    override fun retryForward(remote: Remote, server: String, forward: SavedForward) { retried += Triple(remote.id, server, forward) }
    override fun disconnectRemote(id: String) { disconnected += id }
    override fun addRemote(label: String, url: String, route: SshRouteDraft, opening: Int): String? {
        remoteWithUrl(list.value, url)?.let { return it.label }
        sent += Triple(label, url, route)
        val added = Remote("new-${list.value.size}", label.ifEmpty { remoteLabel(url) }, url)
        list.value += added
        // As the app's host does: the offer is the host's, not the page's.
        if (isSshLocator(url)) fake.addedOffer = AddedRemoteOffer(added.id, opening)
        return null
    }

    @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
        Text(remote.id, Modifier.testTag("probe-id"))
    }
}

/**
 * The Remote Hosts page of the settings (#922): a tap on a saved remote opens its own details by its id, whatever was
 * reordered, removed or added before; the quick menu keeps its actions; Add Remote… keeps what was typed through a fold
 * and asks before it drops it, and offers the details of an ssh remote it added; a forwarded port is stopped after a
 * question; and the touch targets stay 48 dp tall at the smallest interface size.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w900dp-h894dp-420dpi")
class RemotesPageTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private companion object { const val OPENING = 4 }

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

    /**
     * Waits until [condition] with the main looper idled on every turn: the settings write the change's state after
     * its IO read hands the result back on the main thread ([offMain]), so the looper has to run for it to show.
     */
    private fun waitMainUntil(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }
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

    @Test fun anOpenMenuFollowsTheHostIdThroughRenameAndNeverTransfersToAReplacement() {
        val renamed = beta.copy(label = "New name")
        val replacement = Remote("d", "Beta", "ssh://me@other.example")
        show(listOf(alpha, beta), at = UnfoldedWidth)
        compose.onNodeWithTag("saved-remote-menu-Beta").performScrollTo().performClick()
        compose.runOnIdle { host.list.value = listOf(replacement, alpha, renamed) }
        compose.onNodeWithTag("remote-menu-disconnect").performClick()
        assertEquals(listOf(beta.id), host.disconnected)

        compose.onNodeWithTag("saved-remote-menu-New name").performScrollTo().performClick()
        compose.onNodeWithTag("remote-menu-disconnect").assertExists()
        compose.runOnIdle { host.list.value = listOf(alpha, replacement.copy(label = renamed.label)) }
        compose.onNodeWithTag("remote-menu-disconnect").assertDoesNotExist()
        open(renamed.label)
        compose.onNodeWithTag("probe-id").assertTextEquals(replacement.id)
        assertEquals(listOf(beta.id), host.disconnected)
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
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 3000, 13000, server = "on-a"))) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        compose.onNodeWithText(stopForwardTitle("localhost:3000 of Alpha")).assertIsDisplayed()
        assertTrue(host.stopped.isEmpty())
        compose.onNodeWithTag("stop-forward-cancel").performClick()
        compose.waitForIdle()
        assertTrue(host.stopped.isEmpty())

        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        compose.onNodeWithTag("stop-forward-confirm").performClick()
        assertEquals(listOf("blk-1"), host.stopped)
    }

    /** A forward is restored only once its own switch is on (#1421). A sign-in's temporary one has no switch, nor one of a server that did not say which it is. */
    @Test fun eachForwardHasItsOwnRestoreSwitchThatIsOffAtFirst() {
        show()
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(
            ForwardInfo("blk-1", "localhost", 3000, 13000, server = "on-a"), ForwardInfo("blk-2", "localhost", 5173, 5173, server = "on-a"),
            ForwardInfo("blk-3", "localhost", 9000, 9000, callbackHost = "127.0.0.1", server = "on-a"), ForwardInfo("blk-4", "localhost", 9100, 9100),
        )) }
        compose.waitForIdle()
        compose.onNodeWithTag("forward-restore-5173-row").performScrollTo().assertIsOff()
        for (port in listOf(9000, 9100)) compose.onNodeWithTag("forward-restore-$port-row").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restore localhost:3000 of Alpha automatically").performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("forward-restore-13000-row").assertIsOn()
        compose.onNodeWithTag("forward-restore-5173-row").assertIsOff()
        assertEquals(mapOf("on-a" to listOf(SavedForward("localhost", 3000, 13000))), host.kept)

        // Stopping it says what else ends.
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        compose.onNodeWithText("Programs on this phone that use the port lose it. The remote can forward it again. Velo will no longer restore it.").assertIsDisplayed()
        compose.onNodeWithTag("stop-forward-cancel").performClick()
        compose.onNodeWithTag("forward-restore-13000-row").performScrollTo().performClick()
        assertEquals(emptyList<SavedForward>(), host.kept["on-a"])
    }

    /** The question stays and stops the forward while a restore replaces its tunnel (#1421): the forward is in no list just then. */
    @Test fun aRestoredForwardCanBeStoppedWhileItsTunnelIsReplaced() {
        show()
        val forward = ForwardInfo("blk-1", "localhost", 3000, 13000, server = "on-a")
        compose.runOnIdle {
            host.forwardList = mapOf("a" to listOf(forward))
            host.kept = mapOf("on-a" to listOf(SavedForward("localhost", 3000, 13000)))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        compose.runOnIdle { host.forwardList = emptyMap() }
        compose.waitForIdle()
        compose.onNodeWithTag("stop-forward-confirm").performClick()
        assertEquals(listOf("blk-1"), host.stopped)
    }

    /** The question is about the server's forward, and goes with it: one of the same port on another server keeps it open for none (#1421). */
    @Test fun theStopQuestionGoesWithItsForwardAndNotToAnotherServersOne() {
        show()
        compose.runOnIdle {
            host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 3000, 13000, server = "on-a")))
            host.kept = mapOf("on-other" to listOf(SavedForward("localhost", 3000, 13000)))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        compose.onNodeWithTag("stop-forward-confirm").assertExists()
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-9", "localhost", 3000, 13000, server = "on-other"))) }
        compose.waitForIdle()
        compose.onNodeWithTag("stop-forward-confirm").assertDoesNotExist()
    }

    /** The server said which one it is only while the question was open (#1421): the question is about what the forward is by then. */
    @Test fun theStopQuestionSaysThatARestoreEndsOnceTheServerSaidWhichOneItIs() {
        show()
        val forward = ForwardInfo("blk-1", "localhost", 3000, 13000)
        compose.runOnIdle {
            host.forwardList = mapOf("a" to listOf(forward))
            host.kept = mapOf("on-a" to listOf(SavedForward("localhost", 3000, 13000)))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").performScrollTo().performClick()
        val ends = "Programs on this phone that use the port lose it. The remote can forward it again. Velo will no longer restore it."
        compose.onNodeWithText(ends).assertDoesNotExist()
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(forward.copy(server = "on-a"))) }
        compose.waitForIdle()
        compose.onNodeWithText(ends).assertIsDisplayed()
    }

    /** Two remotes of one name (#1421): what is said of a switch or a button tells them apart by their addresses. */
    @Test fun theForwardsOfTwoRemotesOfOneNameAreToldApart() {
        show()
        val kept = SavedForward("localhost", 3000, 41000)
        compose.runOnIdle {
            host.list.value = listOf(Remote("a", "Studio", "https://alpha.example"), Remote("b", "Studio", "https://beta.example"))
            host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 3000, 3000, server = "on-a")))
            host.kept = mapOf("on-b" to listOf(kept))
            host.failures = mapOf(kept to ForwardAnswer(code = "port_taken", message = "This port of the phone is already in use."))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Restore localhost:3000 of Studio (https://alpha.example) automatically").assertExists()
        compose.onNodeWithContentDescription("Restore localhost:3000 of Studio (https://beta.example) automatically").assertExists()
        compose.onNodeWithContentDescription("Try localhost:3000 of Studio (https://beta.example) again").assertExists()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Studio (https://alpha.example)").performScrollTo().performClick()
        compose.onNodeWithText("Stop forwarding localhost:3000 of Studio (https://alpha.example)?").assertIsDisplayed()
    }

    /** The question names the forward as its row does (#1421), also where only the phone's port tells two rows apart. */
    @Test fun theStopQuestionNamesTheForwardAsItsRowDoes() {
        show()
        compose.runOnIdle {
            host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 5173, 5173, server = "on-a")))
            host.kept = mapOf("on-a" to listOf(SavedForward("localhost", 5173, 41000)))
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stop forwarding localhost:5173 (phone port 5173) of Alpha").performScrollTo().performClick()
        compose.onNodeWithText("Stop forwarding localhost:5173 (phone port 5173) of Alpha?").assertIsDisplayed()
    }

    /** A saved forward that is not open stays in the list, says why, offers another try and can be given up (#1421). */
    @Test fun aSavedForwardThatCouldNotBeOpenedSaysWhyAndCanBeTriedAgainOrGivenUp() {
        show()
        val kept = SavedForward("localhost", 3000, 13000)
        compose.runOnIdle { host.kept = mapOf("on-a" to listOf(kept)) }
        compose.waitForIdle()
        compose.onNodeWithText("Not open now. Velo opens it at 127.0.0.1:13000 once the remote is connected and has a session.", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Try localhost:3000 of Alpha again").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").assertDoesNotExist()

        compose.runOnIdle { host.failures = mapOf(kept to ForwardAnswer(code = "port_taken", message = "This port of the phone is already in use.")) }
        compose.waitForIdle()
        compose.onNodeWithText("Not open at 127.0.0.1:13000. This port of the phone is already in use.", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Try localhost:3000 of Alpha again").performScrollTo().performClick()
        assertEquals(listOf(Triple("a", "on-a", kept)), host.retried)

        compose.onNodeWithTag("forward-restore-13000-row").performScrollTo().assertIsOn().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("localhost:3000", useUnmergedTree = true).assertDoesNotExist()
    }

    /** The same port of two machines (#1330): the row, what stops it and the question name each, and Stop ends the one named. */
    @Test fun theForwardsOfOnePortOnTwoMachinesAreNamedAndStoppedApart() {
        show()
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-1", "localhost", 3000, 3000), ForwardInfo("blk-2", "localhost", 3000, 41000, rexHost = "host:0199abcd"))) }
        compose.waitForIdle()
        compose.onNodeWithText("localhost:3000", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("localhost:3000 on another machine", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 of Alpha").assertExists()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 on another machine of Alpha").performScrollTo().performClick()
        compose.onNodeWithText("Stop forwarding localhost:3000 on another machine of Alpha?").assertIsDisplayed()
        compose.onNodeWithTag("stop-forward-confirm").performClick()
        assertEquals(listOf("blk-2"), host.stopped)
        // Two other machines read the same but for the phone's port, in the row, its button and the question alike.
        compose.runOnIdle { host.forwardList = mapOf("a" to listOf(ForwardInfo("blk-2", "localhost", 3000, 41000, rexHost = "host:1"), ForwardInfo("blk-3", "localhost", 3000, 41001, rexHost = "host:2"))) }
        compose.waitForIdle()
        for (port in listOf(41000, 41001)) compose.onNodeWithText("localhost:3000 on another machine (phone port $port)", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("Stop forwarding localhost:3000 on another machine (phone port 41001) of Alpha").performScrollTo().performClick()
        compose.onNodeWithText("Stop forwarding localhost:3000 on another machine (phone port 41001) of Alpha?").assertIsDisplayed()
        compose.onNodeWithTag("stop-forward-confirm").performClick()
        assertEquals(listOf("blk-2", "blk-3"), host.stopped)
    }

    @Test fun theGlobalClipboardPermissionIsItsOwnGroupAfterTheSavedRemotesWithinTheBudget() {
        show(remotes = emptyList())
        // Under the saved remotes and their note, a standard heading over the three switches (#1289), then the note that
        // points back to each remote's own Links and questions from Rex (#1150).
        val note = compose.onNodeWithTag("remotes-saved-note").getUnclippedBoundsInRoot()
        val heading = compose.onNodeWithTag("remotes-control-header").assertTextEquals("Permissions").getUnclippedBoundsInRoot()
        val card = compose.onNodeWithTag("remotes-control-group").getUnclippedBoundsInRoot()
        assertTrue("$note above $heading", note.bottom <= heading.top)
        assertEquals(43f, heading.height.value, .5f)
        assertEquals(heading.bottom.value, card.top.value, .5f)
        val switches = compose.onAllNodes(isToggleable() and hasAnyAncestor(hasTestTag("remotes-control-group")))
            .fetchSemanticsNodes().sortedBy { it.positionInRoot.y }.map { it.config.getOrNull(SemanticsProperties.TestTag) }
        assertEquals(listOf("remotes-program-copy-row", "remotes-program-sound-row", "remotes-program-microphone-row"), switches)
        compose.onNodeWithTag("remotes-program-copy-label", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_COPY)
        compose.onNodeWithTag("remotes-program-sound-label", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_SOUND)
        compose.onNodeWithTag("remotes-program-microphone-label", useUnmergedTree = true).assertTextEquals(REMOTE_PROGRAM_MICROPHONE)
        val copyNote = compose.onNodeWithTag("remotes-program-copy-note").assertTextEquals(REMOTE_PROGRAM_COPY_NOTE).getUnclippedBoundsInRoot()
        assertTrue("$card above $copyNote", card.bottom <= copyNote.top)
        val page = compose.onNodeWithTag("remotes-content").getUnclippedBoundsInRoot()
        assertEquals(24f, (page.bottom - copyNote.bottom).value, .5f)
        // 720 while the card held the copy switch alone: the sound and microphone switches each add a title, a line that
        // wraps and a divider (#1289).
        assertTrue("Remote Hosts at 393dp Medium: ${page.height}", page.height <= 960.dp)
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
        assertEquals("Address copied.", says("tailscale-address-ipv4-copied"))
        assertEquals(null, says("tailscale-address-ipv6-copied"))
        compose.mainClock.advanceTimeBy(2_500)
        assertEquals(null, says("tailscale-address-ipv4-copied"))
    }

    @Test fun sendLogsSaysWhatChangingItDoesToTheNodeAsItIsNow() {
        val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext())
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) { Column(Modifier.verticalScroll(rememberScrollState())) { DeviceSettings(fake) } }
            }
        }
        fun note() = compose.onNodeWithTag("tailscale-send-logs-note").performScrollTo()
        // The node is off and the switch off: turning the switch on also switches the node on.
        compose.runOnIdle { fake.settings.saveTailnet(false); fake.settings.saveTailnetSendLogs(false) }
        note().assertTextEquals(SEND_LOGS_NODE_OFF_NOTE)
        // The node is off and the switch on: turning it off only saves it for the node's next start.
        compose.runOnIdle { fake.settings.saveTailnetSendLogs(true) }
        note().assertTextEquals(SEND_LOGS_SAVED_NOTE)
        // The node runs: either way the node starts again and every remote reconnects.
        compose.runOnIdle { fake.settings.saveTailnet(true) }
        note().assertTextEquals(SEND_LOGS_RESTART_NOTE)
        compose.runOnIdle { fake.settings.saveTailnetSendLogs(false) }
        note().assertTextEquals(SEND_LOGS_RESTART_NOTE)
    }

    @Test fun renamingStartsWithTheOldNameSelectedSoTypingReplacesIt() {
        var renamed: String? = null
        compose.setContent { VeloTheme(UiSize.Medium) { RenameDialog("Rename remote", "Alpha", allowEmpty = false, onRename = { renamed = it }, onDismiss = {}) } }
        compose.onNode(hasSetTextAction()).performTextInput("Omega")
        compose.onNodeWithText("Rename").performClick()
        assertEquals("Omega", renamed)
    }

    @Test fun aBlankNameCannotRenameARemote() {
        var renamed: String? = null
        compose.setContent { VeloTheme(UiSize.Medium) { RenameDialog("Rename remote", "Alpha", allowEmpty = false, onRename = { renamed = it }, onDismiss = {}) } }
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
        compose.onNodeWithText("Enter passphrase").assertExists()

        width = UnfoldedWidth
        compose.waitForIdle()
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Enter passphrase").assertExists()

        // Leaving the page and coming back finds the same work, not a page that forgot it.
        compose.runOnIdle { session.openLevel(SettingsLevel.Device) }
        compose.waitForIdle()
        compose.runOnIdle { session.openLevel(SettingsLevel.SshKey) }
        compose.waitForIdle()
        compose.onAllNodesWithTag("ssh-busy", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText("Enter passphrase").assertExists()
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

    @Test fun theOfferOfAnAddedRemotesDetailsSurvivesTheConnectionScreenThatTakesTheSettingsPlace() {
        var connecting by mutableStateOf(false)
        var restarted by mutableStateOf(false)
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            host = remember { RemotesHost(fake, listOf(alpha)) }
            if (connecting) Text("connecting", Modifier.testTag("connection-screen"))
            else {
                // As the app draws them: made again at the start it gives them, in a session of their own.
                val start = if (restarted) settingsStart(null, host.addedOffer, OPENING) else SettingsRoute(SettingsCategory.Remotes)
                session = rememberSettingsSession(start, OPENING)
                SettingsShellFrame(host, fake, FoldedWidth, session, start = start, generation = OPENING)
            }
        }
        compose.waitForIdle()
        addRemote()
        field("add-remote-label").performTextInput("Lab")
        field("add-remote-address").performTextInput("ssh://me@lab.example")
        compose.onNodeWithTag("add-remote-confirm").performClick()
        compose.waitForIdle()
        // The offer is of the opening the settings were in when the remote was added.
        assertEquals(OPENING, host.addedOffer?.opening)
        assertEquals(host.saved.last().id, host.addedOffer?.remoteId)
        // The first connection takes the screen; the settings and what their page held are gone with it.
        compose.runOnIdle { connecting = true }
        compose.waitForIdle()
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { connecting = false; restarted = true }
        compose.waitForIdle()
        title().assertTextEquals("Remote Hosts")
        compose.onNodeWithTag("remotes-added-details-label", useUnmergedTree = true).assertTextEquals(addedRemoteCommand(host.saved.last()))
        compose.onNodeWithTag("remotes-added-details", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        title().assertTextEquals("Lab")
        compose.onNodeWithTag("probe-id").assertTextEquals(host.saved.last().id)
        // Taken: the offer is gone from the host, and the page does not offer it again.
        assertNull(host.addedOffer)
    }

    @Test fun theSettingsStartAtRemotesOnlyWhileAnAddedRemoteIsOffered() {
        val offer = AddedRemoteOffer("lab", opening = 3)
        // The opening the remote was added in: its settings are made again at Remotes, whatever link opened them.
        assertEquals(SettingsRoute(SettingsCategory.Remotes), settingsStart(null, offer, 3))
        assertEquals(SettingsRoute(SettingsCategory.Remotes), settingsStart("appearance", offer, 3))
        assertEquals(SettingsRoute(), settingsStart(null, null, 3))
        assertEquals(rexSettingsRoute(settingsLinkPath("appearance")), settingsStart("appearance", null, 3))
        // A link that came after the remote was added (while its connection screen was up) is a newer opening: it is not overridden.
        assertEquals(rexSettingsRoute(settingsLinkPath("keyboard/key-bar")), settingsStart("keyboard/key-bar", offer, 4))
        assertEquals(SettingsRoute(), settingsStart(null, offer, 4))
    }

    private fun keySecrets(tool: SshKeyTool = FakeKeys()) = SshSecrets(
        ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("page-keys", Context.MODE_PRIVATE), FakeSealer(), tool,
    )

    /** A key tool whose opening of a key file waits at [gate]. */
    private fun slowKeys(gate: CountDownLatch): SshKeyTool {
        val keys = FakeKeys()
        return object : SshKeyTool by keys {
            override fun decrypt(pem: String, passphrase: String?, pemOut: Array<String?>): Int {
                gate.await(10, TimeUnit.SECONDS)
                return keys.decrypt(pem, passphrase, pemOut)
            }
        }
    }

    /** The passphrase question of [form] answered, which starts opening its key. */
    private fun answerPassphrase(form: KeyForm) {
        compose.runOnIdle { form.locked = keyFile(1) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("pw")
        compose.onNodeWithText("Import").performClick()
        compose.runOnIdle { assertTrue(form.busy) }
    }

    @Test fun aKeyThatIsOpenedAfterThePageWasLeftIsListedOnThePageShownAgain() {
        val gate = CountDownLatch(1)
        val secrets = keySecrets(slowKeys(gate))
        var page by mutableStateOf(true)
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val own = rememberSettingsSession()
                form = own.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides own) {
                    if (page) Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) }
                }
            }
        }
        compose.waitForIdle()
        answerPassphrase(form)
        // The page is left while the key is opened, and shown again: it lists the keys as they are now, without the new one.
        compose.runOnIdle { page = false }
        compose.waitForIdle()
        compose.runOnIdle { page = true }
        compose.waitForIdle()
        compose.onNodeWithTag("ssh-imported-key-row-2", useUnmergedTree = true).assertDoesNotExist()
        gate.countDown()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ssh-imported-key-row-2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(form.busy)
    }

    @Test fun resumingRetriesTheFailureAfterAChangeSupersedesTheReopenedPagesFirstRead() =
        resumeKeyRead(reopen = true)

    @Test fun repeatedResumesDoNotSupersedeAKeyReadAlreadyUnderWay() =
        resumeKeyRead(reopen = false)

    private fun resumeKeyRead(reopen: Boolean) {
        // Queue the page's IO so the change can finish before the reopened page's first read.
        val pending = ArrayDeque<Runnable>()
        val io = Executor { pending.addLast(it) }.asCoroutineDispatcher()
        var unavailable = true
        val keys = FakeKeys()
        val secrets = keySecrets(object : SshKeyTool by keys {
            override fun generate(comment: String): Pair<String, String> {
                if (unavailable) error("key unavailable")
                return keys.generate(comment)
            }
        })
        var page by mutableStateOf(true)
        lateinit var form: KeyForm
        lateinit var life: LifecycleRegistry
        compose.setContent {
            life = LocalLifecycleOwner.current.lifecycle as LifecycleRegistry
            VeloTheme(UiSize.Medium) {
                val session = rememberSettingsSession()
                form = session.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides session) {
                    if (page) Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets, io) }
                }
            }
        }
        fun next() {
            compose.runOnIdle { pending.removeFirst().run() }
            compose.waitForIdle()
        }
        fun resume() {
            life.currentState = Lifecycle.State.STARTED
            life.currentState = Lifecycle.State.RESUMED
        }
        next()
        compose.onNodeWithContentDescription(KEYS_UNAVAILABLE).assertExists()
        if (reopen) {
            compose.onNodeWithTag("ssh-replace-key-button").performScrollTo().performClick()
            compose.onNodeWithText("Replace key").performClick()
            compose.runOnIdle {
                assertTrue(form.busy)
                page = false
            }
            compose.runOnIdle { page = true }
            compose.runOnIdle { assertEquals(2, pending.size) }
            next() // Replace failed and requested a fresh read.
            assertEquals(1, form.reads)
            next() // Cancelled read on re-entry.
            next() // The current read failed too.
            compose.onNodeWithContentDescription(KEYS_UNAVAILABLE).assertExists()
        }
        val before = form.reads
        unavailable = false
        compose.runOnIdle {
            resume()
            if (reopen) resume() // A second resume before the next frame.
        }
        compose.runOnIdle {
            assertEquals("retry after failure", before + 1, form.reads)
            repeat(2) { resume() }
        }
        compose.runOnIdle {
            assertEquals("retry still pending", before + 1, form.reads)
            assertEquals(1, pending.size)
        }
        next()
        compose.onNodeWithTag("ssh-import-key-button").assertExists()
        compose.runOnIdle { resume() }
        compose.runOnIdle { assertTrue(pending.isEmpty()) }
    }

    @Test fun aKeyThatIsOpenedWhileThePageStaysIsListedWhenItIsDone() {
        val gate = CountDownLatch(1)
        val secrets = keySecrets(slowKeys(gate))
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val own = rememberSettingsSession()
                form = own.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides own) { Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) } }
            }
        }
        compose.waitForIdle()
        answerPassphrase(form)
        gate.countDown()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ssh-imported-key-row-2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(form.busy)
    }

    @Test fun theKeyListIsReadAgainWhenTheSessionsCountOfReadsChanges() {
        // What a change of the keys does when it ends, whichever page it was started from: the count is the session's.
        val secrets = keySecrets()
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val own = rememberSettingsSession()
                form = own.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides own) { Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) } }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("ssh-imported-key-row-2", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(secrets.importKey(keyFile(1), null).isSuccess)
        compose.runOnIdle { form.reads++ }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ssh-imported-key-row-2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun closingTheSettingsWhileAKeyIsOpenedClearsTheBusyFlagAndForgetsTheKeyText() {
        val gate = CountDownLatch(1)
        val secrets = keySecrets(slowKeys(gate))
        var shown by mutableStateOf(true)
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                if (shown) {
                    val own = rememberSettingsSession()
                    form = own.slot(KeyFormSlot) { KeyForm() }
                    CompositionLocalProvider(LocalSettingsSession provides own) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) }
                    }
                }
            }
        }
        compose.waitForIdle()
        answerPassphrase(form)
        // The settings close (their scope is cancelled), and the opening ends afterwards: nothing is left busy or held.
        compose.runOnIdle { shown = false }
        compose.waitForIdle()
        gate.countDown()
        waitMainUntil { !form.busy }
        compose.runOnIdle { assertNull(form.locked) }
    }

    @Test fun anImportOfATextThatIsNoKeyLeavesNothingBusy() {
        // The opening of the key is what ends: its end, however it came, ends the busy state.
        val secrets = keySecrets()
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val own = rememberSettingsSession()
                form = own.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides own) { Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) } }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { form.locked = "not a key" }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("pw")
        compose.onNodeWithText("Import").performClick()
        waitMainUntil { !form.busy }
        compose.runOnIdle { assertNull(form.locked) }
    }

    @Test fun aKeyFileThatCannotBeReadSaysSoAndLeavesNothingBusy() {
        // Reading the file and opening the key are one change: when the file cannot be read there is no key to open, and the page is not left busy.
        val opened = AtomicInteger()
        val keys = FakeKeys()
        val secrets = keySecrets(object : SshKeyTool by keys {
            override fun decrypt(pem: String, passphrase: String?, pemOut: Array<String?>): Int {
                opened.incrementAndGet()
                return keys.decrypt(pem, passphrase, pemOut)
            }
        })
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                dispatchResult(requestCode, Uri.parse("content://no.such.provider/key"))
            }
        }
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        lateinit var form: KeyForm
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                VeloTheme(UiSize.Medium) {
                    val own = rememberSettingsSession()
                    form = own.slot(KeyFormSlot) { KeyForm() }
                    CompositionLocalProvider(LocalSettingsSession provides own) { Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) } }
                }
            }
        }
        // The import action appears only after the key list has finished loading on Dispatchers.IO.
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("ssh-import-key-button").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ssh-import-key-button").performScrollTo().performClick()
        waitMainUntil { form.problem != null }
        waitMainUntil { !form.busy }
        compose.runOnIdle {
            assertEquals(SshSecrets.NOT_A_KEY, form.problem?.text)
            assertNull(form.locked)
            assertEquals(0, opened.get())
        }
    }

    @Test fun aSecondChangeAskedBeforeThePageIsDrawnBusyIsNotRun() {
        // The passphrase dialog's Import button and the keyboard's Done reach the same callback before the page is drawn again.
        val gate = CountDownLatch(1)
        val opened = AtomicInteger()
        val keys = FakeKeys()
        val secrets = keySecrets(object : SshKeyTool by keys {
            override fun decrypt(pem: String, passphrase: String?, pemOut: Array<String?>): Int {
                opened.incrementAndGet()
                gate.await(10, TimeUnit.SECONDS)
                return keys.decrypt(pem, passphrase, pemOut)
            }
        })
        lateinit var form: KeyForm
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                val own = rememberSettingsSession()
                form = own.slot(KeyFormSlot) { KeyForm() }
                CompositionLocalProvider(LocalSettingsSession provides own) { Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) } }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { form.locked = keyFile(1) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("pw")
        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode()
        val button = compose.onNodeWithText("Import").fetchSemanticsNode()
        compose.runOnUiThread {
            field.config[SemanticsActions.OnImeAction].action?.invoke()
            button.config[SemanticsActions.OnClick].action?.invoke()
        }
        gate.countDown()
        waitMainUntil { !form.busy }
        Thread.sleep(500)
        compose.waitForIdle()
        assertEquals(1, opened.get())
        assertFalse(form.busy)
    }

    /** The bounds of the node [tag] in the unmerged tree. */
    private fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun assertNear(message: String, expected: Dp, actual: Dp) = assertTrue("$message: $expected expected, $actual found", abs(expected.value - actual.value) < 0.6f)

    @Test fun thePhoneKeyStaysOnItsBlackBlockInLight() {
        // The public key is set as the terminal shows it, light ink on black, whatever the app's appearance (#1113).
        val secrets = keySecrets().apply { importKey(keyFile(1), null) }
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium, colors = VeloPalettes.light) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) }
                }
            }
        }
        // The phone key's card appears only after the key list has been read on Dispatchers.IO (#1283).
        waitMainUntil { compose.onAllNodesWithTag("ssh-public-key", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val key = compose.onNodeWithTag("ssh-public-key", useUnmergedTree = true).performScrollTo().captureToImage().toPixelMap().buffer
        val fill = key.toList().groupingBy { it }.eachCount().maxBy { it.value }.key
        assertEquals(VeloPalettes.dark.backdrop.surface.toArgb(), fill)
    }

    @Test fun anEmptyCopyNoteAddsNoSpaceUnderThePhoneKeysButtonsOrBesideAnAddress() {
        val secrets = keySecrets().apply { importKey(keyFile(1), null) }
        var gap = Dp.Unspecified
        compose.setContent {
            CompositionLocalProvider(LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                VeloTheme(UiSize.Medium) {
                    gap = VeloTheme.space.s8
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        SshKeySettings(secrets)
                        TailnetLockBlock("nodekey:abc", "rotkey:def")
                        val fake = remember { FakeSettingsHost(ApplicationProvider.getApplicationContext()).apply { tailnetState = TailnetState.Running("phone", listOf("100.64.0.7")) } }
                        DeviceSettings(fake)
                    }
                }
            }
        }
        compose.waitForIdle()
        // The phone key's card appears only after the key list has been read on Dispatchers.IO (#1283).
        waitMainUntil { compose.onAllNodesWithTag("ssh-share-key", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        // Under the phone key's Copy and Share buttons the card's own spacing is not added for a note that says nothing.
        compose.onNodeWithTag("ssh-share-key", useUnmergedTree = true).performScrollTo()
        assertNear("phone key note", bounds("ssh-share-key").bottom, bounds("ssh-phone-key-copied").top)
        // Nor under the imported key's fingerprint, nor under the lock command's button.
        assertNear("imported key note", bounds("ssh-imported-key-fingerprint-2").bottom, bounds("ssh-imported-key-copied-2").top)
        assertNear("lock command note", bounds("tailscale-locked-out-copy").bottom, bounds("tailscale-locked-out-copied").top)
        // Beside the address: one gap between its text and the button, not two.
        compose.onNodeWithTag("tailscale-address-ipv4-copy").performScrollTo()
        assertNear("address gap", gap, bounds("tailscale-address-ipv4-copy").left - bounds("tailscale-address-ipv4-value").right)

        // The note speaks: the spacing comes back, for that note only.
        compose.onNodeWithTag("ssh-copy-key", useUnmergedTree = true).performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(bounds("ssh-phone-key-copied").top > bounds("ssh-share-key").bottom + 1.dp)
        compose.onNodeWithTag("tailscale-locked-out-copy").performScrollTo().performClick()
        compose.waitForIdle()
        assertNear("lock command note shown", gap, bounds("tailscale-locked-out-copied").top - bounds("tailscale-locked-out-copy").bottom)
        compose.onNodeWithTag("tailscale-address-ipv4-copy").performScrollTo().performClick()
        compose.waitForIdle()
        assertNear("address gap shown", gap, bounds("tailscale-address-ipv4-copy").left - bounds("tailscale-address-ipv4-copied").right)
    }
}
