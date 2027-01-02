package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.SshKeyTool
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.FailureReason
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.awaitHostKeyRow
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.ShownSetting
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.shownSetting
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A settings page opened at one of its settings ([SettingsRoute.setting], as a `rex://settings/…` link asks, #860) on
 * the folded screen, where the page scrolls: the page comes up with that row in view. A page opened at its top comes
 * up there, and the row is below what the screen shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi")
class SettingsShownSettingTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    /** Appearance, opened at the row [setting] names, or at its top when null. */
    private fun show(setting: String?) {
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            val layer = OverlayLayer()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                    LocalReorderRules provides FakeReorderRules(),
                ) {
                    OverlayLayerBox(layer, Modifier.fillMaxSize().background(Color.Black)) {
                        SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Workspace, setting = setting))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun aPageOpenedAtASettingComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-style")
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtTheCursorsThicknessComesUpWithItsRowInView() {
        show(setting = "appearance-cursor-thickness")
        compose.onNodeWithTag("appearance-cursor-thickness-row", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aPageOpenedAtItsTopComesUpThere() {
        show(setting = null)
        compose.onNodeWithTag("appearance-size-row", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("appearance-cursor-style-row", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w393dp-h852dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun everyFindShowsItsSettingOnTheCover() = followFinds()

    @Test @Config(qualifiers = "w900dp-h760dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun everyFindShowsItsSettingBesideTheSearch() = followFinds()

    @Test @Config(qualifiers = "w393dp-h852dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun delayedSecurityRowsDoNotDisplaceAutomationOnTheCover() = delayedSecurity()

    @Test @Config(qualifiers = "w900dp-h760dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun delayedSecurityRowsDoNotDisplaceAutomationInTheSheet() = delayedSecurity()

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun unavailableKeysShowTheReasonForTheMissingImportAction() = failedKeySearch(importKey = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun unreadableSshDetailsShowTheReasonForTheMissingHostKey() = failedKeySearch(importKey = false)

    private fun failedKeySearch(importKey: Boolean) {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val words = if (importKey) "키 가져오기" else "호스트 키"
        val target = if (importKey) "ssh-import-key" else "remote-details-host-key"
        val reason = if (importKey) hasContentDescription(KEYS_UNAVAILABLE) else hasText(SSH_DETAILS_UNREAD)
        val release = CountDownLatch(1)
        fun unavailable(): Nothing {
            assertTrue(release.await(10, TimeUnit.SECONDS))
            error("unavailable")
        }
        lateinit var session: SettingsSession
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            fake = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(lab)
                    readSsh = { unavailable() }
                }
            }
            val host = remember {
                object : SettingsHost by fake {
                    override val io = kotlinx.coroutines.Dispatchers.IO
                    override val sshSecrets = SshSecrets(FakePrefs(), FakeSealer(), object : SshKeyTool by FakeKeys() {
                        override fun generate(comment: String) = unavailable()
                    })
                }
            }
            session = rememberSettingsSession()
            SettingsShellFrame(host, fake, FoldedWidth, session, height = 420)
        }
        compose.runOnIdle { session.query = words }
        val hit = searchSettings(words, fake.settings, fake.saved, fake.tailnetState).single { it.route.setting == target }
        try {
            compose.onNodeWithTag("settings-search-hit-${hit.key}").performScrollTo().performClick()
            compose.mainClock.advanceTimeBy(4_000)
            compose.onNode(reason, true).assertDoesNotExist()
            assertEquals("consumed while loading", target, session.shown.tag)
        } finally {
            release.countDown()
        }
        compose.waitUntil(5_000) { compose.onAllNodes(reason, true).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(4_000)
        compose.waitForIdle()
        if (importKey) {
            compose.onNodeWithTag("ssh-import-key-button").assertDoesNotExist()
            compose.onNodeWithTag("ssh-replace-key-button").assertExists()
        } else {
            assertEquals(lab.id, session.remoteId)
            compose.onNode(hasContentDescription(SshDetail.HostKey.forgetDescription)).assertDoesNotExist()
        }
        compose.onNode(reason, true).assertIsDisplayed()
        assertNull(session.shown.tag)
    }

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun importSearchWaitsForTheResumedReadToSucceed() = retryKeySearch(importKey = true, succeeds = true)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun importSearchWaitsForTheResumedReadToFail() = retryKeySearch(importKey = true, succeeds = false)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun hostKeySearchWaitsForTheChangedHostToLoad() = retryKeySearch(importKey = false, succeeds = true)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun hostKeySearchWaitsForTheChangedHostToFail() = retryKeySearch(importKey = false, succeeds = false)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aRepeatedHostKeySearchStillWaitsForTheNewHostAfterADrag() =
        retryKeySearch(importKey = false, succeeds = true, previousHostKey = true, drag = true)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aPreviousHostsKeyCannotAnswerASearchWhenTheJumpHostReadFails() =
        retryKeySearch(importKey = false, succeeds = false, previousHostKey = true)

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun tabStartsSearchWaitsForTheChangedHostAfterAnUnreadableLogin() =
        retryAutomation("새 탭 시작 명령", "remote-details-tab-starts")

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun openLinksSearchWaitsForTheChangedHostAfterAnUnreadableLogin() =
        retryAutomation("Rex의 링크와 질문", "remote-details-open-links")

    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun scrollingDuringTheChangedHostsReadCancelsTheAutomationSearch() =
        retryAutomation("새 탭 시작 명령", "remote-details-tab-starts") { performTouchInput { swipeUp() } }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test @Config(qualifiers = "w900dp-h640dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aWheelDuringTheChangedHostsReadCancelsTheAutomationSearch() =
        retryAutomation("Rex의 링크와 질문", "remote-details-open-links") { performMouseInput { moveTo(center); scroll(3f) } }

    private fun retryAutomation(words: String, target: String, cancel: (SemanticsNodeInteraction.() -> Unit)? = null) {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val retry = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(lab)
                    val kept = readSsh
                    readSsh = { url ->
                        if (!retry.get()) error("first read failed")
                        started.countDown()
                        assertTrue(release.await(10, TimeUnit.SECONDS))
                        kept(url)
                    }
                }
            }
            session = rememberSettingsSession(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id))
            SettingsShellFrame(host, host, UnfoldedWidth, session, height = 640)
        }
        try {
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(SSH_DETAILS_UNREAD), true).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                retry.set(true)
                ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example")
            }
            compose.waitForIdle()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            compose.searchInput().performTextInput(words)
            val hit = searchSettings(words, host.settings, host.saved, host.tailnetState).single { it.route.setting == target }
            compose.onNodeWithTag("settings-search-hit-${hit.key}").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(target, session.shown.tag) }
            if (cancel != null) {
                compose.onNodeWithTag("remote-details-content", true).cancel()
                compose.runOnIdle { assertNull(session.shown.tag) }
            }
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertEquals("during retry", if (cancel != null) null else target, session.shown.tag) }
            release.countDown()
            compose.awaitHostKeyRow()
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertNull(session.shown.tag) }
            if (cancel == null) {
                val row = assertVisible(target).fetchSemanticsNode()
                assertEquals("$target clipped", row.size.height.toFloat(), row.boundsInRoot.height, 1f)
            }
        } finally {
            release.countDown()
            compose.runOnIdle { ConnectionEnds.forget(lab.url) }
        }
    }

    private fun retryKeySearch(importKey: Boolean, succeeds: Boolean, previousHostKey: Boolean = false, drag: Boolean = false) {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val words = if (importKey) "키 가져오기" else "호스트 키"
        val target = if (importKey) "ssh-import-key" else "remote-details-host-key"
        val reason = if (importKey) hasContentDescription(KEYS_UNAVAILABLE) else hasText(SSH_DETAILS_UNREAD)
        val retry = AtomicBoolean(false)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun read() {
            if (!retry.get()) {
                if (previousHostKey) return
                error("first read failed")
            }
            started.countDown()
            assertTrue(release.await(10, TimeUnit.SECONDS))
            if (!succeeds) error("retry failed")
        }
        lateinit var session: SettingsSession
        lateinit var fake: FakeSettingsHost
        lateinit var life: LifecycleRegistry
        compose.setContent {
            life = LocalLifecycleOwner.current.lifecycle as LifecycleRegistry
            val context = LocalContext.current
            fake = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(lab)
                    val kept = readSsh
                    readSsh = { url ->
                        read()
                        kept(url)
                    }
                }
            }
            val host = remember {
                val keys = FakeKeys()
                object : SettingsHost by fake {
                    override val io = kotlinx.coroutines.Dispatchers.IO
                    override val sshSecrets = SshSecrets(FakePrefs(), FakeSealer(), object : SshKeyTool by keys {
                        override fun generate(comment: String): Pair<String, String> {
                            read()
                            return keys.generate(comment)
                        }
                    })
                }
            }
            session = rememberSettingsSession()
            SettingsShellFrame(host, fake, UnfoldedWidth, session, height = 640)
        }
        compose.searchInput().performTextInput(words)
        val hit = searchSettings(words, fake.settings, fake.saved, fake.tailnetState).single { it.route.setting == target }
        val result = compose.onNodeWithTag("settings-search-hit-${hit.key}")
        val forget = compose.onNode(hasContentDescription(SshDetail.HostKey.forgetDescription))
        try {
            result.performScrollTo().performClick()
            val first = if (previousHostKey) hasText("lab.example:22 · ED25519") else reason
            compose.waitUntil(5_000) { compose.onAllNodes(first, true).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertNull(session.shown.tag) }
            val previous = session.shown
            retry.set(true)
            if (importKey) {
                compose.runOnIdle { life.currentState = Lifecycle.State.STARTED }
                compose.runOnIdle { life.currentState = Lifecycle.State.RESUMED }
            } else {
                compose.runOnIdle { ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example") }
            }
            compose.waitForIdle()
            assertTrue("retry did not start", started.await(5, TimeUnit.SECONDS))
            result.performClick()
            assertNotSame(previous, session.shown)
            if (drag) compose.onNodeWithTag("remote-details-content", true).performTouchInput { swipeUp() }
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertEquals("previous read took the new search", target, session.shown.pendingTag) }
            if (importKey) {
                compose.onNode(reason, true).assertExists()
                compose.onNodeWithTag("ssh-replace-key-button").assertIsNotEnabled()
            } else {
                compose.onNode(reason, true).assertDoesNotExist()
                compose.onNode(hasText("lab.example:22 · ED25519"), true).assertDoesNotExist()
                forget.assertDoesNotExist()
            }
            compose.onNodeWithTag("ssh-import-key-button").assertDoesNotExist()
            release.countDown()
            val destination = when {
                !succeeds -> reason
                importKey -> hasTestTag("ssh-import-key-button")
                else -> hasText("jump.example:22 · ED25519")
            }
            // On a second failure the old message never leaves the page. Wait for this jump too.
            compose.waitUntil(5_000) {
                compose.onAllNodes(destination, true).fetchSemanticsNodes().isNotEmpty() && session.shown.pendingTag == null
            }
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertNull(session.shown.tag) }
            compose.onNode(destination, true).assertIsDisplayed()
            if (succeeds) {
                assertVisible(target)
                compose.onNode(reason, true).assertDoesNotExist()
            } else {
                compose.onNodeWithTag("ssh-import-key-button").assertDoesNotExist()
                forget.assertDoesNotExist()
            }
            if (importKey) compose.onNodeWithTag("ssh-replace-key-button").assertIsEnabled()
            else assertEquals(lab.id, session.remoteId)
        } finally {
            release.countDown()
            if (!importKey) compose.runOnIdle { ConnectionEnds.forget(lab.url) }
        }
    }

    // A refresh leaves the previous Host key row on screen. Only its address identifies the completed read.
    private fun awaitKeyFor(host: String) {
        val key = hasText("$host:22 · ED25519")
        compose.waitUntil(5_000) { compose.onAllNodes(key, true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    // Count actual child requests, even when the row would already fit. No input or change in
    // scroll position is needed to distinguish a repeated jump from a continuing highlight.
    private class Receiver(var record: () -> Unit) : Modifier.Node(), BringIntoViewModifierNode {
        override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) = record()
    }

    private data class CountRequests(val record: () -> Unit) : ModifierNodeElement<Receiver>() {
        override fun create() = Receiver(record)
        override fun update(node: Receiver) { node.record = record }
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aHostKeyJumpIsConsumedOnceWithoutInput() = countJumps("remote-details-host-key")

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun anOpenLinksJumpIsConsumedOnceWithoutInput() = countJumps("remote-details-open-links")

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aTabStartsJumpIsConsumedOnceWithoutInput() = countJumps("remote-details-tab-starts")

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aCompletedTextStyleJumpDoesNotReopenTheTopOfTheFontList() = reattachFonts("font-slot")

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aCompletedImportFontJumpDoesNotReopenTheTopOfTheFontList() = reattachFonts("font-import-button")

    private fun reattachFonts(target: String) {
        lateinit var session: SettingsSession
        val route = settingRoute(target)
        val attached = mutableStateOf(true)
        compose.setContent {
            val context = LocalContext.current
            val host = remember { FakeSettingsHost(context) }
            session = rememberSettingsSession(route)
            val holder = rememberSaveableStateHolder()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalSettingsSession provides session, LocalShownSetting provides session.shown) {
                    OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                        if (attached.value) holder.SaveableStateProvider("font") {
                            TerminalFontSettings(host, Modifier.requiredSize(393.dp, 300.dp))
                        }
                    }
                }
            }
        }
        val list = compose.onNodeWithTag("font-picker-content")
        assertVisible(target)
        assertNull(session.shown.pendingTag)
        val first = list.axis().value()
        list.performScrollToIndex(1)
        val moved = list.axis().value()
        assertTrue(moved > first)
        compose.runOnIdle { attached.value = false }
        list.assertDoesNotExist()
        compose.runOnIdle { attached.value = true }
        assertEquals(moved, list.axis().value(), 0.01f)
        compose.runOnIdle { session.go(route) }
        assertVisible(target)
        assertTrue(list.axis().value() < moved)
    }

    @Test fun everySearchRowCanBeReplacedWithoutRepeatingACompletedJump() {
        // Include the fallback rows as well as the normal ones. In particular Control server
        // can move its mark to another row.
        val settings = Settings(FakePrefs())
        val tags = SettingsCatalog.flatMap {
            listOfNotNull(it.tag, it.needs(settings, TailnetState.Off)?.tag)
        }.distinct()
        var calls = 0
        val replaced = mutableStateOf(false)
        val request = mutableStateOf(ShownSetting(null))
        compose.setContent {
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalShownSetting provides request.value) {
                    Box(CountRequests { calls++ }) {
                        key(replaced.value) { Box(Modifier.fillMaxSize().shownSetting(request.value.tag)) }
                    }
                }
            }
        }
        val wrong = mutableMapOf<String, List<Int>>()
        for (tag in tags) {
            val counts = mutableListOf<Int>()
            compose.runOnIdle { calls = 0; request.value = ShownSetting(tag) }
            compose.runOnIdle {
                counts += calls
                assertNull(tag, request.value.pendingTag)
                replaced.value = !replaced.value
            }
            compose.runOnIdle { counts += calls; request.value = ShownSetting(tag) }
            compose.runOnIdle { counts += calls }
            if (counts != listOf(1, 1, 2)) wrong[tag] = counts
        }
        assertTrue("first, replacement, reselect: $wrong", wrong.isEmpty())
    }

    @Test fun anImportJumpIsConsumedOnceWithoutInput() = countKeyJumps("ssh-import-key")

    @Test fun aReplaceJumpIsConsumedOnceEvenWhenTheRetryAlsoFails() = countKeyJumps("ssh-replace-key", unavailable = true)

    private fun countKeyJumps(target: String, unavailable: Boolean = false) {
        val route = settingRoute(target)
        val attached = mutableStateOf(true)
        val keys = if (!unavailable) FakeKeys() else object : SshKeyTool by FakeKeys() {
            override fun generate(comment: String): Pair<String, String> = error("unavailable")
        }
        val secrets = SshSecrets(FakePrefs(), FakeSealer(), keys)
        var calls = 0
        lateinit var session: SettingsSession
        compose.setContent {
            session = rememberSettingsSession(route)
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalSettingsSession provides session, LocalShownSetting provides session.shown) {
                    Box(CountRequests { calls++ }) {
                        if (attached.value) SshKeySettings(secrets, kotlinx.coroutines.Dispatchers.Unconfined)
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(target, session.shown.tag)
        assertNull(session.shown.pendingTag)
        val counts = mutableListOf(calls)
        compose.runOnIdle { session.slot(KeyFormSlot) { KeyForm() }.reads++ }
        compose.runOnIdle { counts += calls; attached.value = false }
        compose.onNodeWithTag("$target-button").assertDoesNotExist()
        compose.runOnIdle { attached.value = true }
        compose.onNodeWithTag("$target-button").assertExists()
        compose.runOnIdle { counts += calls; session.go(route) }
        compose.runOnIdle { counts += calls }
        assertEquals("first, refresh, reattach, select again", listOf(1, 1, 1, 2), counts)
    }

    private fun countJumps(target: String) {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val route = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id, setting = target)
        val attached = mutableStateOf(true)
        var calls = 0
        lateinit var session: SettingsSession
        compose.setContent {
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context).apply { saved = listOf(lab) } }
            val host = remember {
                object : SettingsHost by fake {
                    @Composable override fun RemoteDetails(remote: Remote, onDismiss: () -> Unit) {
                        Box(CountRequests { calls++ }) {
                            if (attached.value) fake.RemoteDetails(remote, onDismiss)
                        }
                    }
                }
            }
            session = rememberSettingsSession(route.copy(setting = null))
            SettingsShellFrame(host, fake, FoldedWidth, session)
        }
        awaitKeyFor("lab.example")
        compose.runOnIdle { session.go(route) }
        compose.waitForIdle()
        val first = session.shown
        val counts = mutableListOf(calls)
        assertNull(first.pendingTag)
        assertEquals(target, first.tag)
        try {
            compose.runOnIdle { ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example") }
            awaitKeyFor("jump.example")
            counts += calls
            // Our receiver absorbs the reveal. Reattaching the group must not restart a
            // separate scroll to compensate for the security rows arriving a second time.
            val before = pageScroll("remote-details-content").axis().value()
            compose.runOnIdle { attached.value = false }
            compose.onNodeWithTag("remote-details-content", true).assertDoesNotExist()
            compose.runOnIdle { attached.value = true }
            awaitKeyFor("jump.example")
            assertEquals("restarted an old anchor", before, pageScroll("remote-details-content").axis().value(), 1f)
            counts += calls
            compose.runOnIdle { session.go(route) }
            compose.waitForIdle()
            assertNotSame(first, session.shown)
            counts += calls
            assertEquals("first, refresh, reattach, select again", listOf(1, 1, 1, 2), counts)
            assertNull(session.shown.pendingTag)
            compose.mainClock.advanceTimeBy(4_000)
            compose.runOnIdle { assertNull(session.shown.tag) }
        } finally {
            compose.runOnIdle { ConnectionEnds.forget(lab.url) }
        }
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun draggingDuringAHostKeyRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("호스트 키", "remote-details-host-key", Move.Drag)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun wheelingDuringAHostKeyRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("호스트 키", "remote-details-host-key", Move.Wheel)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingDuringAHostKeyRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("호스트 키", "remote-details-host-key", Move.PageUp)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingDuringATabStartsRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.PageUp)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingDuringAnOpenLinksRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("Rex의 링크와 질문", "remote-details-open-links", Move.PageUp)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingDownDuringAHostKeyRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("호스트 키", "remote-details-host-key", Move.PageDown)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun focusingAnotherRowReleasesAutomationEvenWhenNewSecurityRowsArrive() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.Focus, firstReadFails = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun wheelingDuringAnOpenLinksRefreshKeepsThePageWhereTheUserLeftIt() =
        keepPosition("Rex의 링크와 질문", "remote-details-open-links", Move.Wheel)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingUpCancelsAnOpenLinksJumpSelectedDuringARefresh() =
        keepPosition("Rex의 링크와 질문", "remote-details-open-links", Move.PageUp, selectDuringRead = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingUpCancelsATabStartsJumpSelectedDuringARefresh() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.PageUp, selectDuringRead = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingDownCancelsATabStartsJumpSelectedDuringARefresh() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.PageDown, selectDuringRead = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aScreenReaderScrollCancelsAPendingAutomationJump() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.Accessibility, selectDuringRead = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aScreenReaderScrollReleasesAutomationEvenWhenNewSecurityRowsArrive() =
        keepPosition("새 탭 시작 명령", "remote-details-tab-starts", Move.Accessibility, firstReadFails = true)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun movingFocusOffScreenCancelsAPendingAutomationJump() =
        keepPosition("Rex의 링크와 질문", "remote-details-open-links", Move.Focus, selectDuringRead = true)

    private enum class Move { Drag, Wheel, PageUp, PageDown, Focus, Accessibility }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun keepPosition(words: String, target: String, move: Move, firstReadFails: Boolean = false, selectDuringRead: Boolean = false) {
        lateinit var inputMode: InputModeManager
        val fail = AtomicBoolean(firstReadFails)
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            inputMode = LocalInputModeManager.current
            val context = LocalContext.current
            host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(lab)
                    val kept = readSsh
                    readSsh = { url ->
                        if (fail.getAndSet(false)) error("first read failed")
                        if (url != lab.url) {
                            started.countDown()
                            assertTrue(release.await(10, TimeUnit.SECONDS))
                        }
                        kept(url)
                    }
                }
            }
            session = rememberSettingsSession()
            SettingsShellFrame(host, host, FoldedWidth, session, height = 360)
        }
        compose.searchInput().performTextInput(words)
        val hit = searchSettings(words, host.settings, host.saved, host.tailnetState).single { it.route.setting == target }
        compose.onNodeWithTag("settings-search-hit-${hit.key}").performScrollTo().performClick()
        if (firstReadFails) {
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(SSH_DETAILS_UNREAD), true).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
        } else compose.awaitHostKeyRow()
        val scroll = pageScroll("remote-details-content")
        fun offset() = scroll.axis().value()
        val row = assertVisible(target)
        assertTrue(offset() > 0f)
        assertNull(session.shown.pendingTag)
        if (move == Move.Drag) {
            row.performTouchInput { click() }
            compose.runOnIdle { assertEquals("a tap is not a drag", target, session.shown.tag) }
        }
        try {
            compose.runOnIdle { ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example") }
            compose.waitForIdle()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val start = offset()
            // Focus first so paging has to cancel the new request on its own.
            val advanced = compose.onNodeWithTag("remote-details-advanced-row")
            if (move == Move.PageUp || move == Move.PageDown) {
                compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
                advanced.requestFocus().assertIsFocused()
            }
            if (selectDuringRead) {
                compose.runOnIdle { session.go(hit.route) }
                compose.waitForIdle()
                if (move == Move.PageUp || move == Move.PageDown) advanced.performKeyInput { pressKey(Key.A) }
                compose.runOnIdle { assertEquals(target, session.shown.pendingTag) }
            }
            val before = offset()
            when (move) {
                Move.Drag -> scroll.performTouchInput { swipeDown() }
                Move.Wheel -> scroll.performMouseInput { moveTo(center); scroll(-8f) }
                Move.Accessibility -> scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -before) }
                Move.Focus -> {
                    compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
                    advanced.requestFocus().assertIsFocused()
                }
                Move.PageUp, Move.PageDown -> advanced.performKeyInput { pressKey(if (move == Move.PageUp) Key.PageUp else Key.PageDown) }
            }
            if (move == Move.Wheel) compose.mainClock.advanceTimeBy(500)
            val moved = offset()
            assertTrue("expected a scroll from $before, got $moved", moved != before)
            if (!selectDuringRead) assertTrue("expected to leave $start", moved != start)
            if (move == Move.Drag) assertEquals(0f, moved, 1f)
            if (selectDuringRead) {
                val saved = with(SettingsSession.Saver) { SaverScope { true }.save(session) }!!
                assertNull("restored a cancelled jump", SettingsSession.Saver.restore(saved)!!.shown.pendingTag)
                assertNull(session.shown.pendingTag)
            } else row.assertIsNotDisplayed()
            if (move == Move.Drag) compose.mainClock.advanceTimeBy(4_000)
            release.countDown()
            awaitKeyFor("jump.example")
            compose.mainClock.advanceTimeBy(4_000)
            assertEquals("refresh repeated the jump", moved, offset(), 1f)
            assertNull(session.shown.tag)
            if (selectDuringRead) {
                val cancelled = session.shown
                compose.runOnIdle { session.go(hit.route) }
                assertVisible(target)
                assertNotSame(cancelled, session.shown)
                assertNull(session.shown.pendingTag)
                compose.mainClock.advanceTimeBy(4_000)
                assertNull(session.shown.tag)
            } else row.assertIsNotDisplayed()
        } finally {
            release.countDown()
            compose.runOnIdle { ConnectionEnds.forget(lab.url) }
        }
    }

    // Use the real page viewport. An attached node can be entirely clipped, even after a successful request.
    private fun fullyVisible(tag: String, scroll: SemanticsNodeInteraction): Float {
        val viewport = scroll.fetchSemanticsNode().boundsInRoot
        val node = assertVisible(tag).fetchSemanticsNode()
        val bounds = node.boundsInRoot.intersect(viewport)
        assertEquals("$tag clipped in $viewport", node.size.height.toFloat(), bounds.height, 1f)
        return bounds.top - viewport.top
    }

    @Test fun controlServerFollowsLoginEarly() = loginAfter(300)
    @Test fun controlServerFollowsLoginBeforeTheFade() = loginAfter(1_900)
    @Test fun controlServerFollowsLoginDuringTheFade() = loginAfter(2_500)
    @Test fun controlServerFinishesScrollingAfterTheMarkExpires() = loginAfter(2_960)
    @Test fun controlServerFollowsTheLastTransferBeforeExpiry() = loginAfter(2_976)
    @Test fun controlServerDoesNotStartATransferOnTheExpiryFrame() = loginAfter(2_992)
    @Test fun controlServerDoesNotStartScrollingOnceTheMarkExpires() = loginAfter(3_024)
    @Test fun controlServerDoesNotFollowLoginAfterTheFade() = loginAfter(3_100)
    @Test fun movingThePageBeforeLoginReleasesControlServer() = loginAfter(300, move = ManualScroll.Before)

    @Test fun customServerFinishesScrollingAfterTheMarkExpires() = loginAfter(2_960, custom = true)
    @Test fun customServerFollowsTheLastTransferBeforeExpiry() = loginAfter(2_976, custom = true)
    @Test fun customServerDoesNotStartATransferOnTheExpiryFrame() = loginAfter(2_992, custom = true)
    @Test fun customServerDoesNotStartScrollingOnceTheMarkExpires() = loginAfter(3_024, custom = true)
    @Test fun movingThePageBeforeSelectingACustomServerReleasesTheMark() = loginAfter(300, move = ManualScroll.Before, custom = true)

    @Test fun manualScrollInterruptsTheLogOutTransfer() = loginAfter(2_960, move = ManualScroll.During)
    @Test fun manualScrollInterruptsTheCustomServerTransfer() = loginAfter(2_960, move = ManualScroll.During, custom = true)

    private enum class ManualScroll { Before, During }

    private fun loginAfter(delay: Long, move: ManualScroll? = null, custom: Boolean = false) {
        val state = mutableStateOf<TailnetState>(if (custom) TailnetState.Off else TailnetState.Starting)
        val target = if (custom) CONTROL_SERVER else "tailscale-log-out"
        val route = settingRoute(CONTROL_SERVER)
        lateinit var session: SettingsSession
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            fake = remember { FakeSettingsHost(context) }
            val host = remember { object : SettingsHost by fake { override val tailnetState get() = state.value } }
            session = rememberSettingsSession(route)
            SettingsShellFrame(host, fake, FoldedWidth, session, height = 360)
        }
        val scroll = pageScroll("tailscale-content")
        fullyVisible(if (custom) "tailscale-advanced" else "tailscale-node", scroll)
        val request = session.shown
        assertNull(request.pendingTag)
        val start = scroll.axis().value()
        if (move == ManualScroll.Before) scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 160f) }
        val before = scroll.axis().value()
        if (move == ManualScroll.Before) assertTrue(before > start)
        // Keep idling from running the entire fade before the login reaches the UI.
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(delay)
        compose.runOnUiThread {
            // Selecting a custom server adds the Field immediately, before sign-in completes.
            if (custom) fake.settings.tailnetControl.select("https://hs.example")
            else {
                state.value = TailnetState.Running("phone", emptyList())
                fake.settings.tailnetControl.signedIn()
            }
        }
        repeat(30) { frame ->
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (delay in 2_960L..2_976L && frame == 5) {
                // The original fade must finish while the new row is still moving.
                assertTrue(scroll.axis().value() > before)
                assertNull(request.tag)
                assertNull(request.pendingTag)
                assertEquals(0f, request.alpha)
                val saved = with(SettingsSession.Saver) { SaverScope { true }.save(session) }!!
                assertNull(SettingsSession.Saver.restore(saved)!!.shown.tag)
                if (move == ManualScroll.During) {
                    scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -1_000f) }
                }
            }
        }
        val after = scroll.axis().value()
        // At 16 ms per frame the new row needs two frames for placement and the
        // request. A change at 2,992 ms would first ask on the 3,024 ms expiry frame.
        val follow = move == null && delay <= 2_976
        val row = compose.onNodeWithTag(if (custom) "$target-row" else "$target-button", true).fetchSemanticsNode()
        assertEquals("$target at $delay ms, $before -> $after", if (follow) row.size.height.toFloat() else 0f,
            row.boundsInRoot.height, 1f)
        if (follow) {
            assertTrue(after > before)
            fullyVisible(target, scroll)
            assertNull(request.pendingTag)
        } else assertEquals(before, after, 1f)
        compose.mainClock.advanceTimeBy(3_200 - delay)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertNull("the transfer extended the mark", request.tag) }
        if (!follow) {
            compose.runOnIdle { session.go(route) }
            fullyVisible(target, scroll)
        }
    }

    @Test fun onlyAChangeOfControlServerRowTransfersTheLiveMark() {
        val state = mutableStateOf<TailnetState>(TailnetState.Off)
        val request = ShownSetting(CONTROL_SERVER)
        var calls = 0
        lateinit var fake: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            fake = remember { FakeSettingsHost(context) }
            val host = remember { object : SettingsHost by fake { override val tailnetState get() = state.value } }
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(LocalShownSetting provides request, LocalPageScroll provides rememberPageScroll(),
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain) {
                    Box(CountRequests { calls++ }) {
                        key(state.value) { DeviceSettings(host) }
                    }
                }
            }
        }
        fun expect(row: ControlServerRow, count: Int, vararg states: TailnetState) {
            for (next in states) {
                compose.runOnIdle { state.value = next }
                compose.runOnIdle {
                    assertEquals(row, controlServerRow(fake.settings, next))
                    assertEquals("$row, $next", count, calls)
                    assertEquals(CONTROL_SERVER, request.tag)
                    assertNull(request.pendingTag)
                }
            }
        }
        val advanced = arrayOf(TailnetState.Off, TailnetState.Error("offline"), TailnetState.LoggedOut,
            TailnetState.NeedsLogin("https://login.example"))
        val node = arrayOf(TailnetState.Starting, TailnetState.NeedsLogs, TailnetState.LockedOut("test"),
            TailnetState.Running("phone", emptyList()))
        expect(ControlServerRow.Advanced, 1, *advanced)
        expect(ControlServerRow.Node, 2, *node)
        val control = fake.settings.tailnetControl
        compose.runOnIdle { control.signedIn() }
        expect(ControlServerRow.LogOut, 3, *advanced, *node)
        compose.runOnIdle { control.signedOut(control.login, control.origin); control.select("https://hs.example") }
        expect(ControlServerRow.Field, 4, *advanced, *node)
        compose.runOnIdle { control.signedIn() }
        expect(ControlServerRow.Field, 4, *advanced, *node)
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun failedRetryKeepsReplaceInTheViewportThroughout() {
        val keys = KeySearch("ssh-replace-key", height = 180)
        keys.completeRead(fail = true)
        val start = keys.offset()
        val top = fullyVisible(keys.target, keys.scroll)
        assertTrue(start > 0f)
        keys.resume()
        val during = keys.offset()
        val button = compose.onNodeWithTag("ssh-replace-key-button", true)
        button.assertIsNotEnabled()
        val retryTop = fullyVisible(keys.target, keys.scroll)
        compose.mainClock.advanceTimeBy(4_000)
        keys.completeRead(fail = true)
        assertEquals("Replace during retry, $start -> $during -> ${keys.offset()}", start, during, 1f)
        assertEquals(start, keys.offset(), 1f)
        button.assertIsEnabled()
        assertEquals(top, fullyVisible(keys.target, keys.scroll), 1f)
        assertEquals(top, retryTop, 1f)
    }

    // Only the readiness flag changes. No SSH pool starts and FakeSettingsHost supplies both records.
    @org.robolectric.annotation.Implements(io.github.yhzion.velo.AppController::class)
    class PoolReadiness {
        companion object { val ready = mutableStateOf(false) }
        @org.robolectric.annotation.Implementation fun getSshPoolReady() = ready.value
    }

    @Test @Config(shadows = [ShadowVeloCore::class, PoolReadiness::class], instrumentedPackages = [CorePackage])
    fun movingDuringASameHostReadCancelsANewHostKeyJump() = refreshHostKey(Refresh.MoveAfterSelection)

    @Test @Config(shadows = [ShadowVeloCore::class, PoolReadiness::class], instrumentedPackages = [CorePackage])
    fun anUninterruptedHostKeyJumpWaitsForTheSameHostRead() = refreshHostKey(Refresh.NoMovement)

    @Test @Config(shadows = [ShadowVeloCore::class, PoolReadiness::class], instrumentedPackages = [CorePackage])
    fun aNewHostKeySelectionAfterScrollingStillWaitsForTheSameHostRead() = refreshHostKey(Refresh.MoveBeforeSelection)

    @Test @Config(shadows = [ShadowVeloCore::class, PoolReadiness::class], instrumentedPackages = [CorePackage])
    fun aCompletedHostKeyJumpDoesNotRepeatWhenThePoolBecomesReady() = refreshHostKey(Refresh.NoSelection)

    @Test @Config(shadows = [ShadowVeloCore::class, PoolReadiness::class], instrumentedPackages = [CorePackage])
    fun scrollingWithNoPreviousHostKeyRowStillWaitsForTheFirstUsableRead() = refreshHostKey(Refresh.NoPreviousRow)

    private enum class Refresh { NoMovement, MoveBeforeSelection, MoveAfterSelection, NoSelection, NoPreviousRow }

    private fun refreshHostKey(action: Refresh) {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val target = "remote-details-host-key"
        val route = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id, setting = target)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        lateinit var session: SettingsSession
        PoolReadiness.ready.value = false
        compose.setContent {
            val context = LocalContext.current
            val host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(lab)
                    val kept = readSsh
                    readSsh = { url ->
                        if (PoolReadiness.ready.value) {
                            started.countDown()
                            assertTrue(release.await(10, TimeUnit.SECONDS))
                            kept(url)?.copy(password = true)
                        } else if (action == Refresh.NoPreviousRow) error("first read failed") else kept(url)
                    }
                }
            }
            session = rememberSettingsSession(route)
            SettingsShellFrame(host, host, FoldedWidth, session, height = 360)
        }
        try {
            val scroll = pageScroll("remote-details-content")
            val hadRow = action != Refresh.NoPreviousRow
            if (hadRow) {
                awaitKeyFor("lab.example")
                fullyVisible(target, scroll)
            } else {
                compose.waitUntil(5_000) { compose.onAllNodes(hasText(SSH_DETAILS_UNREAD), true).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(hasText(SSH_DETAILS_UNREAD), true).assertIsDisplayed()
            }
            val start = scroll.axis().value()
            assertTrue(start > 0f)
            compose.runOnIdle { PoolReadiness.ready.value = true }
            compose.waitForIdle()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            fun scrollUp() = scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -start) }
            val alreadyMoved = action == Refresh.MoveBeforeSelection
            if (alreadyMoved) scrollUp()
            if (action != Refresh.NoSelection) compose.runOnIdle { session.go(route) }
            compose.mainClock.advanceTimeBy(4_000)
            assertEquals(target.takeUnless { action == Refresh.NoSelection }, session.shown.pendingTag)
            assertEquals(if (alreadyMoved) 0f else start, scroll.axis().value(), 1f)
            if (hadRow && !alreadyMoved) fullyVisible(target, scroll)
            val keepPosition = action == Refresh.MoveAfterSelection || action == Refresh.NoSelection
            if (keepPosition || !hadRow) scrollUp()
            val moved = scroll.axis().value()
            if (action != Refresh.NoMovement) assertTrue(moved < start)
            val saved = with(SettingsSession.Saver) { SaverScope { true }.save(session) }!!
            val pending = SettingsSession.Saver.restore(saved)!!.shown.pendingTag
            release.countDown()
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(PASSWORD_SAVED), true).fetchSemanticsNodes().isNotEmpty() }
            val after = scroll.axis().value()
            if (keepPosition) {
                assertEquals("Host key $start -> $moved -> $after, restored=$pending", moved, after, 1f)
                assertNull(pending)
                compose.onNode(hasText("Host key"), true).assertIsNotDisplayed()
                compose.runOnIdle { session.go(route) }
            } else {
                assertEquals(target, pending)
                if (hadRow) assertEquals(start, after, 1f) else assertTrue(after > moved)
            }
            fullyVisible(target, scroll)
            assertNull(session.shown.pendingTag)
        } finally {
            release.countDown()
        }
    }

    private fun pageScroll(content: String) = compose.onNode(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag(content)),
    )

    private fun SemanticsNodeInteraction.axis() = fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aShorterPageWhileRetryingDoesNotReleaseTheAutomationAnchor() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val target = "remote-details-tab-starts"
        val route = SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id)
        val retry = AtomicBoolean(false)
        val release = CountDownLatch(1)
        lateinit var session: SettingsSession
        // Both attempts have the same diagnostics. Only the error above Automation disappears.
        ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://prev.example")
        try {
            compose.setContent {
                val context = LocalContext.current
                val host = remember {
                    FakeSettingsHost(context).apply {
                        saved = listOf(lab)
                        val kept = readSsh
                        readSsh = { url ->
                            if (!retry.get()) error("unavailable")
                            assertTrue(release.await(10, TimeUnit.SECONDS))
                            val socket = "/home/example/.local/state/velo/remote/connection-to-the-development-server/session/server.sock"
                            kept(url)?.copy(remembered = """{"socket":"$socket"}""", password = true)
                        }
                    }
                }
                session = rememberSettingsSession(route)
                SettingsShellFrame(host, host, FoldedWidth, session, height = 480)
            }
            compose.waitUntil(5_000) { compose.onAllNodes(hasText(SSH_DETAILS_UNREAD), true).fetchSemanticsNodes().isNotEmpty() }
            val scroll = pageScroll("remote-details-content")
            val bottom = scroll.axis().maxValue()
            scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, bottom * 2) }
            compose.runOnIdle { session.go(route.copy(setting = target)) }
            val row = compose.onNode(hasText("New Tab with…"))
            val top = row.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            assertNull(session.shown.pendingTag)
            assertEquals(bottom, scroll.axis().value(), 1f)
            compose.runOnIdle {
                retry.set(true)
                ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example")
            }
            compose.onNode(hasText(SSH_DETAILS_UNREAD), true).assertDoesNotExist()
            val clamped = scroll.axis().maxValue()
            assertTrue("page did not shrink", clamped < bottom)
            assertEquals(clamped, scroll.axis().value(), 1f)
            assertEquals(target, session.shown.tag)
            release.countDown()
            awaitKeyFor("jump.example")
            val after = row.assertIsDisplayed().fetchSemanticsNode()
            assertEquals("clipped after retry", after.size.height.toFloat(), after.boundsInRoot.height, 1f)
            assertEquals("displaced after retry", top, after.boundsInRoot.top, 1f)
        } finally {
            release.countDown()
            compose.runOnIdle { ConnectionEnds.forget(lab.url) }
        }
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun refreshingAReadyKeyListDoesNotRepeatAnImportJump() {
        val reads = ArrayDeque<Runnable>()
        val route = settingRoute("ssh-import-key")
        lateinit var session: SettingsSession
        lateinit var inputMode: InputModeManager
        compose.setContent {
            inputMode = LocalInputModeManager.current
            val context = LocalContext.current
            val fake = remember { FakeSettingsHost(context) }
            val host = remember {
                object : SettingsHost by fake {
                    override val io = Executor { reads.addLast(it) }.asCoroutineDispatcher()
                }
            }
            session = rememberSettingsSession(route)
            SettingsShellFrame(host, fake, FoldedWidth, session, height = 360)
        }
        fun completeRead() {
            compose.runOnIdle { reads.removeFirst().run() }
            compose.waitForIdle()
        }
        completeRead()
        val row = assertVisible("ssh-import-key")
        val scroll = pageScroll("ssh-content")
        val first = session.shown
        assertNull(first.pendingTag)
        compose.runOnIdle { inputMode.requestInputMode(InputMode.Keyboard) }
        row.requestFocus().assertIsFocused()
        val before = scroll.axis().value()
        val form = session.slot(KeyFormSlot) { KeyForm() }
        compose.runOnIdle { form.reads++ }
        row.performKeyInput { pressKey(Key.PageUp) }
        val moved = scroll.axis().value()
        assertTrue(moved < before)
        row.assertIsNotDisplayed()
        completeRead()
        assertEquals("replayed Import", moved, scroll.axis().value(), 1f)
        row.assertIsNotDisplayed()
        // The next selection must wait even though the previous list is still on screen.
        compose.runOnIdle { form.reads++ }
        compose.runOnIdle { session.go(route) }
        row.assertIsNotDisplayed()
        assertNotSame(first, session.shown)
        assertEquals(route.setting, session.shown.pendingTag)
        completeRead()
        row.assertIsDisplayed()
        assertNull(session.shown.pendingTag)
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun pagingCancelsAnImportSelectedDuringAReadyRefresh() = displaceImport(Move.PageUp)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aScreenReaderCanDisplaceAnImportSelectedDuringAReadyRefresh() = displaceImport(Move.Accessibility)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun draggingCancelsAnImportSelectedDuringAReadyRefresh() = displaceImport(Move.Drag)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aWheelCancelsAnImportSelectedDuringAReadyRefresh() = displaceImport(Move.Wheel)

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun movingFocusCancelsAnImportSelectedDuringAReadyRefresh() = displaceImport(Move.Focus)

    @OptIn(ExperimentalComposeUiApi::class)
    private fun displaceImport(move: Move) {
        val keys = KeySearch("ssh-import-key", height = if (move == Move.Focus) 220 else 360)
        keys.completeRead()
        val row = assertVisible(keys.target)
        compose.runOnIdle { keys.inputMode.requestInputMode(InputMode.Keyboard) }
        row.requestFocus().assertIsFocused()
        compose.runOnIdle { keys.session.slot(KeyFormSlot) { KeyForm() }.reads++ }
        keys.selectAgain()
        row.performKeyInput { pressKey(Key.A) }
        val before = keys.offset()
        assertEquals(keys.target, keys.session.shown.pendingTag)
        when (move) {
            Move.Focus -> compose.onNodeWithTag("ssh-copy-install-command").requestFocus().assertIsFocused()
            Move.PageUp -> row.performKeyInput { pressKey(Key.PageUp) }
            Move.Accessibility -> keys.scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -before) }
            Move.Drag -> keys.scroll.performTouchInput { swipeDown() }
            Move.Wheel -> keys.scroll.performMouseInput { moveTo(center); scroll(-8f) }
            else -> error("Unexpected move $move")
        }
        if (move == Move.Wheel) compose.mainClock.advanceTimeBy(500)
        keys.assertDisplaced(before)
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aCompletedReplaceDoesNotScrollAgainWhenTheResumedReadFails() {
        val keys = KeySearch("ssh-replace-key", height = 260)
        keys.completeRead(fail = true)
        val replace = assertVisible(keys.target)
        assertNull(keys.session.shown.pendingTag)
        compose.runOnIdle { keys.inputMode.requestInputMode(InputMode.Keyboard) }
        replace.requestFocus().assertIsFocused()
        val before = keys.offset()
        replace.performKeyInput { pressKey(Key.PageUp) }
        val moved = keys.offset()
        assertTrue(moved < before)
        assertEquals(keys.target, keys.session.shown.tag)
        keys.resume()
        keys.completeRead(fail = true)
        assertEquals("replayed Replace", moved, keys.offset(), 1f)
        keys.selectAgain()
        assertVisible(keys.target)
        assertTrue(keys.offset() > moved)
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun aScrollCanDisplaceANewReplaceWhileRetryingAnUnavailableList() {
        val keys = KeySearch("ssh-replace-key", height = 148)
        keys.completeRead(fail = true)
        keys.resume()
        keys.selectAgain()
        val before = keys.offset()
        keys.scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -before) }
        keys.assertDisplaced(before)
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun replaceWaitsForFirstLoadAndAnExplicitReselectionAfterScrolling() {
        val keys = KeySearch("ssh-replace-key", height = 148)
        keys.scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 80f) }
        assertTrue(keys.offset() > 0f)
        assertEquals(keys.target, keys.restoredPending())
        keys.completeRead(fail = true)
        assertVisible(keys.target)
        keys.resume()
        keys.scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -1000f) }
        keys.selectAgain()
        compose.mainClock.advanceTimeBy(4_000)
        assertEquals(keys.target, keys.restoredPending())
        keys.completeRead()
        assertVisible(keys.target)
        assertNull(keys.restoredPending())
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun scrollingWhileNoImportWasOfferedStillWaitsForTheFirstUsableList() {
        val keys = KeySearch("ssh-import-key", height = 148)
        fun scrollWhileWaiting() {
            val before = keys.offset()
            keys.scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, if (before == 0f) 80f else -before) }
            assertTrue(before != keys.offset())
            compose.mainClock.advanceTimeBy(4_000)
            assertEquals(keys.target, keys.session.shown.pendingTag)
            assertEquals(keys.target, keys.restoredPending())
        }
        scrollWhileWaiting()
        keys.completeRead(fail = true)
        compose.onNode(hasContentDescription(KEYS_UNAVAILABLE), true).assertIsDisplayed()
        assertNull(keys.session.shown.pendingTag)
        keys.resume()
        keys.selectAgain()
        scrollWhileWaiting()
        keys.completeRead()
        assertVisible(keys.target)
        assertNull(keys.session.shown.pendingTag)
    }

    // Run each read only after the page and any user input have settled.
    private inner class KeySearch(val target: String, height: Int = 360) {
        private val reads = ArrayDeque<Runnable>()
        private val route = settingRoute(target)
        private var unavailable = false
        private lateinit var life: LifecycleRegistry
        lateinit var session: SettingsSession
        lateinit var inputMode: InputModeManager
        val scroll get() = pageScroll("ssh-content")

        init {
            compose.setContent {
                inputMode = LocalInputModeManager.current
                life = LocalLifecycleOwner.current.lifecycle as LifecycleRegistry
                val context = LocalContext.current
                val fake = remember { FakeSettingsHost(context) }
                val host = remember {
                    val keys = FakeKeys()
                    object : SettingsHost by fake {
                        override val io = Executor { reads.addLast(it) }.asCoroutineDispatcher()
                        override val sshSecrets = SshSecrets(FakePrefs(), FakeSealer(), object : SshKeyTool by keys {
                            override fun generate(comment: String): Pair<String, String> {
                                if (unavailable) error("unavailable")
                                return keys.generate(comment)
                            }
                        })
                    }
                }
                session = rememberSettingsSession(route)
                SettingsShellFrame(host, fake, FoldedWidth, session, height = height)
            }
            compose.waitForIdle()
            assertEquals(target, session.shown.pendingTag)
        }

        fun completeRead(fail: Boolean = false) {
            compose.runOnIdle { unavailable = fail; reads.removeFirst().run() }
            compose.waitForIdle()
        }

        fun resume() {
            compose.runOnIdle { life.currentState = Lifecycle.State.STARTED }
            compose.runOnIdle { life.currentState = Lifecycle.State.RESUMED }
            compose.waitForIdle()
        }

        fun offset() = scroll.axis().value()

        fun selectAgain() {
            val previous = session.shown
            compose.runOnIdle { session.go(route) }
            compose.waitForIdle()
            assertNotSame(previous, session.shown)
        }

        fun restoredPending(): String? {
            val saved = with(SettingsSession.Saver) { SaverScope { true }.save(session) }!!
            return SettingsSession.Saver.restore(saved)!!.shown.pendingTag
        }

        fun assertDisplaced(before: Float) {
            val moved = offset()
            assertTrue("expected movement from $before, got $moved", moved < before)
            val restored = restoredPending()
            completeRead()
            assertEquals("refresh took the page back", moved, offset(), 1f)
            assertNull("restored a cancelled jump", restored)
            assertNull(session.shown.pendingTag)
            selectAgain()
            assertVisible(target)
            assertTrue(offset() > moved)
            assertNull(session.shown.pendingTag)
        }
    }

    @Test @Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
    fun restoringAPendingHostKeySearchKeepsItsRemoteAndDoesNotRepeatAConsumedJump() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        val other = Remote("other", "Other", "ssh://me@other.example")
        val release = CountDownLatch(1)
        val restoration = StateRestorationTester(compose)
        lateinit var session: SettingsSession
        restoration.setContent {
            val context = LocalContext.current
            val host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(other, lab)
                    val kept = readSsh
                    readSsh = { url ->
                        assertTrue(release.await(10, TimeUnit.SECONDS))
                        kept(url)
                    }
                }
            }
            session = rememberSettingsSession(generation = 7)
            SettingsShellFrame(host, host, FoldedWidth, session, generation = 7, height = 420)
        }
        try {
            compose.searchInput().performTextInput("호스트 키")
            compose.onNodeWithTag("settings-search-hit-host-key@lab").performScrollTo().performClick()
            compose.waitForIdle()
            assertEquals("remote-details-host-key", session.shown.tag)
            val scroll = pageScroll("remote-details-content")
            val before = scroll.axis().value()
            compose.onNodeWithTag("remote-details-content", true).performTouchInput { swipeUp() }
            assertTrue(scroll.axis().value() > before)
            compose.runOnIdle { assertEquals("remote-details-host-key", session.shown.pendingTag) }
            restoration.emulateSavedInstanceStateRestore()
            assertEquals(lab.id, session.remoteId)
            assertEquals("호스트 키", session.query)
            assertEquals("remote-details-host-key", session.shown.tag)
        } finally {
            release.countDown()
        }
        compose.awaitHostKeyRow()
        compose.mainClock.advanceTimeBy(4_000)
        assertVisible("remote-details-host-key")
        assertNull(session.shown.tag)
        restoration.emulateSavedInstanceStateRestore()
        assertNull(session.shown.tag)
        assertEquals(lab.id, session.remoteId)
        compose.awaitHostKeyRow()
        compose.onNodeWithTag("settings-back").performClick()
        compose.onNodeWithTag("settings-page-title", true).assertTextEquals("Remote Hosts")
    }

    private fun delayedSecurity() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember { FakeSettingsHost(context).apply { saved = listOf(lab) } }
            session = rememberSettingsSession()
            VeloTheme(UiSize.Medium) {
                OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                    SettingsPanel(host, onClose = {}, session = session)
                }
            }
        }
        compose.waitForIdle()
        val read = host.readSsh
        for (tag in listOf("remote-details-tab-starts", "remote-details-open-links")) {
            for (failed in listOf(false, true)) {
                // Each detail page saves its scroll by remote ID. A previous successful jump can
                // otherwise leave this one scrolled far enough to hide a missed retry.
                val remote = lab.copy(id = "$tag-$failed")
                val started = CountDownLatch(1)
                val release = CountDownLatch(1)
                val unavailable = AtomicBoolean(failed)
                compose.runOnIdle {
                    host.saved = listOf(remote)
                    host.readSsh = { url ->
                        started.countDown()
                        assertTrue(release.await(10, TimeUnit.SECONDS))
                        if (unavailable.get()) error("unavailable") else read(url)
                    }
                    session.go(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = remote.id, setting = tag))
                }
                try {
                    compose.waitForIdle()
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    compose.mainClock.advanceTimeBy(4_000)
                    compose.onNodeWithTag("remote-details-automation-group", true).assertExists()
                    assertEquals("consumed before the SSH read", tag, session.shown.tag)
                } finally {
                    release.countDown()
                }
                val loaded = hasText(if (failed) SSH_DETAILS_UNREAD else "Host key")
                compose.waitUntil(5_000) { compose.onAllNodes(loaded, true).fetchSemanticsNodes().isNotEmpty() }
                if (failed) {
                    // A new key host forces a second read after the first one left only the error line.
                    // Let the initial scroll settle before inserting more rows. Otherwise the first
                    // bringIntoView can follow them in flight even without a second request.
                    compose.mainClock.advanceTimeBy(1_000)
                    compose.waitForIdle()
                    assertVisible(tag)
                    assertEquals(tag, session.shown.tag)
                    try {
                        compose.runOnIdle {
                            unavailable.set(false)
                            ConnectionEnds.recordError(lab.url, FailureReason.KeyChanged, "ssh://jump.example")
                        }
                        awaitKeyFor("jump.example")
                        val row = assertVisible(tag).fetchSemanticsNode()
                        assertEquals("$tag clipped after the retry", row.size.height.toFloat(), row.boundsInRoot.height, 1f)
                    } finally {
                        compose.runOnIdle { ConnectionEnds.forget(lab.url) }
                    }
                    // Forget switches the key back to the login and starts another read on Dispatchers.IO.
                    // Start timing the mark only once that read has made Automation available again.
                    awaitKeyFor("lab.example")
                }
                compose.mainClock.advanceTimeBy(4_000)
                compose.waitForIdle()
                assertNull(session.shown.tag)
                assertVisible(tag)
                compose.runOnIdle { session.toCategories() }
                compose.waitForIdle()
            }
        }
        // A drag while the first read is pending cancels the jump rather than waiting to steal the scroll back.
        val release = CountDownLatch(1)
        val target = "remote-details-tab-starts"
        try {
            compose.runOnIdle {
                host.saved = listOf(lab)
                host.readSsh = { url ->
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                    read(url)
                }
                session.go(SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id, setting = target))
            }
            compose.waitForIdle()
            assertEquals(target, session.shown.tag)
            compose.onNodeWithTag("remote-details-content", true).performTouchInput { swipeUp() }
            compose.runOnIdle { assertNull(session.shown.tag) }
        } finally {
            release.countDown()
        }
        compose.awaitHostKeyRow()
        assertNull(session.shown.tag)
    }

    // SettingsSearchReachTest checks the catalog against an independent route list. Here pick the actual result
    // button, then require both a visible destination (without scrolling it ourselves) and a consumed request.
    private fun followFinds() {
        val lab = Remote("lab", "Lab", "ssh://me@lab.example")
        // General automation must work without SSH. SSH-only results must skip this first saved remote.
        val web = Remote("web", "Web", "https://web.example")
        lateinit var session: SettingsSession
        lateinit var host: FakeSettingsHost
        compose.setContent {
            val context = LocalContext.current
            host = remember {
                FakeSettingsHost(context).apply {
                    saved = listOf(web, lab)
                    settings.saveRailPosition(RailPosition.Dynamic)
                    settings.saveKeyBarGrid("Esc;Tab")
                    settings.saveTapGestures(true)
                    settings.saveActivitySounds(true)
                    settings.saveStayConnected(true)
                    settings.saveTailnet(true)
                    settings.tailnetControl.select("https://hs.example")
                    settings.tailnetControl.signedIn()
                    tailnetState = TailnetState.Running("phone", listOf("100.101.12.7"))
                }
            }
            session = rememberSettingsSession()
            VeloTheme(UiSize.Medium) {
                CompositionLocalProvider(
                    LocalRemoteIconRules provides FakeRemoteIconRules.Plain, LocalReorderRules provides FakeReorderRules(),
                    LocalTypingFeelRules provides FakeTypingFeelRules(), LocalKeyLayoutRules provides host.keyLayoutRules,
                ) {
                    OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                        SettingsPanel(host, onClose = {}, session = session)
                    }
                }
            }
        }
        compose.waitForIdle()
        fun pick(words: String, expected: SettingsRoute, hint: Boolean = false) {
            compose.runOnIdle {
                session.toCategories()
                session.query = words
            }
            val hits = searchSettings(words, host.settings, host.saved, host.tailnetState)
            val sameTitle = hits.filter { it.title == words }
            val hit = if (sameTitle.size > 1) sameTitle.first { it.route == expected }
            else hits.first { it.route.remoteId == expected.remoteId }
            assertEquals(words, expected, hit.route)
            assertEquals(words, hint, hit.hint != null)
            val result = compose.onNodeWithTag("settings-search-hit-${hit.key}").performScrollTo().assertIsDisplayed()
            val previous = session.shown
            // Check the request at the tap. Waiting for SSH and layout can advance the test
            // clock past the highlight, especially on a repeated jump to the same row.
            result.performClick()
            val tag = expected.setting
            if (tag != null) {
                assertNotSame(words, previous, session.shown)
                assertEquals(words, tag, session.shown.tag)
            }
            compose.waitForIdle()
            assertEquals(words, expected.category, session.category)
            assertEquals(words, expected.level, session.level)
            assertEquals(words, expected.remoteId, session.remoteId)
            val title = expected.remoteId?.let { id -> host.saved.single { it.id == id }.label }
                ?: expected.level?.title ?: expected.category!!.title
            compose.onNodeWithTag("settings-page-title", true).assertTextEquals(title)
            if (expected.remoteId == lab.id) compose.awaitHostKeyRow()
            if (tag == null) {
                assertNull(words, session.top)
                compose.onNodeWithTag("settings-page-title", true).assertIsDisplayed()
            } else {
                compose.mainClock.advanceTimeBy(3_500)
                compose.waitForIdle()
                assertNull("$words did not mark $tag", session.shown.tag)
                val visible = if (tag != CONTROL_SERVER) tag else when (controlServerRow(host.settings, host.tailnetState)) {
                    ControlServerRow.Field -> tag
                    ControlServerRow.Advanced -> "tailscale-advanced"
                    ControlServerRow.LogOut -> "tailscale-log-out"
                    ControlServerRow.Node -> "tailscale-node"
                }
                assertVisible(visible)
            }
        }
        for (entry in SettingsCatalog + SettingsNavigationEntries) {
            val id = when (entry.perRemote) {
                PerRemote.Any -> web.id
                PerRemote.Ssh -> lab.id
                null -> null
            }
            pick(entry.title, SettingsRoute(entry.category, entry.level, remoteId = id, setting = entry.tag))
            if (entry.perRemote == PerRemote.Any) {
                pick(entry.title, SettingsRoute(entry.category, entry.level, remoteId = lab.id, setting = entry.tag))
            }
        }
        pick(lab.label, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = lab.id))
        pick(web.url, SettingsRoute(SettingsCategory.Remotes, SettingsLevel.RemoteDetails, remoteId = web.id))
        pick("Every remote disconnects", settingRoute("tailscale-log-out"))
        compose.runOnIdle {
            host.saved = emptyList()
            host.tailnetState = TailnetState.Off
            with(host.settings) {
                saveRailPosition(RailPosition.Right)
                saveKeyBarGrid(null)
                saveTapGestures(false)
                saveActivitySounds(false)
                saveStayConnected(false)
                saveTailnet(false)
                with(tailnetControl) { signedOut(login, origin); select("") }
            }
        }
        for (entry in SettingsCatalog) {
            val prerequisite = entry.needs(host.settings, host.tailnetState)
            if (entry.perRemote != null) pick(entry.title, settingRoute("remotes-add-remote-row"), hint = true)
            else if (prerequisite != null) pick(entry.title, prerequisite.route, hint = true)
        }
        compose.runOnIdle { host.tailnetState = TailnetState.Running("phone", listOf("100.101.12.7")) }
        pick("Control server", settingRoute(CONTROL_SERVER), hint = true)
        compose.runOnIdle { host.settings.tailnetControl.signedIn() }
        pick("Control server", settingRoute(CONTROL_SERVER), hint = true)
    }

    private fun assertVisible(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        val target = when (tag) {
            "remote-details-host-key" -> hasText("Host key") and hasAnyAncestor(hasTestTag("remote-details-security-group"))
            "remote-details-tab-starts" -> hasText("New Tab with…") and hasAnyAncestor(hasTestTag("remote-details-automation-group"))
            REMOTES_SAVED -> hasTestTag("$tag-header")
            "font-slot" -> hasTestTag("font-slot-menu")
            "keyboard-feel" -> hasTestTag("keyboard-feel-list")
            "ssh-import-key", "ssh-replace-key", "tailscale-log-out", SplitAgainRow -> hasTestTag("$tag-button")
            "about-copy-version", "about-copy-debug", "font-import-button" -> hasTestTag(tag)
            else -> when {
                tag.endsWith("-row") -> hasTestTag(tag)
                tag.startsWith("alert-") && !tag.endsWith("-notification") && !tag.endsWith("-sound") -> hasTestTag("$tag-title")
                else -> hasTestTag("$tag-row")
            }
        }
        return compose.onNode(target, useUnmergedTree = true).assertIsDisplayed()
    }
}
