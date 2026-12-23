package io.github.yhzion.velo.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.SshKeyTool
import io.github.yhzion.velo.SshPool
import io.github.yhzion.velo.SshQuestion
import io.github.yhzion.velo.SshQuestions
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.theme.OverlayLayer
import io.github.yhzion.velo.ui.theme.OverlayLayerBox
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.updates.AppRelease
import io.github.yhzion.velo.updates.UpdateChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/**
 * What is typed in a question or a page of the settings as Android makes the activity again (#1367): the new one has it,
 * and a question or page that was left forgets it as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w475dp-h751dp-420dpi", shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecreatedDraftsTest {
    private val compose = createEmptyComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private lateinit var scenario: ActivityScenario<ComponentActivity>
    private lateinit var content: @Composable () -> Unit
    private val shows = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.CREATED) (activity as ComponentActivity).setContent { VeloTheme(UiSize.Medium) { content() } }
    }

    private fun show(what: @Composable () -> Unit) {
        content = what
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(shows)
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        settle()
    }

    @After fun close() {
        scenario.close()
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(shows)
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(700)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700))
        compose.waitForIdle()
    }

    /** Android makes the activity again, after what was typed was drawn. */
    private fun makeAgain() {
        settle()
        scenario.recreate()
        settle()
    }

    /** The text input of the field whose parts are named by [prefix]. */
    private fun input(prefix: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("$prefix-field")))

    /** Whether [text] is in what Android keeps of the activity outside the app's memory. */
    private fun savedByAndroid(text: String): Boolean {
        val state = Bundle()
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, state) }
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(state)
            val bytes = String(parcel.marshall(), Charsets.ISO_8859_1)
            return listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { String(text.toByteArray(it), Charsets.ISO_8859_1) in bytes }
        } finally {
            parcel.recycle()
        }
    }

    private fun field(text: String) = compose.onNode(hasSetTextAction() and hasText(text))

    @Test fun theAnswerToAnSshQuestionStaysAndTheNextQuestionStartsEmpty() {
        val answers = mutableListOf<Pair<Long, String>>()
        val pool = object : SshPool {
            override fun questions(): String? = null
            override fun answer(id: Long, answer: String, ok: Boolean): Boolean { answers += id to answer; return true }
            override fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int = 0
        }
        val questions = SshQuestions(pool, SshSecrets(FakePrefs(), FakeSealer(), FakeKeys()))
        questions.handle(listOf(SshQuestion(1, "prompt", "ssh://alice@studio", "Code:", echo = true)))
        show {
            rememberSaveable { "kept by Android" }
            SshQuestionDialog(questions)
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("4711")
        settle()
        assertTrue("the look into the saved state finds what is there", savedByAndroid("kept by Android"))
        assertFalse("an answer is kept in memory only", savedByAndroid("4711"))
        makeAgain()
        field("4711").assertIsDisplayed()
        questions.handle(listOf(SshQuestion(2, "prompt", "ssh://alice@studio", "Next code:", echo = true)))
        settle()
        field("4711").assertDoesNotExist()
        assertEquals("nothing is answered by itself", emptyList<Pair<Long, String>>(), answers)
    }

    @Test fun theAnswerToAScriptsQuestionStays() {
        val answers = mutableListOf<PromptAnswer>()
        show { ScriptPromptPalette(ScriptPrompt("1", action = "prompt", kind = "input", title = "Branch", value = "main")) { answers += it } }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("topic")
        makeAgain()
        field("topic").assertIsDisplayed()
        assertEquals(emptyList<PromptAnswer>(), answers)
    }

    @Test fun thePortTypedForAForwardStays() {
        val target = ForwardTarget(1, "s", "pane")
        show { ForwardPortDialog(target, { _, done -> done(PortsAnswer("ok")) }, { true }, {}, { _, _ -> }, {}) }
        input("forward-port-port").performTextInput("8080")
        makeAgain()
        field("8080").assertIsDisplayed()
    }

    @Test fun theSettingsKeepARemoteBeingAddedUntilTheyClose() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        show { SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Remotes)) }
        compose.onNodeWithTag("remotes-add-remote-row").performScrollTo().performClick()
        settle()
        input("add-remote-label").performTextInput("Attic")
        makeAgain()
        field("Attic").assertIsDisplayed()
    }

    @Test fun aFolderTypedThatCannotBeKeptStaysToBeMended() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        show { SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Terminal)) }
        input("terminal-default-folder").performScrollTo().performTextInput("half a path")
        makeAgain()
        field("half a path").assertExists()
        assertEquals("", host.settings.newSessionFolder)
    }

    /** The page never only shows a folder: what stands there and could be kept is kept. */
    @Test fun aFolderTypedAndNotConfirmedIsNotOnlyShown() {
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        show { SettingsPanel(host, onClose = {}, start = SettingsRoute(SettingsCategory.Terminal)) }
        input("terminal-default-folder").performScrollTo().performTextInput("/srv/work")
        makeAgain()
        field("/srv/work").assertExists()
        assertEquals("/srv/work", host.settings.newSessionFolder)
    }

    @Test fun theAddressTypedOnTheStartScreensPageStays() {
        show { PairingScreen(add = { null }, onDone = {}, onBack = {}) }
        compose.onNode(hasSetTextAction()).performTextInput("https://attic.example.ts.net")
        makeAgain()
        field("https://attic.example.ts.net").assertExists()
    }

    @Test fun theControlServerBeingTypedStays() {
        show { Column { ControlLoginAction(saved = "", locked = false, label = "Log in", submit = {}) } }
        compose.onNodeWithTag("tailscale-advanced-row").performClick()
        input("tailscale-control-server").performTextInput("https://control.example")
        makeAgain()
        field("https://control.example").assertIsDisplayed()
    }

    @Test fun theJumpHostBeingTypedStays() {
        val app = AppController(ApplicationProvider.getApplicationContext(), FakeRailRules(), FakeRailTapJudges()::make,
            FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        try {
            app.addRemote("Studio", "ssh://alice@studio")
            show { Column(Modifier.verticalScroll(rememberScrollState())) { SshRouteSetting(app, app.saved.single()) } }
            compose.onNodeWithTag("remote-details-advanced-row").performClick()
            settle()
            input("remote-details-jump-host").performTextInput("bastion")
            makeAgain()
            field("bastion").assertExists()
        } finally {
            app.destroy()
        }
    }

    @Test fun thePassphraseOfAKeyBeingImportedStaysInMemoryOnly() {
        val secrets = SshSecrets(FakePrefs(), FakeSealer(), FakeKeys())
        lateinit var session: SettingsSession
        lateinit var form: KeyForm
        show {
            session = rememberSettingsSession()
            form = session.slot(KeyFormSlot) { KeyForm() }
            CompositionLocalProvider(LocalSettingsSession provides session) {
                Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) }
            }
        }
        compose.runOnIdle { form.locked = "a locked key" }
        settle()
        compose.onNode(hasSetTextAction()).performTextInput("secret")
        settle()
        assertFalse(savedByAndroid("secret"))
        assertFalse(savedByAndroid("a locked key"))
        val first = session
        makeAgain()
        assertNotSame("the settings' session is a new one", first, session)
        assertEquals("••••••", compose.onNode(hasSetTextAction()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    /** Opening a key takes seconds: one the activity that went had begun ends in the one that is there now (#1373). */
    @Test fun aKeyBeingOpenedIsStillOpenedAndItsWrongPassphraseSaid() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = FakeKeys()
        val slow = object : SshKeyTool by fake {
            override fun decrypt(pem: String, passphrase: String?, pemOut: Array<String?>): Int {
                entered.countDown()
                release.await(30, TimeUnit.SECONDS)
                return fake.decrypt(pem, passphrase, pemOut)
            }
        }
        val secrets = SshSecrets(FakePrefs(), FakeSealer(), slow)
        lateinit var form: KeyForm
        lateinit var work: CoroutineScope
        var open by mutableStateOf(true)
        show {
            if (!open) return@show
            val session = rememberSettingsSession()
            form = session.slot(KeyFormSlot) { KeyForm() }
            work = session.scope
            CompositionLocalProvider(LocalSettingsSession provides session) {
                Column(Modifier.verticalScroll(rememberScrollState())) { SshKeySettings(secrets) }
            }
        }
        compose.runOnIdle { form.locked = "-----BEGIN ENCRYPTED PRIVATE KEY-----" }
        settle()
        compose.onNode(hasSetTextAction()).performTextInput("not it")
        settle()
        compose.onNodeWithText("Import").performClick()
        settle()
        assertTrue("the key is being opened", entered.await(10, TimeUnit.SECONDS))
        makeAgain()
        assertTrue("it still is", form.busy)
        release.countDown()
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); !form.busy }
        settle()
        compose.onNodeWithText("Incorrect passphrase", substring = true).assertExists()
        assertTrue(work.isActive)
        open = false
        settle()
        assertFalse("the work ends with the settings", work.isActive)
    }

    @Test fun anUpdateBeingDownloadedIsStillDownloadedAndOffered() {
        val release = AppRelease("v9.0.0", 9_000_000, UpdateChannel.Stable, "https://example.invalid/velo.apk", "a".repeat(64), "")
        val host = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>()).apply { releases = listOf(release) }
        val apk = CompletableDeferred<File>()
        var fetches = 0
        lateinit var controller: UpdateController
        show {
            val session = rememberSettingsSession()
            controller = session.slot(UpdateSlot) {
                UpdateController(ApplicationProvider.getApplicationContext(), host, 1, session.scope, fetch = { _, _ -> fetches++; apk.await() }, kept = { null })
            }
            CompositionLocalProvider(LocalSettingsSession provides session) {
                Column(Modifier.verticalScroll(rememberScrollState())) { AppUpdateSettings(host) }
            }
        }
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); !controller.checking }
        settle()
        compose.onNodeWithText("Download update").performScrollTo().performClick()
        settle()
        assertTrue(controller.downloading)
        makeAgain()
        assertTrue("the download goes on", controller.downloading)
        apk.complete(File("velo.apk"))
        settle()
        compose.onNodeWithText("Install update").assertExists()
        assertEquals("it was asked for once", 1, fetches)
    }

    /** The Font page of open settings while [shown], with an import that ends as [gate] says. */
    private class SlowFonts(fake: FakeSettingsHost, val gate: CompletableDeferred<List<TerminalFont>> = CompletableDeferred()) : SettingsHost by fake {
        val began = CountDownLatch(1)
        override val io: CoroutineContext = Dispatchers.IO
        override fun importFont(uri: Uri): List<TerminalFont> { began.countDown(); return runBlocking { gate.await() } }
    }

    private lateinit var fonts: FontWork
    private var fontPage by mutableStateOf(true)

    private fun bringAFont(host: SlowFonts) {
        show {
            val session = rememberSettingsSession()
            fonts = session.slot(FontWorkSlot) { FontWork(host, session.scope) }
            // A page that is left keeps what it saved, as in the settings.
            val pages = rememberSaveableStateHolder()
            CompositionLocalProvider(LocalSettingsSession provides session) {
                OverlayLayerBox(remember { OverlayLayer() }, Modifier.fillMaxSize()) {
                    if (fontPage) pages.SaveableStateProvider("font") { TerminalFontSettings(host) }
                }
            }
        }
        fontsRead()
        compose.onNodeWithTag("font-import-button").performClick()
        scenario.onActivity {
            val shadow = shadowOf(it)
            shadow.receiveResult(shadow.nextStartedActivityForResult.intent, Activity.RESULT_OK, Intent().setData(Uri.parse("content://test/font")))
        }
        settle()
        assertTrue("the font is being read", host.began.await(10, TimeUnit.SECONDS))
        assertTrue(fonts.loading)
    }

    private fun fontsRead() {
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); !fonts.loading }
        settle()
    }

    @Test fun aFontBeingImportedIsUsedThoughItsPageIsLeft() {
        val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        val host = SlowFonts(fake)
        val brought = TerminalFont.CASCADIA_CODE.copy(fixedPitch = false)
        bringAFont(host)
        fontPage = false
        settle()
        fake.fonts = listOf(TerminalFont.JETBRAINS, brought)
        host.gate.complete(listOf(brought))
        fontsRead()
        assertEquals("the font is used", brought.id, fake.settings.font.id)
        fontPage = true
        fontsRead()
        rowIsChecked(brought)
    }

    /** The row of [font] is there and checked: the list shows fonts of its width. */
    private fun rowIsChecked(font: TerminalFont) {
        compose.onNodeWithTag("font-picker-content").performScrollToNode(hasTestTag("font-row-${fontTagId(font.label)}"))
        compose.onNodeWithTag("font-check-${fontTagId(font.label)}", useUnmergedTree = true).assertExists()
    }

    @Test fun aFontBeingImportedShowsInTheListOfTheActivityMadeAgain() {
        val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        val host = SlowFonts(fake)
        val brought = TerminalFont.CASCADIA_CODE.copy(fixedPitch = false)
        bringAFont(host)
        makeAgain()
        fake.fonts = listOf(TerminalFont.JETBRAINS, brought)
        host.gate.complete(listOf(brought))
        fontsRead()
        assertEquals("the font is used", brought.id, fake.settings.font.id)
        rowIsChecked(brought)
    }

    @Test fun aFileThatIsNeverGivenDoesNotKeepTheListWaiting() {
        val host = SlowFonts(FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>()))
        bringAFont(host)
        fontPage = false
        settle()
        fontPage = true
        settle()
        assertTrue("the page waits for the file", fonts.loading)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(READ_LIMIT_MS))
        fontsRead()
        compose.onNodeWithText("took too long to read", substring = true).assertExists()
        compose.onNodeWithTag("font-import-button").assertIsEnabled()
        host.gate.complete(emptyList())
    }

    @Test fun aFontBeingImportedIsStillImportedAndItsFailureIsSaidOnce() {
        val fake = FakeSettingsHost(ApplicationProvider.getApplicationContext<Context>())
        val host = SlowFonts(fake)
        bringAFont(host)
        makeAgain()
        assertTrue("it still is being read", fonts.loading)
        host.gate.completeExceptionally(IOException("no font"))
        fontsRead()
        val why = compose.onNodeWithText("couldn't read this font", substring = true)
        why.assertExists()
        makeAgain()
        fontsRead()
        why.assertExists()
        fontPage = false
        settle()
        fontPage = true
        fontsRead()
        why.assertDoesNotExist()
    }
}
