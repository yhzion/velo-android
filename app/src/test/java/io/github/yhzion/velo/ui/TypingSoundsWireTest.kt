package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.KeySoundAnswer
import io.github.yhzion.velo.KeyVoice
import io.github.yhzion.velo.SystemCalls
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
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Typing group of Settings › Keyboard plays through the app's own key sounds (#402 on #385): the page is given
 * the app's settings host ([AppSettingsHost]), whose sounds are the gate the workspace's key bar plays through. A key
 * of the Try your key feel bar, a feel and a loudness picked reach the core with the sound and the volume chosen; the stream is
 * open while the bar is on the page; and what the gate knows of the phone's ringer and of a slow output is what the
 * page asks the rules with. The core is a fake that keeps what it is told ([FakeKeySoundCore]); what the group does
 * with the rules' answers is `TypingSettingsTest`'s.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class TypingSoundsWireTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var app: AppController
    private lateinit var host: AppSettingsHost
    private val core = FakeKeySoundCore()
    private val typing = FakeTypingFeelRules()
    private var pageShown by mutableStateOf(true)

    @After fun destroy() {
        if (::app.isInitialized) app.destroy()
    }

    /** The Keyboard page of an app in front, on a phone in [ringerMode]. */
    private fun page(ringerMode: Int = AudioManager.RINGER_MODE_NORMAL) {
        context.getSystemService(AudioManager::class.java).ringerMode = ringerMode
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), core)
        host = AppSettingsHost(app, context)
        app.resumedActivities++
        // The gate reads the ringer on the app's system-call thread, and hears the answer on the main thread.
        val read = CountDownLatch(1)
        SystemCalls.submit { read.countDown() }
        assertTrue(read.await(5, TimeUnit.SECONDS))
        shadowOf(Looper.getMainLooper()).idle()
        compose.setContent {
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalReorderRules provides FakeReorderRules(), LocalTypingFeelRules provides typing,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
            ) {
                VeloTheme(UiSize.Medium) {
                    if (pageShown) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(host.settings, host.typingSounds, SettingsLevel.KeyFeel) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun tryKey(key: String) = compose.onNodeWithTag(keyTestTag(key, "keyboard-try"), useUnmergedTree = true)

    private fun says(key: String, moment: KeyMoment, answer: KeySoundAnswer) {
        core.sounds[FakeKeySoundCore.Moment(key, moment)] = answer
    }

    @Test fun theStreamIsOpenWithTheSoundAndTheVolumeSavedWhileTheTryBarIsOnThePage() {
        page()
        // The bar said it is on screen: with no workspace's bar there, that alone opens the stream.
        assertEquals(listOf("sound hand", "volume medium", "open"), core.calls)
        assertTrue(core.asked.last().barShown)
        pageShown = false
        compose.waitForIdle()
        assertEquals("close", core.calls.last())
        assertFalse(core.asked.last().barShown)
    }

    @Test fun aTryKeyIsPlayedByTheAppsOwnGateWhereItStandsAcrossTheBar() {
        says("Esc", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Escape))
        says("Esc", KeyMoment.Up, KeySoundAnswer.Play(KeyVoice.Release))
        page()
        compose.onNodeWithTag("keyboard-try-hint").performScrollTo()
        compose.waitForIdle()
        tryKey("Esc").performTouchInput { down(center) }
        compose.waitForIdle()
        assertEquals(listOf(KeyVoice.Escape to tryKeyPosition("Esc")), core.played)
        tryKey("Esc").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(KeyVoice.Escape to tryKeyPosition("Esc"), KeyVoice.Release to tryKeyPosition("Esc")), core.played)
    }

    @Test fun aFeelAndALoudnessPickedAreSetAndThenTriedOnce() {
        page()
        core.calls.clear()
        compose.onNodeWithTag("keyboard-feel-blue", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals("blue", app.settings.keySound)
        // The save tells the gate, which has the stream play the new sound; then the tap that answers tries it, once.
        assertEquals(listOf("sound blue", "volume medium", "sound blue", "volume medium", "preview"), core.calls)
        core.calls.clear()
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithContentDescription("Loud").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals("loud", app.settings.keySoundVolume)
        assertEquals(listOf("sound blue", "volume loud", "sound blue", "volume loud", "preview"), core.calls)
    }

    @Test fun keySoundsSwitchedOffClosesTheStreamAndSwitchedOnOpensItAndTriesTheSound() {
        page()
        core.calls.clear()
        compose.onNodeWithTag("keyboard-key-sounds-row", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertFalse(app.settings.keySounds)
        // Turned off: the stream closes, and nothing is tried (the rules' answer for a switch turned off is the test's
        // here, so the page does ask for a tap: the gate itself refuses it).
        assertEquals(listOf("close"), core.calls)
        core.calls.clear()
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("keyboard-key-sounds-row", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(listOf("sound hand", "volume medium", "open", "sound hand", "volume medium", "preview"), core.calls)
    }

    @Test fun theGroupAsksTheRulesWithTheRingerTheGateHeardOf() {
        page(AudioManager.RINGER_MODE_VIBRATE)
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_VIBRATE), typing.groupAsked.last())
        // A phone on vibrate plays nothing: no stream, whatever the page shows.
        assertFalse(core.open)
        // Let ring while the page is open: the gate hears it, the stream opens, and the group asks again.
        context.sendBroadcast(Intent(AudioManager.RINGER_MODE_CHANGED_ACTION).putExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_NORMAL))
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_NORMAL), typing.groupAsked.last())
        assertTrue(core.open)
    }

    @Test fun theGroupAsksTheRulesWithTheOutputTheCoreJudgedTooSlow() {
        core.slow = true
        page()
        assertTrue(core.open)
        // Not yet judged: nothing is said of the output.
        assertFalse(typing.groupAsked.last().outputSlow)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(core.readAfterMillis))
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_NORMAL, outputSlow = true), typing.groupAsked.last())
        // Key sounds off: no stream, and no output to speak of.
        compose.onNodeWithTag("keyboard-key-sounds-row", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, false, AudioManager.RINGER_MODE_NORMAL), typing.groupAsked.last())
    }
}
