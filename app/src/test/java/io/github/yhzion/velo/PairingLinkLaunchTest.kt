package io.github.yhzion.velo

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.provider.Settings.Global
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.FakeGlobalTabRules
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.PairingLinkRefused
import io.github.yhzion.velo.ui.QrRefusal
import io.github.yhzion.velo.ui.SplashSeen
import io.github.yhzion.velo.updates.UpdateSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * A `rex://pair` link that another app opens Velo with (#1329): Velo cannot pair with it, and says once what to do
 * instead, whether the link starts Velo or finds it running, over whatever is on the screen. The link holds a one-time
 * token, which stays nowhere.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = VeloApplication::class, qualifiers = "w393dp-h894dp-420dpi", instrumentedPackages = [CorePackage],
    shadows = [ShadowVeloCore::class, PairingLinkLaunchTest.TabRules::class, MainWindowAppearanceTest.RemoteIcons::class, MainWindowAppearanceTest.NoBlur::class])
class PairingLinkLaunchTest {
    /** The core's rules for a tab link's opening, which waits here for a remote that never lists the tab. */
    @Implements(NativeShortcutRules::class)
    class TabRules {
        @Suppress("unused") @Implementation fun getLateMs(): Long = 20_000
    }

    @get:Rule val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<VeloApplication>()
    private val seen = SplashSeen.inProcess
    private lateinit var host: AppController
    private var activity: ActivityController<MainActivity>? = null
    private val pairing = link("rex://pair?a=rxAQEgNyZXgtcmVsYXktYS5leGFtcGxlLmNvbTo0NDM&n=studio&t=Xq3vR8pL2mN0aB7cD4eF")
    /** The parts of [pairing] that must stay nowhere: the token, the address and the link itself. */
    private val secrets = listOf("Xq3vR8pL2mN0aB7cD4eF", "rxAQEgNyZXg", "rex://pair")
    private val words = hasText(QrRefusal.Pairing.sentence, substring = true)

    private fun link(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)

