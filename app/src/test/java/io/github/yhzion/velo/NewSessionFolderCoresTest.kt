package io.github.yhzion.velo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.FakeSettingsHost
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.AppSettingsHost
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import io.github.yhzion.velo.ui.SettingsCategory
import io.github.yhzion.velo.ui.SettingsRoute
import io.github.yhzion.velo.ui.SettingsShellFrame
import io.github.yhzion.velo.ui.rememberSettingsSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Each core hears the folder new sessions start in (`setting{newSessionFolder}`, #1335): with its settings as it is
 * made, and again when it changes, the same one for every remote and "" for none. The request a core makes with it is
 * the core's rule (`native/src/rex/Core.zig`, tested there), so every way to make a session here is one intent.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage], qualifiers = "w393dp-h894dp-420dpi")
class NewSessionFolderCoresTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var app: AppController

    @Before fun start() {
        ShadowVeloCore.commands.clear()
        val (a, remote) = appWithOneRemote(context)
        app = a
        awaitFirstDial(checkNotNull(app.connectionOf(remote)))
    }

    @After fun stop() {
        app.destroy()
        ShadowVeloCore.onConnect = null
        ShadowVeloCore.commands.clear()
    }

    private fun said() = ShadowVeloCore.commands.filter { "\"newSessionFolder\"" in it }
    private fun folder(value: String) = """{"op":"setting","key":"newSessionFolder","value":"$value"}"""

    @Test fun aCoreHearsThatThereIsNoFolderAsItIsMade() {
        assertEquals(listOf(folder("")), said())
    }

    @Test fun aFolderTypedInTheSettingsIsWithEveryConnectedCoreBeforeTheNextNewSession() {
        app.addRemote("Garage", "https://garage.example.com")
        val both = app.saved.map { checkNotNull(app.connectionOf(it)) }
        assertEquals(2, both.size)
        var open by mutableStateOf(true)
        compose.setContent {
            if (open) SettingsShellFrame(AppSettingsHost(app, context), FakeSettingsHost(context), 393,
                rememberSettingsSession(SettingsRoute(SettingsCategory.Terminal)), onClose = { open = false })
        }
        ShadowVeloCore.commands.clear()
        val field = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("terminal-default-folder-field")))
        // The app asks the core's rule what a full path is.
        field.performScrollTo().performTextInput("~/projects")
        field.performImeAction()
        field.performTextReplacement("/srv/projects ")
        assertEquals(emptyList<String>(), said())
        compose.onNodeWithTag("settings-close").performClick()
        compose.waitForIdle()
        for (conn in both) conn.op("newSession")
        assertEquals("/srv/projects", app.settings.newSessionFolder)
        assertEquals(listOf(folder("/srv/projects"), folder("/srv/projects")), ShadowVeloCore.commands.take(2))
        assertEquals(2, ShadowVeloCore.commands.drop(2).count { "\"op\":\"newSession\"" in it && "projects" !in it })
        assertEquals(2, said().size)
    }

    @Test fun aRemoteAddedLaterOneConnectedAgainAndEachAfterARestartHearItBeforeTheyDial() {
        val beforeDial = CopyOnWriteArrayList<List<String>>()
        app.settings.saveNewSessionFolder("/srv/projects")
        ShadowVeloCore.onConnect = { beforeDial += said(); ShadowVeloCore.commands.clear() }
        val told = listOf(folder("/srv/projects"))
        fun dialed(url: String) = awaitFirstDial(checkNotNull(app.connectionOf(app.saved.single { it.url == url })))

        ShadowVeloCore.commands.clear()
        app.addRemote("Garage", "https://garage.example.com")
        dialed("https://garage.example.com")
        assertEquals(listOf(told), beforeDial.toList())

        val garage = app.saved.single { it.url == "https://garage.example.com" }.id
        app.disconnectRemote(garage)
        ShadowVeloCore.commands.clear()
        app.connectRemote(garage)
        dialed("https://garage.example.com")
        assertEquals(listOf(told, told), beforeDial.toList())

        app.destroy()
        beforeDial.clear()
        ShadowVeloCore.commands.clear()
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
        assertEquals(2, app.saved.size)
        for (remote in app.saved) awaitFirstDial(checkNotNull(app.connectionOf(remote)))
        assertEquals(2, beforeDial.size)
        assertEquals(told + told, beforeDial.flatten())
    }
}
