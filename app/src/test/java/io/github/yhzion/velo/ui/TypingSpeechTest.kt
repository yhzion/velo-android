package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a screen reader hears of the Typing group while the page is open (#402): the note under Key sounds as the phone
 * is silenced, and the line under the Try your key feel bar as it changes, each politely and once. The events are read as
 * TalkBack reads them ([LiveSpeech]); nothing is spoken aloud.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TypingSpeechTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val live = LiveSpeech(compose)

    private val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("typing-speech", Context.MODE_PRIVATE))
    private val typing = FakeTypingFeelRules()
    private val sounds = RecordingTypingSounds(AudioManager.RINGER_MODE_NORMAL)

    /** A screen reader is on before anything is composed: Compose sends its events only then. */
    @Before fun screenReaderOn() = live.enableScreenReader()

    /**
     * The page, scrolled until the node tagged [inView] is in the view: a screen reader is told only of what is on the
     * screen. With the line under the bar at the view's bottom the whole group is in it (the view is 894 dp high).
     */
    private fun show(inView: String = "keyboard-try-hint") {
        compose.setContent {
            live.attach(LocalView.current)
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalReorderRules provides FakeReorderRules(), LocalTypingFeelRules provides typing,
                LocalKeyFeelRules provides FakeKeyFeelRules(), LocalKeyStrokeRules provides FakeKeyStrokeRules(), LocalHapticOutput provides RecordingHapticOutput(),
            ) {
                VeloTheme(UiSize.Medium) { Column(Modifier.heightIn(max = if (inView == "keyboard-volume-row") 450.dp else 894.dp).fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, sounds, SettingsLevel.KeyFeel) } }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(inView, useUnmergedTree = true).performScrollTo()
        live.settle()
    }

    private val polite = View.ACCESSIBILITY_LIVE_REGION_POLITE

    @Test fun thePhonePutOnVibrateIsSaidOnceUnderKeySoundsAndOnceUnderTheBar() {
        // The Try your key feel bar in view: the note, as it comes, pushes the bar's line down and not out.
        show()
        val from = live.mark()
        // The gate hears of the ringer, the group asks the rules again, and their answer names the phone's state.
        sounds.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        typing.group = typing.group.copy(note = SilenceNote.Vibrate, hint = TryHint.Vibrate)
        live.settle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_VIBRATE), typing.groupAsked.last())
        assertEquals(
            setOf(
                polite to listOf("Your phone is on vibrate, so keys make no sound."),
                polite to listOf("No sound while your phone is on vibrate. Nothing is sent to the terminal."),
            ),
            live.liveEvents(from).toSet(),
        )
        assertEquals("each is said once", 2, live.liveEvents(from).size)
    }

    @Test fun withTheBarBelowTheViewOnlyTheNoteIsSaid() {
        // Leave room below Key sounds for its live note, but keep the Try your key feel bar offscreen.
        show(inView = "keyboard-volume-row")
        val from = live.mark()
        typing.group = typing.group.copy(note = SilenceNote.Vibrate, hint = TryHint.Vibrate)
        live.settle()
        assertEquals(listOf(polite to listOf("Your phone is on vibrate, so keys make no sound.")), live.liveEvents(from))
    }

    @Test fun theNoteChangingFromVibrateToMutedIsSaidAgain() {
        typing.group = typing.group.copy(note = SilenceNote.Vibrate, hint = TryHint.Vibrate)
        show()
        val from = live.mark()
        typing.group = typing.group.copy(note = SilenceNote.Muted, hint = TryHint.Muted)
        live.settle()
        assertEquals(
            setOf(
                polite to listOf("Your phone is muted, so keys make no sound."),
                polite to listOf("No sound while your phone is muted. Nothing is sent to the terminal."),
            ),
            live.liveEvents(from).toSet(),
        )
    }

    @Test fun bothSensesTurnedOffSayThatTheKeysOnlyMove() {
        show()
        val from = live.mark()
        typing.group = typing.group.copy(volumeDimmed = true, feelDimmed = true, hint = TryHint.OnlyMove)
        live.settle()
        assertEquals(listOf(polite to listOf("Haptic feedback and Key sounds are off, so the keys only move.")), live.liveEvents(from))
    }
}
