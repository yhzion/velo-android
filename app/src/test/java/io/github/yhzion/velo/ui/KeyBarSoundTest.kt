package io.github.yhzion.velo.ui

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.FakeKeySoundCore
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.KeySoundAnswer
import io.github.yhzion.velo.KeyVoice
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.SystemCalls
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.fakeConnection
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * The key bar's keys on the workspace are heard at the moments they are felt (#385): each stroke goes to the app's
 * sound gate with where the key stands across the bar, and the gate's stream is open only while the bar is on screen.
 * Which sound a moment makes and when it may be heard are the core's (`KeySound.zig`, `KeyGate.zig`); here the fake
 * core gives the answers the test chose ([FakeKeySoundCore]), and the test checks what the workspace has it play.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi",
    shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class KeyBarSoundTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val context: Application = ApplicationProvider.getApplicationContext()
    private var conn: HostConnection? = null
    private lateinit var app: AppController
    private val core = FakeKeySoundCore()
    /** The time on the clock the touches are told by ([LocalUptimeMillis]). */
    private var now = 10_000L
    private val strokes = FakeKeyStrokeRules()
    /** What reached the two senses, in order: "feel" as the haptics are told to play, "sound" as the core is. */
    private val order = mutableListOf<String>()
    private val haptics = object : HapticOutput {
        override val supported = RecordingHapticOutput.AllPrimitives
        override val lengths = 0
        override fun constant(constant: Int) { order += "feel" }
        override fun compose(steps: List<FeelStep>) { order += "feel" }
    }

    private val state = UiState(status = "connected", server = "velo", session = "s",
        windows = listOf(WindowInfo("w1", layout = LayoutNode(block = "a"))))

    @After fun destroy() {
        conn?.destroy()
        if (::app.isInitialized) app.destroy()
    }

    /**
     * The workspace with the default keys (`/`, Ctrl, Esc, Tab, the arrows, Backspace) of an app that is in front on a
     * phone that rings, unless [inFront] or [ringerMode] say otherwise.
     */
    private fun workspace(inFront: Boolean = true, ringerMode: Int = AudioManager.RINGER_MODE_NORMAL, keySounds: Boolean = true,
                          lockRules: ModifierLockRules = FakeModifierLockRules()) {
        context.getSystemService(AudioManager::class.java).ringerMode = ringerMode
        val c = fakeConnection(context, state).also { conn = it }
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), core, FakeGlobalTabRules())
        app.settings.saveKeySounds(keySounds)
        if (inFront) {
            app.resumedActivities++
            // The gate reads the ringer on the app's system-call thread, and hears the answer on the main thread.
            val read = CountDownLatch(1)
            SystemCalls.submit { read.countDown() }
            assertTrue(read.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
        }
        compose.setContent {
            val view: View = LocalView.current
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalRemoteIconRules provides FakeRemoteIconRules.Plain,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides strokes, LocalHapticOutput provides haptics,
                LocalModifierLockRules provides lockRules, LocalUptimeMillis provides { now },
            ) { VeloTheme(UiSize.Medium) {
                Workspace(app, c, remember { TerminalInputView(view.context) }, FoldInfo(), null, remember { PaneNotificationLaunches() },
                    settingsOpen = false, onSettings = {}, onTailscale = {})
            } }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    private fun key(key: String) = compose.onNodeWithTag(keyTestTag(key), useUnmergedTree = true)

    private fun tap(k: String) {
        key(k).performTouchInput { down(center); up() }
        compose.waitForIdle()
    }

    /** What the core's table is to say for [key] at [moment]. */
    private fun says(key: String, moment: KeyMoment, answer: KeySoundAnswer, latched: Boolean = false) {
        core.sounds[FakeKeySoundCore.Moment(key, moment, latched)] = answer
    }

    /** Where [k]'s centre is across the bar on screen, from the nodes' own bounds: 0 the bar's left edge, 1 its right. */
    private fun across(k: String): Float {
        val bar = compose.onNodeWithTag("key-bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val cap = key(k).fetchSemanticsNode().boundsInRoot
        return (cap.center.x - bar.left) / bar.width
    }

    @Test fun aKeyIsHeardAsTheFingerLandsAndAsItLeaves() {
        says("Tab", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        says("Tab", KeyMoment.Up, KeySoundAnswer.Play(KeyVoice.Release))
        workspace()

        key("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        // Heard as the finger lands, before it leaves.
        assertEquals(listOf(KeyVoice.Base), core.played.map { it.first })
        key("Tab").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(KeyVoice.Base, KeyVoice.Release), core.played.map { it.first })
        // The table was asked with the key's name and each moment; the send that follows the lift is not a moment.
        assertEquals(listOf(FakeKeySoundCore.Moment("Tab", KeyMoment.Down), FakeKeySoundCore.Moment("Tab", KeyMoment.Up)), core.soundAsks)
    }

    @Test fun aKeyIsFeltBeforeItIsHeard() {
        says("Tab", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        says("Tab", KeyMoment.Up, KeySoundAnswer.Play(KeyVoice.Release))
        core.onPlay = { order += "sound" }
        workspace()
        tap("Tab")
        // Each moment goes to the haptics first: a key's sound never starts before its vibration is asked for.
        assertEquals(listOf("feel", "sound", "feel", "sound"), order)
    }

    @Test fun eachKeyAsksTheTableByItsOwnNameAndAModifierWithItsLatch() {
        says("Esc", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Escape))
        says("Ctrl", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.ModifierDown))
        says("Ctrl", KeyMoment.Up, KeySoundAnswer.Play(KeyVoice.ModifierLatch))
        says("Ctrl", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.ModifierDown), latched = true)
        says("Ctrl", KeyMoment.Up, KeySoundAnswer.Play(KeyVoice.ModifierUnlatch), latched = true)
        workspace(lockRules = FakeModifierLockRules(timed = true))
        val past = ViewConfiguration.getDoubleTapTimeout() + 100L

        tap("Esc")
        tap("Ctrl")
        now += past
        tap("Ctrl")
        // Esc's lift has no answer here, so it is silent; Ctrl latches as its first finger leaves and, after the double-tap
        // timeout, lets go as its second does.
        assertEquals(
            listOf(KeyVoice.Escape, KeyVoice.ModifierDown, KeyVoice.ModifierLatch, KeyVoice.ModifierDown, KeyVoice.ModifierUnlatch),
            core.played.map { it.first },
        )
        assertEquals(FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up, latched = true), core.soundAsks.last())
        // Tapped twice within the timeout, Ctrl locks: the second finger's leaving is heard as the latch, not the release.
        now += past
        tap("Ctrl")
        tap("Ctrl")
        assertEquals(listOf(KeyVoice.ModifierDown, KeyVoice.ModifierLatch, KeyVoice.ModifierDown, KeyVoice.ModifierLatch),
            core.played.drop(5).map { it.first })
        assertEquals(FakeKeySoundCore.Moment("Ctrl", KeyMoment.Up), core.soundAsks.last())
    }

    /** A finger lands on [k] and its touch is taken away: one moment that is heard, and no key sent. */
    private fun touch(k: String) {
        key(k).performTouchInput { down(center); cancel() }
        compose.waitForIdle()
    }

    @Test fun aKeysSoundComesFromWhereTheKeyStandsOnTheBar() {
        val all = listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Backspace")
        for (k in all) says(k, KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        workspace()
        // The bar is narrower than its nine keys here: these seven show whole, and the rest is scrolled to.
        val shown = all.take(7)
        for (k in shown) touch(k)
        val places = core.played.map { it.second }
        assertEquals(shown, core.soundAsks.filter { it.moment == KeyMoment.Down }.map { it.key })
        // Left to right as the keys stand, the first one near the left edge.
        for (i in 1 until places.size) assertTrue("$places", places[i] > places[i - 1])
        assertTrue("$places", places.first() < 0.15f)
        // Each one is the key's own centre across the bar, as the screen has it.
        for ((k, place) in shown.zip(places)) assertTrue("$k at $place, on screen at ${across(k)}", abs(place - across(k)) < 0.01f)

        // Scrolled to its end, the bar shows the last key near its right edge: that is where it is heard, and a key
        // that was near the middle is heard further left than before.
        key("Backspace").performScrollTo()
        compose.waitForIdle()
        core.played.clear()
        touch("Backspace")
        touch("Left")
        val (last, left) = core.played.map { it.second }
        assertTrue("Backspace at $last", last > 0.85f)
        assertTrue("Backspace at $last, on screen at ${across("Backspace")}", abs(last - across("Backspace")) < 0.01f)
        assertTrue("Left at $left, on screen at ${across("Left")}", abs(left - across("Left")) < 0.01f)
        assertTrue("Left was at ${places[4]}, is at $left", left < places[4])
    }

    @Test fun aHeldKeysRepeatsAreTicksThatAlternateAndTellTheirTime() {
        says("Left", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Navigation))
        says("Left", KeyMoment.Repeat, KeySoundAnswer.Tick)
        // As the core's stroke table has a hold: its first send is a repeat too.
        strokes.answers = mapOf(StrokeEvent.Sent to StrokeStep(2, KeyMoment.Repeat))
        workspace()
        compose.mainClock.autoAdvance = false
        key("Left").performTouchInput { down(center) }
        // Past the long press and many repeats of 60 ms.
        compose.mainClock.advanceTimeBy(1_000)
        key("Left").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertEquals(listOf(KeyVoice.Navigation), core.played.map { it.first })
        assertTrue("${core.ticks}", core.ticks.size >= 5)
        // The first tick starts a run; each one after it hands back what the core gave with the one before, and
        // none goes back in time.
        assertEquals(io.github.yhzion.velo.KeySoundNative.NO_HOLD, core.ticks.first().hold)
        assertEquals(core.ticks.indices.drop(1).map { 99L + it }, core.ticks.drop(1).map { it.hold })
        assertTrue(core.ticks.zipWithNext().all { (a, b) -> b.nowMillis >= a.nowMillis })
        // Each from the key's own place.
        assertTrue(core.ticks.all { abs(it.barPosition - across("Left")) < 0.01f })
    }

    @Test fun theStreamIsOpenOnlyWhileTheKeyBarIsOnScreen() {
        workspace()
        assertEquals(listOf("open"), core.streamAsks)
        assertTrue(core.asked.last().barShown)

        // No keys picked: no bar on the workspace, and no stream writing silence for nothing.
        compose.runOnIdle { app.settings.saveKeyBar(emptyList()) }
        compose.waitForIdle()
        assertEquals(listOf("open", "close"), core.streamAsks)
        assertFalse(core.asked.last().barShown)

        compose.runOnIdle { app.settings.saveKeyBar(listOf("Esc", "Tab")) }
        compose.waitForIdle()
        assertEquals(listOf("open", "close", "open"), core.streamAsks)
    }

    @Test fun withKeySoundsOffNoStreamOpensAndNoStrokeReachesTheCore() {
        says("Tab", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        workspace(keySounds = false)
        tap("Tab")
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.asked.isNotEmpty() && core.asked.none { it.enabled })

        // Turned on in the settings: the bar is there, so the stream opens, and the next tap is heard.
        compose.runOnIdle { app.settings.saveKeySounds(true) }
        tap("Tab")
        assertEquals(listOf("open"), core.streamAsks)
        assertEquals(listOf(KeyVoice.Base), core.played.map { it.first })
    }

    private fun notHeardIn(mode: Int) {
        says("Tab", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        workspace(ringerMode = mode)
        tap("Tab")
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertEquals(mode, core.asked.last().ringerMode)
    }

    @Test fun onASilentPhoneNoStrokeReachesTheCore() = notHeardIn(AudioManager.RINGER_MODE_SILENT)

    @Test fun onAVibratingPhoneNoStrokeReachesTheCore() = notHeardIn(AudioManager.RINGER_MODE_VIBRATE)

    @Test fun behindNoStrokeReachesTheCore() {
        says("Tab", KeyMoment.Down, KeySoundAnswer.Play(KeyVoice.Base))
        workspace(inFront = false)
        tap("Tab")
        assertTrue(core.streamAsks.isEmpty())
        assertTrue(core.played.isEmpty())
        assertTrue(core.asked.none { it.foreground })
    }
}