    @Before fun start() {
        UpdateSettings.setAutomatic(app, false)
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 0f)
        host = AppController(app, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore(), FakeGlobalTabRules())
        ReflectionHelpers.setField(app.controller, "value", host)
        app.controller.acquire(this)
        SplashSeen.inProcess = false
    }

    @After fun release() {
        host.sshQuestions.handle(emptyList())
        close()
        SplashSeen.inProcess = seen
        app.controller.release(this, forGood = true)
    }

    private fun open(intent: Intent?, saved: Bundle? = null) {
        val made = if (intent == null) Robolectric.buildActivity(MainActivity::class.java) else Robolectric.buildActivity(MainActivity::class.java, intent)
        activity = if (saved == null) made.setup() else made.setup(saved)
        compose.waitForIdle()
    }

    private fun bring(intent: Intent) {
        activity!!.newIntent(intent)
        compose.waitForIdle()
    }

    private fun close() {
        activity?.pause()?.stop()?.destroy()
        activity = null
    }

    /** Ends the activity as Android does when it needs the memory, and gives the state it keeps, which it may write to disk. */
    private fun kill() = Bundle().also {
        activity!!.pause().stop().saveInstanceState(it)
        activity!!.destroy()
        activity = null
    }

    /** One saved remote, which the phone has not reached. */
    private fun saveARemote(): HostConnection {
        host.settings.saveBackgroundAsked()
        host.settings.saveKeyBar(emptyList()) // No native key layout in the test process.
        host.addRemote("Workspace", "https://workspace.example.invalid")
        return checkNotNull(host.connectionOf(host.saved.single())).also(::awaitFirstDial)
    }

    /** The words are up once, in the topmost window. */
    private fun assertSaid() {
        val node = compose.onNode(words).assertIsDisplayed().fetchSemanticsNode()
        assertSame("on top", ShadowDialog.getLatestDialog().window!!.decorView, (node.root as ViewRootForTest).view.rootView)
    }

    /** Closes the words, by their one button. */
    private fun ok() {
        compose.onNodeWithText("OK").performClick()
        compose.onNode(words).assertDoesNotExist()
    }

    private fun assertNotSaid() {
        compose.onNode(words).assertDoesNotExist()
        assertEquals("no window over the screens", 1, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
    }

    private fun holdsSecret(state: Bundle): Boolean {
        val bytes = Parcel.obtain().run { writeBundle(state); marshall().also { recycle() } }.toString(Charsets.ISO_8859_1)
        return secrets.any { secret -> listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { secret.toByteArray(it).toString(Charsets.ISO_8859_1) in bytes } }
    }

    /** What every preference file of the app that was opened holds, also what is not written yet. */
    private fun preferences(): String {
        val open = ReflectionHelpers.getStaticField<Map<String, Map<File, SharedPreferences>>>(Class.forName("android.app.ContextImpl"), "sSharedPrefsCache")
        return open.values.flatMap { files -> files.keys.map { "${it.name}: ${files[it]?.all}" } }.joinToString("\n")
    }

    /** No part of the link is in the activity's intent, the log, the preferences or on the screen. */
    private fun assertLinkIsNowhere() {
        assertNull("the activity's intent, which Android gives the phone's assistant", activity!!.get().intent.data)
        assertFalse(holdsSecret(Bundle().apply { putParcelable("intent", activity!!.get().intent) }))
        val logged = ShadowLog.getLogs().map { "${it.tag}: ${it.msg} ${it.throwable}" }
        for (secret in secrets) {
            assertEquals("logged", emptyList<String>(), logged.filter { secret in it })
            assertFalse("in the preferences", secret in preferences())
            compose.onNode(hasText(secret, substring = true)).assertDoesNotExist()
        }
        compose.onNode(hasText("studio", substring = true)).assertDoesNotExist()
    }

    @Test fun theLookForTheLinkFindsOneThatIsThere() {
        assertTrue(holdsSecret(Bundle().apply { putBundle("in", Bundle().apply { putString("link", pairing.dataString) }) }))
        assertTrue(holdsSecret(Bundle().apply { putParcelable("intent", pairing) }))
        app.getSharedPreferences("look", 0).edit().putString("link", pairing.dataString).apply()
        assertTrue(secrets.all { it in preferences() })
        app.getSharedPreferences("look", 0).edit().clear().apply()
    }

    @Test fun aLinkThatStartsVeloSaysWhatToDoInstead() {
        // With animations on, as on a phone: the words do not wait for the splash, which a link never plays.
        Global.putFloat(app.contentResolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        open(pairing)
        assertSaid()
        compose.onNodeWithTag("screen-splash").assertDoesNotExist()
        assertLinkIsNowhere()
        ok()
        compose.onNodeWithTag("start-intro").assertExists()
        assertTrue("no remote was added", host.saved.isEmpty())
        assertFalse(holdsSecret(kill()))
    }

    @Test fun aLinkThatStartsVeloWithARemoteOutOfReachSaysTheSame() {
        val conn = saveARemote()
        val saved = host.saved
        open(pairing)
        assertSaid()
        // What the workspace says next does not take the place of the words.
        compose.runOnIdle { conn.error = "Velo can't reach Workspace." }
        assertSaid()
        ok()
        compose.onNodeWithTag("screen-workspace").assertExists()
        assertEquals("the same remotes", saved, host.saved)
        assertEquals("no other dial", 1L, conn.dials)
        assertLinkIsNowhere()
    }

    @Test fun aLinkThatFindsVeloRunningSaysTheSameEachTime() {
        SplashSeen.inProcess = true
        open(null)
        repeat(2) {
            bring(pairing)
            assertSaid()
            assertLinkIsNowhere()
            ok()
        }
        // Another one while the words are up leaves them up, once.
        bring(pairing)
        bring(link("rex://Pair/?t=y"))
        assertSaid()
        ok()
        assertNotSaid()
        assertFalse(holdsSecret(kill()))
    }

    @Test fun theDialogOnlySaysItAndCloses() {
        SplashSeen.inProcess = true
        open(pairing)
        val dialog = compose.onNode(words).fetchSemanticsNode().root as ViewRootForTest
        val stops = compose.runOnIdle { Speech.focusableNodes(dialog.view).map { it.second } }
        assertEquals("what a screen reader stops at", listOf(listOf("Pairing link"), listOf(PairingLinkRefused), listOf("OK")), stops)
        compose.runOnIdle { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        assertNotSaid()
        compose.onNodeWithTag("start-intro").assertExists()
    }

    @Test @Config(qualifiers = "w344dp-h882dp-420dpi", fontScale = 2f) fun largeTextOnANarrowPhoneIsAllThere() {
        SplashSeen.inProcess = true
        open(pairing)
        val text = compose.onNode(words).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("the whole text is on the screen", text.size.height.toFloat(), text.boundsInRoot.height, 1f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { text.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        assertFalse(layouts.single().didOverflowHeight)
        compose.onNodeWithText("OK").assertIsDisplayed()
    }

    @Test fun whatIsOnTheScreenStaysUnderTheWords() {
        SplashSeen.inProcess = true
        open(null)
        fun say(under: () -> Unit) {
            under()
            val windows = compose.onAllNodes(isRoot()).fetchSemanticsNodes().size
            bring(pairing)
            assertSaid()
            ok()
            under()
            assertEquals(windows, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        }
        // A page of Settings, which another link opened.
        bring(link("rex://settings/workspace"))
        say { compose.onNodeWithTag("workspace-undo-close-menu").assertExists() }
        compose.onNodeWithTag("settings-close").performClick()
        // An address typed for a new remote.
        compose.onNodeWithTag("add-by-qr-link").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("work")
        say { compose.onNode(hasSetTextAction()).assertTextContains("work") }
        // An answer typed for an SSH login. The pool's `answer` is native, so an answer would fail this test.
        host.sshQuestions.handle(listOf(SshQuestion(1, "prompt", "ssh://alice@example.invalid", "Code", echo = true)))
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("abc")
        say { compose.onNode(hasText("abc") and hasSetTextAction()).assertExists() }
        compose.runOnIdle { host.sshQuestions.handle(emptyList()) }
        // A tab link's opening, which still waits.
        bring(link("rex://tab/window:01234567-89ab-cdef-0123-456789abcde1"))
        say { compose.onNodeWithText("Opening the tab…").assertExists() }
        assertLinkIsNowhere()
    }

    @Test fun theWorkspaceStaysUnderTheWords() {
        SplashSeen.inProcess = true
        val conn = saveARemote()
        open(null)
        val workspace = compose.onNodeWithTag("screen-workspace").fetchSemanticsNode().id
        bring(pairing)
        assertSaid()
        ok()
        assertEquals("not made again", workspace, compose.onNodeWithTag("screen-workspace").fetchSemanticsNode().id)
        assertNull(conn.error)
        assertEquals(1L, conn.dials)
    }

    @Test fun turningThePhoneLeavesTheWordsAsTheyAre() {
        SplashSeen.inProcess = true
        open(pairing)
        val first = activity!!.get()
        fun turn(to: String) {
            RuntimeEnvironment.setQualifiers(to)
            activity!!.configurationChange()
            compose.waitForIdle()
            assertSame("the same activity", first, activity!!.get())
        }
        turn("w894dp-h393dp-land-420dpi")
        assertSaid()
        ok()
        turn("w393dp-h894dp-port-420dpi")
        assertNotSaid()
    }

    @Test fun whatWasSaidIsNotSaidAgain() {
        SplashSeen.inProcess = true
        open(pairing)
        ok()
        // A change of the text size in Android's settings makes the activity again.
        activity!!.recreate()
        compose.waitForIdle()
        assertNotSaid()
        // Android ended the process: the activity comes back with its state and the intent that first made it.
        open(pairing, kill())
        assertNotSaid()
        assertLinkIsNowhere()
        close()
        // Velo was closed, and is opened from the list of recent apps: Android repeats the intent that made the task.
        open(Intent(pairing).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        assertNotSaid()
        assertLinkIsNowhere()
        // A link that comes then is a new one.
        bring(pairing)
        assertSaid()
    }

    @Test fun wordsStillOpenComeBackWithoutTheLink() {
        SplashSeen.inProcess = true
        open(pairing)
        activity!!.recreate()
        compose.waitForIdle()
        assertSaid()
        assertLinkIsNowhere()
        val state = kill()
        assertFalse(holdsSecret(state))
        open(pairing, state)
        assertSaid()
        assertLinkIsNowhere()
        ok()
        assertNotSaid()
    }

    @Test fun otherLinksStayAsTheyWere() {
        SplashSeen.inProcess = true
        val nothing = listOf(link("rex://unknown/path"), link("rex://tab"), link("rex://session/bad"), Intent(Intent.ACTION_VIEW), Intent(pairing).setAction(Intent.ACTION_MAIN))
        for (intent in nothing) {
            open(intent)
            compose.onNodeWithTag("start-intro").assertExists()
            assertNotSaid()
            bring(intent)
            assertNotSaid()
            assertEquals(intent.data, activity!!.get().intent.data)
            close()
        }
        open(link("rex://settings/terminal"))
        compose.onNodeWithText("Terminal").assertExists()
        compose.onNode(words).assertDoesNotExist()
    }
}
