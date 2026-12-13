package io.github.yhzion.velo.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings › Keyboard › Typing lets the user choose and try the key feel (#402): the key feels as a radio group, the
 * three loudnesses, what is dimmed and what the group says of a silent phone, the tap that answers a change, and the
 * Try your key feel bar, whose keys are felt and heard at each moment as the workspace's are. What is dimmed, said and answered
 * is the rules' ([FakeTypingFeelRules] gives the answers the test chose, never the core's table again); these check
 * what the page asks them, what it does with their answers, and what reaches the haptics ([RecordingHapticOutput]) and
 * the sounds ([RecordingTypingSounds]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w393dp-h894dp-420dpi")
class TypingSettingsTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)

    private val settings = Settings(RuntimeEnvironment.getApplication().getSharedPreferences("typing-settings", Context.MODE_PRIVATE))
    private val typing = FakeTypingFeelRules()
    private val sounds = RecordingTypingSounds(AudioManager.RINGER_MODE_NORMAL)
    private val feel = FakeKeyFeelRules()
    private val strokes = FakeKeyStrokeRules()
    private val out = RecordingHapticOutput()
    private var pageShown by mutableStateOf(true)
    /** Each time the page asked what time it is, on the clock of the test's frames. */
    private val timeAsked = mutableListOf<Long>()

    // A Key sounds setting saved tells the app's gate itself, as the app wires it ([io.github.yhzion.velo.AppController]):
    // kept among the sounds' calls, to see that the gate hears of a save before it is asked to play with it.
    init {
        settings.onKeySoundSetting = { sounds.calls += "changed" }
    }

    private val level = mutableStateOf<SettingsLevel?>(SettingsLevel.KeyFeel)

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(
                LocalKeyLayoutRules provides BoardKeyRules, LocalReorderRules provides FakeReorderRules(), LocalTypingFeelRules provides typing,
                LocalKeyFeelRules provides feel, LocalKeyStrokeRules provides strokes, LocalHapticOutput provides out,
                LocalModifierLockRules provides FakeModifierLockRules(),
                LocalUptimeMillis provides { compose.mainClock.currentTime.also { timeAsked += it } },
            ) {
                VeloTheme(UiSize.Medium) {
                    if (pageShown) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, sounds, level.value) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun tryKey(key: String) = node(keyTestTag(key, "keyboard-try"))
    private fun mark(m: KeyMoment) = FakeKeyFeelRules.mark(m)
    private fun asked(g: KeyCapGroup, m: KeyMoment, latched: Boolean = false) = Triple(g, m, latched)

    /** The Try your key feel bar is on the screen: it lies under the key bar's editor, the switches and the feels. */
    private fun bringTryBar() {
        compose.onNodeWithTag("keyboard-try-hint").performScrollTo()
        compose.waitForIdle()
    }

    private fun tap(key: String) {
        tryKey(key).performTouchInput { down(center); up() }
        compose.waitForIdle()
    }

    /** The answering tap's key is back up: its time and the way up have passed. */
    private fun letTheTapEnd() {
        compose.mainClock.advanceTimeBy(typing.tapMillis + 200L)
        compose.waitForIdle()
    }

    /** The brightest pixel drawn in the node tagged [tag]: the ink of words on a dark ground. */
    private fun brightest(tag: String): Float {
        val pixels = node(tag).captureToImage().toPixelMap()
        var most = 0f
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) most = maxOf(most, pixels[x, y].luminance())
        return most
    }

    private fun pixelsOf(tag: String): List<Int> {
        val bitmap = node(tag).captureToImage().asAndroidBitmap()
        val out = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(out, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return out.toList()
    }

    /** Where the node tagged [tag] begins down the page, px, past what the page's view clips. */
    private fun topOf(tag: String) = node(tag).fetchSemanticsNode().positionInRoot.y
    private fun bottomOf(tag: String) = node(tag).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }

    /** A key that is not latched says nothing of being selected, as on the workspace's bar. */
    private val free = SemanticsMatcher("is not latched") { it.config.getOrNull(SemanticsProperties.Selected) != true }
    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
    private val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    // ---- What the group shows ----

    @Test fun theGroupAsksTheRulesWithTheTwoSwitchesAndThePhonesRingerAndAgainWhenTheRingerChanges() {
        show()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_NORMAL), typing.groupAsked.last())
        // The phone is put on vibrate while the page is open: the sounds' gate hears of it, and the group asks again.
        sounds.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_VIBRATE), typing.groupAsked.last())
        node("keyboard-key-sounds-row").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, false, AudioManager.RINGER_MODE_VIBRATE), typing.groupAsked.last())
        node("keyboard-haptics-row").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(false, false, AudioManager.RINGER_MODE_VIBRATE), typing.groupAsked.last())
    }

    @Test fun theGroupAsksTheRulesAgainWhenTheSoundsOutputIsJudgedTooSlowOrFastAgain() {
        show()
        assertFalse(typing.groupAsked.last().outputSlow)
        // The gate hears that the output is too slow a moment after the stream opened, while the page is open.
        sounds.outputSlow = true
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_NORMAL, outputSlow = true), typing.groupAsked.last())
        sounds.outputSlow = false
        compose.waitForIdle()
        assertEquals(FakeTypingFeelRules.GroupAsked(true, true, AudioManager.RINGER_MODE_NORMAL), typing.groupAsked.last())
    }

    @Test fun theSwitchesSayWhatTheyDo() {
        show()
        node("keyboard-haptics-caption").assertTextEquals("Each key clicks as it goes down and comes back up.")
        node("keyboard-key-sounds-caption").assertTextEquals("Only while your phone's sound is on.")
        compose.runOnIdle { level.value = null }
        node("keyboard-keep-open-row").assertIsOff()
        compose.runOnIdle { level.value = SettingsLevel.KeyFeel }
        node("keyboard-haptics-row").assertIsOn()
        node("keyboard-key-sounds-row").assertIsOn()
    }

    @Test fun theNoteUnderKeySoundsIsWhatTheRulesChoseAndIsSaidPolitely() {
        typing.group = typing.group.copy(note = SilenceNote.Vibrate)
        show()
        compose.onNodeWithTag("keyboard-silence-note").assertTextEquals("Your phone is on vibrate, so keys make no sound.").assert(polite)
        typing.group = typing.group.copy(note = SilenceNote.Muted)
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-silence-note").assertTextEquals("Your phone is muted, so keys make no sound.").assert(polite)
        // An output too slow for key sounds (#385): the same place says that they pause.
        typing.group = typing.group.copy(note = SilenceNote.Paused)
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-silence-note").assertTextEquals("Paused: this audio output is too slow.").assert(polite)
        typing.group = typing.group.copy(note = SilenceNote.None)
        compose.waitForIdle()
        compose.onNodeWithTag("keyboard-silence-note").assertDoesNotExist()
    }

    @Test fun theNoteStandsBetweenKeySoundsAndVolume() {
        typing.group = typing.group.copy(note = SilenceNote.Vibrate)
        show()
        assertTrue(topOf("keyboard-silence-note") >= bottomOf("keyboard-key-sounds-row"))
        assertTrue(topOf("keyboard-volume-row") >= bottomOf("keyboard-silence-note"))
    }

    @Test fun theLineUnderTheBarIsWhatTheRulesChoseAndIsSaidPolitely() {
        show()
        val words = mapOf(
            TryHint.Press to "Press a key to hear and feel it. Nothing is sent to the terminal.",
            TryHint.Vibrate to "No sound while your phone is on vibrate. Nothing is sent to the terminal.",
            TryHint.Muted to "No sound while your phone is muted. Nothing is sent to the terminal.",
            TryHint.OnlyMove to "Haptic feedback and Key sounds are off, so the keys only move.",
            TryHint.Paused to "No sound while this audio output is too slow. Nothing is sent to the terminal.",
        )
        assertEquals(TryHint.entries.toSet(), words.keys)
        for ((hint, said) in words) {
            typing.group = typing.group.copy(hint = hint)
            compose.waitForIdle()
            node("keyboard-try-hint").assertTextEquals(said).assert(polite)
        }
    }

    // ---- The key feels ----

    @Test fun theKeyFeelsAreARadioGroupOfSixWithPebblesInHandChosenAtFirst() {
        show()
        node("keyboard-feel-caption").assertTextEquals("Key feel").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        node("keyboard-feel-list").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        node("keyboard-feel-off-note").assertDoesNotExist()
        val said = listOf(
            "hand" to ("Pebbles in hand" to "Two smooth stones meeting in your palm"),
            "water" to ("Pebbles by water" to "Wet stones touching, clear and round"),
            "felt" to ("Pebbles on felt" to "A stone set down on felt, soft and low"),
            "red" to ("Red switches" to "Linear keys, smooth with a soft landing"),
            "blue" to ("Blue switches" to "Clicky keys, a crisp snap down and back up"),
            "domes" to ("Capacitive domes" to "Domed keys, a deep and rounded thock"),
        )
        assertEquals(said.map { it.first }, KeyFeelPreset.entries.map { it.setting })
        var above = Float.NEGATIVE_INFINITY
        for ((id, words) in said) {
            val row = node("keyboard-feel-$id").assert(radio).assertIsEnabled()
            if (id == "hand") row.assertIsSelected() else row.assertIsNotSelected()
            node("keyboard-feel-$id-name").assertTextEquals(words.first)
            node("keyboard-feel-$id-line").assertTextEquals(words.second)
            // In the board's order, one under the other.
            val top = topOf("keyboard-feel-$id")
            assertTrue(id, top > above)
            above = top
        }
        assertEquals("hand", settings.keySound)
    }

    @Test fun aFeelPickedIsSavedToldToTheSoundsAndAnsweredWithATapOfThatFeel() {
        show()
        node("keyboard-feel-blue").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("blue", settings.keySound)
        node("keyboard-feel-blue").assertIsSelected()
        node("keyboard-feel-hand").assertIsNotSelected()
        // The sounds hear of the feel before they are asked to play it, so the preview is the new one at once.
        assertEquals(listOf("bar shown", "changed", "preview blue medium"), sounds.calls)
        assertEquals(FakeTypingFeelRules.TapAsked(TypingChange.Feel, on = true, haptics = true, keySounds = true, tabHeld = false), typing.tapAsked.single())
        // Felt as Tab's press, and as its release once the rules' time has passed.
        assertEquals(listOf(asked(KeyCapGroup.Base, KeyMoment.Down)), feel.asked)
        assertEquals(listOf(mark(KeyMoment.Down)), out.played)
        letTheTapEnd()
        assertEquals(listOf(asked(KeyCapGroup.Base, KeyMoment.Down), asked(KeyCapGroup.Base, KeyMoment.Up)), feel.asked)
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Up)), out.played)
        // The sound's release is the preview's own: one call plays both.
        assertEquals(listOf("blue" to "medium"), sounds.previews)
    }

    @Test fun aSecondPickBeforeTheFirstTapEndsIsFeltWholeAsItIsHeard() {
        show()
        bringTryBar()
        val tab = keyTestTag("Tab", "keyboard-try")
        val up = pixelsOf(tab)
        compose.mainClock.autoAdvance = false
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        val down = pixelsOf(tab)
        assertTrue("Tab is drawn down", down != up)
        compose.mainClock.advanceTimeBy(44)
        node("keyboard-feel-felt").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        // Each preview plays its press and its release, and nothing takes a release back: the feel keeps the same beat.
        assertEquals(listOf("water" to "medium", "felt" to "medium"), sounds.previews)
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Down)), out.played)
        // The first tap's release, two frames past, with the key still down for the second: down, not on its way up.
        compose.mainClock.advanceTimeBy(60)
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Down), mark(KeyMoment.Up)), out.played)
        assertEquals("Tab stays down for the second tap", down, pixelsOf(tab))
        compose.mainClock.autoAdvance = true
        letTheTapEnd()
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Down), mark(KeyMoment.Up), mark(KeyMoment.Up)), out.played)
        assertEquals("Tab is back up", up, pixelsOf(tab))
    }

    @Test fun aFeelPickedIsFeltInItsOwnAnswerAndByEveryKeyAfterIt() {
        show()
        node("keyboard-feel-blue").performScrollTo().performClick()
        compose.waitForIdle()
        letTheTapEnd()
        // The tap that answers the pick is Blue switches' already: the player reads the feel as it plays.
        assertEquals(listOf(KeyFeelPreset.Blue, KeyFeelPreset.Blue), feel.presets)
        bringTryBar()
        tap("Esc")
        tap("Ctrl")
        assertEquals(List(6) { KeyFeelPreset.Blue }, feel.presets)
        node("keyboard-feel-domes").performScrollTo().performClick()
        compose.waitForIdle()
        letTheTapEnd()
        bringTryBar()
        tap("Space")
        assertEquals(List(6) { KeyFeelPreset.Blue } + List(4) { KeyFeelPreset.Domes }, feel.presets)
    }

    @Test fun aTapsReleaseIsFeltAsItsPressWasWhenAnotherFeelIsPickedBeforeIt() {
        show()
        compose.mainClock.autoAdvance = false
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(60)
        node("keyboard-feel-red").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(300)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        // Water's press, Red's press, Water's release, Red's release.
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Down, KeyMoment.Up, KeyMoment.Up), feel.asked.map { it.second })
        assertEquals(listOf(KeyFeelPreset.Water, KeyFeelPreset.Red, KeyFeelPreset.Water, KeyFeelPreset.Red), feel.presets)
    }

    @Test fun theChosenFeelPickedAgainIsPlayedAgain() {
        show()
        node("keyboard-feel-hand").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("hand" to "medium"), sounds.previews)
        assertEquals(listOf(mark(KeyMoment.Down)), out.played)
    }

    @Test fun aSavedFeelIsTheChosenRow() {
        settings.saveKeySound("domes")
        show()
        node("keyboard-feel-domes").assertIsSelected()
        node("keyboard-feel-hand").assertIsNotSelected()
    }

    // ---- Volume ----

    @Test fun volumeHasThreeStepsWithMediumAtFirstAndAStepPickedIsSavedAndPlayedAtThatLoudness() {
        show()
        node("keyboard-volume-label").assertTextEquals("Volume")
        node("keyboard-volume-switch").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
        val steps = listOf("Soft", "Medium", "Loud")
        for (step in steps) compose.onNodeWithContentDescription(step).assert(radio).assertIsEnabled()
        compose.onNodeWithContentDescription("Medium").assertIsSelected()
        assertEquals("medium", settings.keySoundVolume)
        // Soft, Medium, Loud, from left to right.
        val lefts = steps.map { compose.onNodeWithContentDescription(it).fetchSemanticsNode().positionInRoot.x }
        assertEquals(lefts.sorted(), lefts)
        assertEquals(3, lefts.toSet().size)

        compose.onNodeWithContentDescription("Loud").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("loud", settings.keySoundVolume)
        compose.onNodeWithContentDescription("Loud").assertIsSelected()
        assertEquals(listOf("bar shown", "changed", "preview hand loud"), sounds.calls)
        assertEquals(FakeTypingFeelRules.TapAsked(TypingChange.Volume, on = true, haptics = true, keySounds = true, tabHeld = false), typing.tapAsked.single())
        letTheTapEnd()

        compose.onNodeWithContentDescription("Soft").performClick()
        compose.waitForIdle()
        assertEquals("soft", settings.keySoundVolume)
        assertEquals(listOf("hand" to "loud", "hand" to "soft"), sounds.previews)
    }

    // ---- Dimmed ----

    @Test fun volumeDimmedTakesNoTapAndIsDrawnFaint() {
        show()
        node("keyboard-volume-switch").performScrollTo()
        val label = brightest("keyboard-volume-label")
        val control = brightest("keyboard-volume-switch")
        typing.group = typing.group.copy(volumeDimmed = true)
        compose.waitForIdle()
        for (step in listOf("Soft", "Medium", "Loud")) compose.onNodeWithContentDescription(step).assertIsNotEnabled()
        // Its choice is still shown.
        compose.onNodeWithContentDescription("Medium").assertIsSelected()
        compose.onNodeWithContentDescription("Loud").performClick()
        compose.waitForIdle()
        assertEquals("medium", settings.keySoundVolume)
        assertTrue(sounds.previews.isEmpty())
        assertTrue(typing.tapAsked.isEmpty())
        // The label in the disabled grey, the control at 40%: both far darker than they were.
        assertTrue("label ${brightest("keyboard-volume-label")} of $label", brightest("keyboard-volume-label") < label * 0.3f)
        assertTrue("control ${brightest("keyboard-volume-switch")} of $control", brightest("keyboard-volume-switch") < control * 0.5f)
        // The key feels stay as they were.
        node("keyboard-feel-blue").assertIsEnabled()
        node("keyboard-feel-off-note").assertDoesNotExist()
    }

    @Test fun theFeelsDimmedSayWhyTakeNoTapAndKeepTheChosenOneShown() {
        show()
        node("keyboard-feel-hand").performScrollTo()
        val name = brightest("keyboard-feel-hand-name")
        typing.group = typing.group.copy(feelDimmed = true)
        compose.waitForIdle()
        node("keyboard-feel-off-note").assertTextEquals("Turn on Haptic feedback or Key sounds to choose a feel.")
        for (choice in KeyFeelPreset.entries) node("keyboard-feel-${choice.setting}").assert(radio).assertIsNotEnabled()
        node("keyboard-feel-hand").assertIsSelected()
        node("keyboard-feel-check").assertExists()
        node("keyboard-feel-blue").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("hand", settings.keySound)
        assertTrue(sounds.previews.isEmpty())
        assertTrue(typing.tapAsked.isEmpty())
        assertTrue("name ${brightest("keyboard-feel-hand-name")} of $name", brightest("keyboard-feel-hand-name") < name * 0.3f)
        // The line that says why stands between the heading and the rows.
        assertTrue(topOf("keyboard-feel-off-note") >= bottomOf("keyboard-feel-caption"))
        assertTrue(topOf("keyboard-feel-hand") >= bottomOf("keyboard-feel-off-note"))
    }

    @Test fun theTryBarIsNeverDimmed() {
        typing.group = TypingGroup(volumeDimmed = true, feelDimmed = true, note = SilenceNote.None, hint = TryHint.OnlyMove)
        settings.saveHaptics(false)
        settings.saveKeySounds(false)
        show()
        bringTryBar()
        for (key in TryKeys) compose.onNodeWithContentDescription(tryKeyName(key)).assertIsEnabled().assertHasClickAction()
        // Its keys still tell their moments: the senses that are off stay silent on their own.
        tap("Esc")
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Up, StrokeEvent.Sent), strokes.asked.map { it.second })
        assertTrue(out.played.isEmpty())
    }

    // ---- The tap that answers a change ----

    @Test fun aSwitchTurnedOnIsAnsweredWithATapThatIsFeltAtOnce() {
        settings.saveHaptics(false)
        show()
        node("keyboard-haptics-row").performScrollTo().assertIsOff()
        // The clock is held: the switch's own animation would carry it past the tap's release.
        compose.mainClock.autoAdvance = false
        node("keyboard-haptics-row").performClick()
        compose.mainClock.advanceTimeByFrame()
        assertTrue(settings.haptics)
        assertEquals(FakeTypingFeelRules.TapAsked(TypingChange.Haptics, on = true, haptics = true, keySounds = true, tabHeld = false), typing.tapAsked.single())
        // The sense just turned on is in the tap that answers it: the player reads the setting as it plays.
        assertEquals(listOf(mark(KeyMoment.Down)), out.played)
        assertEquals(listOf("hand" to "medium"), sounds.previews)
        compose.mainClock.autoAdvance = true
        letTheTapEnd()
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Up)), out.played)
    }

    @Test fun keySoundsSwitchedTellsTheSoundsFirstAndAsksTheRulesWithWhatItWasTurnedTo() {
        show()
        node("keyboard-key-sounds-row").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(settings.keySounds)
        assertEquals(FakeTypingFeelRules.TapAsked(TypingChange.KeySounds, on = false, haptics = true, keySounds = false, tabHeld = false), typing.tapAsked.single())
        assertEquals(listOf("bar shown", "changed"), sounds.calls.take(2))
        letTheTapEnd()
        node("keyboard-key-sounds-row").performClick()
        compose.waitForIdle()
        assertTrue(settings.keySounds)
        assertEquals(FakeTypingFeelRules.TapAsked(TypingChange.KeySounds, on = true, haptics = true, keySounds = true, tabHeld = false), typing.tapAsked.last())
        assertEquals("changed", sounds.calls[sounds.calls.lastIndex - 1])
        assertEquals("preview hand medium", sounds.calls.last())
    }

    @Test fun aChangeTheRulesDoNotAnswerPlaysNothingAndMovesNoKey() {
        typing.taps = false
        show()
        bringTryBar()
        val before = pixelsOf(keyTestTag("Tab", "keyboard-try"))
        node("keyboard-haptics-row").performScrollTo().performClick()
        node("keyboard-feel-red").performScrollTo().performClick()
        compose.waitForIdle()
        // Both were saved, and both were asked of.
        assertFalse(settings.haptics)
        assertEquals("red", settings.keySound)
        assertEquals(listOf(TypingChange.Haptics, TypingChange.Feel), typing.tapAsked.map { it.change })
        assertEquals(false, typing.tapAsked.first().on)
        assertTrue(out.played.isEmpty())
        assertTrue(sounds.previews.isEmpty())
        bringTryBar()
        assertEquals(before, pixelsOf(keyTestTag("Tab", "keyboard-try")))
    }

    @Test fun keepKeyboardOpenIsNoChangeOfTheFeel() {
        show()
        level.value = null
        node("keyboard-keep-open-row").assertIsOff().performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(settings.keepKeyboard)
        compose.runOnIdle { level.value = SettingsLevel.KeyFeel }
        compose.waitForIdle()
        assertTrue(typing.tapAsked.isEmpty())
        assertTrue(out.played.isEmpty())
        assertEquals(listOf("bar shown", "bar gone", "bar shown"), sounds.calls)
    }

    @Test fun theAnsweringTapShowsTabGoingDownAndComingBackUp() {
        show()
        bringTryBar()
        val tab = keyTestTag("Tab", "keyboard-try")
        val esc = keyTestTag("Esc", "keyboard-try")
        val up = pixelsOf(tab)
        val other = pixelsOf(esc)
        // A screen reader's pick: no finger, and the page stays where it is.
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue("Tab is drawn down", pixelsOf(tab) != up)
        assertEquals("no other key moves", other, pixelsOf(esc))
        letTheTapEnd()
        assertEquals("Tab is back up", up, pixelsOf(tab))
    }

    @Test fun theAnsweringTapsTabIsOnItsWayUpInTheFramesAfterItsReleaseIsFeltAndUpNinetyMillisAfterIt() {
        show()
        bringTryBar()
        val tab = keyTestTag("Tab", "keyboard-try")
        val up = pixelsOf(tab)
        compose.mainClock.autoAdvance = false
        val picked = compose.mainClock.currentTime
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        // Down from the frame after the pick, and still down in the last frame before its release.
        compose.mainClock.advanceTimeByFrame()
        val down = pixelsOf(tab)
        assertTrue("Tab is drawn down", down != up)
        compose.mainClock.advanceTimeBy(80)
        assertEquals(picked + 96, compose.mainClock.currentTime)
        assertEquals("Tab is still down", down, pixelsOf(tab))
        assertEquals(listOf(mark(KeyMoment.Down)), out.played)
        // The release is felt 110 ms after the press, and the key is let go at that very moment, by that time.
        compose.mainClock.advanceTimeByFrame()
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Up)), out.played)
        assertEquals(listOf(picked + 110), timeAsked)
        // The first frame after it (a test's frame comes 16 ms after it is asked for) draws the face on its way:
        // neither down nor up. Left to the composition that sees the tap end, it would still be down here, and for
        // a frame more: seen two or three frames after it was felt.
        compose.mainClock.advanceTimeByFrame()
        assertEquals(picked + 128, compose.mainClock.currentTime)
        val rising = pixelsOf(tab)
        assertTrue("Tab is on its way up", rising != down && rising != up)
        // Up 90 ms after the release, at the first frame past it.
        compose.mainClock.advanceTimeBy(80)
        assertEquals(picked + 208, compose.mainClock.currentTime)
        assertEquals("Tab is back up", up, pixelsOf(tab))
        compose.mainClock.autoAdvance = true
    }

    @Test fun aFingerOnTabIsToldToTheRules() {
        show()
        bringTryBar()
        tryKey("Tab").performTouchInput { down(center) }
        compose.waitForIdle()
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertTrue(typing.tapAsked.single().tabHeld)
        tryKey("Tab").performTouchInput { up() }
        compose.waitForIdle()
        letTheTapEnd()
        node("keyboard-feel-felt").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertFalse(typing.tapAsked.last().tabHeld)
    }

    @Test fun aFingerLandingOnTabDuringATapLeavesTheTapsReleaseToBeFelt() {
        show()
        bringTryBar()
        compose.mainClock.autoAdvance = false
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(40)
        tryKey("Tab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(200)
        // The tap's press, the finger's press, then the tap's release on its beat: the sound's preview plays its own too.
        assertEquals(listOf(mark(KeyMoment.Down), mark(KeyMoment.Down), mark(KeyMoment.Up)), out.played)
        tryKey("Tab").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(mark(KeyMoment.Up), out.played.last())
        assertEquals(4, out.played.size)
    }

    @Test fun aFingerThatLeavesTabBeforeTheTapEndsLiftsItFromItsLeaving() {
        show()
        bringTryBar()
        val tab = keyTestTag("Tab", "keyboard-try")
        val up = pixelsOf(tab)
        compose.mainClock.autoAdvance = false
        node("keyboard-feel-water").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        val down = pixelsOf(tab)
        tryKey("Tab").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        assertEquals("the finger holds the face down", down, pixelsOf(tab))
        // The finger took the key from the tap: when it leaves, well before the tap's 110 ms, the face comes up with it,
        // and does not stay down for the rest of a tap that is no longer shown.
        tryKey("Tab").performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        val rising = pixelsOf(tab)
        assertTrue("Tab is on its way up from the finger's leaving", rising != down && rising != up)
        compose.mainClock.autoAdvance = true
        letTheTapEnd()
        assertEquals("Tab is back up", up, pixelsOf(tab))
    }

    // ---- The Try your key feel bar ----

    @Test fun theBarHasSevenKeysOfOneWidthNamedForAScreenReader() {
        show()
        bringTryBar()
        // The title names the bar for a screen reader, as a heading before its keys.
        node("keyboard-try-title").assertTextEquals("Try your key feel").assertContentDescriptionEquals("Try your key feel")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assertTrue(topOf("keyboard-try-bar") >= bottomOf("keyboard-try-title"))
        assertEquals(listOf("Esc", "Tab", "Ctrl", "Up", "Space", "Enter", "Backspace"), TryKeys)
        val names = listOf("Try Escape", "Try Tab", "Try Control", "Try Up", "Try Space", "Try Enter", "Try Backspace")
        assertEquals(names, TryKeys.map(::tryKeyName))
        for (name in names) compose.onNodeWithContentDescription(name).assertHasClickAction()
        val caps = TryKeys.map { tryKey(it).getBoundsInRoot() }
        // From left to right in the board's order, every cap as wide as the others to within the pixel a share cannot split.
        assertEquals(caps.sortedBy { it.left }, caps)
        val widths = caps.map { (it.right - it.left).value }
        assertTrue("$widths", widths.max() - widths.min() < 0.5f)
        // Never under the least key width, on the narrowest phone the boards draw (393 dp).
        assertTrue("$widths", widths.min() >= 36f)
        // The workspace's own key tags are not on this page.
        compose.onNodeWithTag("key-bar").assertDoesNotExist()
    }

    @Test fun aTapOnAKeyIsFeltAndHeardAsItLandsAndAsItLeavesWithItsGroupAndItsPlace() {
        show()
        bringTryBar()
        tap("Esc")
        tap("Up")
        tap("Backspace")
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Up, StrokeEvent.Sent).let { it + it + it }, strokes.asked.map { it.second })
        // Whether a hold repeats the key goes with each question: Up and Backspace do.
        assertEquals(List(3) { false } + List(6) { true }, strokes.asked.map { it.third })
        assertEquals(listOf(
            asked(KeyCapGroup.Escape, KeyMoment.Down), asked(KeyCapGroup.Escape, KeyMoment.Up),
            asked(KeyCapGroup.Navigation, KeyMoment.Down), asked(KeyCapGroup.Navigation, KeyMoment.Up),
            asked(KeyCapGroup.Base, KeyMoment.Down), asked(KeyCapGroup.Base, KeyMoment.Up),
        ), feel.asked)
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Up).let { it + it + it }.map(::mark), out.played)
        // The sounds get the same moments, each with where its key is across the bar.
        assertEquals(listOf(
            KeyStroke("Esc", KeyCapGroup.Escape, KeyMoment.Down, false), KeyStroke("Esc", KeyCapGroup.Escape, KeyMoment.Up, false),
            KeyStroke("Up", KeyCapGroup.Navigation, KeyMoment.Down, false), KeyStroke("Up", KeyCapGroup.Navigation, KeyMoment.Up, false),
            KeyStroke("Backspace", KeyCapGroup.Base, KeyMoment.Down, false), KeyStroke("Backspace", KeyCapGroup.Base, KeyMoment.Up, false),
        ), sounds.strokes.map { it.first })
        val places = sounds.strokes.map { it.second }
        assertEquals(listOf(0.5f / 7, 0.5f / 7, 3.5f / 7, 3.5f / 7, 6.5f / 7, 6.5f / 7), places)
    }

    @Test fun everyPressIsPlayedAfterTheSoundsHeardOfTheChosenFeelAndLoudness() {
        show()
        node("keyboard-feel-blue").performScrollTo().performClick()
        compose.waitForIdle()
        letTheTapEnd()
        compose.onNodeWithContentDescription("Loud").performScrollTo().performClick()
        compose.waitForIdle()
        letTheTapEnd()
        bringTryBar()
        tap("Space")
        tap("Enter")
        assertEquals("blue", settings.keySound)
        assertEquals("loud", settings.keySoundVolume)
        // Each save was told to the sounds before anything was played with it; the presses follow with nothing between.
        assertEquals(listOf(
            "bar shown", "changed", "preview blue medium", "changed", "preview blue loud",
            "stroke Space Down", "stroke Space Up", "stroke Enter Down", "stroke Enter Up",
        ), sounds.calls)
    }

    @Test fun ctrlLatchesAndLetsGoWhereTheNextKeyWouldHaveUsedIt() {
        show()
        bringTryBar()
        val ctrl = compose.onNodeWithContentDescription("Try Control")
        ctrl.assert(free)
        tap("Ctrl")
        ctrl.assertIsSelected()
        // The next key takes it, as on the workspace: it lets go with no moment of its own.
        tap("Tab")
        ctrl.assert(free)
        assertEquals(listOf(
            asked(KeyCapGroup.Modifier, KeyMoment.Down), asked(KeyCapGroup.Modifier, KeyMoment.Up),
            asked(KeyCapGroup.Base, KeyMoment.Down), asked(KeyCapGroup.Base, KeyMoment.Up),
        ), feel.asked)
    }

    @Test fun ctrlTappedAgainLetsGoAndItsSecondTapIsAskedWithTheLatch() {
        show()
        bringTryBar()
        tap("Ctrl")
        tap("Ctrl")
        compose.onNodeWithContentDescription("Try Control").assert(free)
        assertEquals(listOf(
            asked(KeyCapGroup.Modifier, KeyMoment.Down), asked(KeyCapGroup.Modifier, KeyMoment.Up),
            asked(KeyCapGroup.Modifier, KeyMoment.Down, true), asked(KeyCapGroup.Modifier, KeyMoment.Up, true),
        ), feel.asked)
        // The sounds hear the latch too: the catch and the letting go are theirs to tell apart.
        assertEquals(listOf(false, false, true, true), sounds.strokes.map { it.first.latched })
    }

    @Test fun aHoldRepeatsAndEachRepeatIsFeltAndHeard() {
        show()
        bringTryBar()
        tap("Ctrl")
        compose.mainClock.autoAdvance = false
        tryKey("Up").performTouchInput { down(center) }
        // Past the long press and many repeats of 60 ms.
        compose.mainClock.advanceTimeBy(1_000)
        tryKey("Up").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val events = strokes.asked.filter { it.third }.map { it.second }
        assertEquals(StrokeEvent.Down, events.first())
        assertEquals("the long press's send", StrokeEvent.Sent, events[1])
        assertEquals(StrokeEvent.Up, events.last())
        val repeats = events.drop(2).dropLast(1)
        assertTrue("$events", repeats.size >= 5 && repeats.all { it == StrokeEvent.SentRepeat })
        val heard = sounds.strokes.map { it.first }.filter { it.key == "Up" }.map { it.moment }
        assertEquals(KeyMoment.Down, heard.first())
        assertEquals(KeyMoment.Up, heard.last())
        assertTrue("$heard", heard.count { it == KeyMoment.Repeat } >= 5)
        assertEquals(heard.size, out.played.size - 2)
        // The hold's first send used the latched Ctrl.
        compose.onNodeWithContentDescription("Try Control").assert(free)
    }

    @Test fun aTouchTakenAwayTellsTheCancelAndNothingElse() {
        show()
        bringTryBar()
        tryKey("Enter").performTouchInput { down(center); cancel() }
        compose.waitForIdle()
        assertEquals(listOf(StrokeEvent.Down, StrokeEvent.Cancel), strokes.asked.map { it.second })
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Cancel), sounds.strokes.map { it.first.moment })
    }

    @Test fun aScreenReadersClickIsAskedAsASendWithNoTouch() {
        strokes.answers = mapOf(StrokeEvent.Sent to StrokeStep(StrokeStep.Idle, KeyMoment.Click))
        show()
        bringTryBar()
        for (name in listOf("Try Escape", "Try Control", "Try Control")) compose.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(List(3) { Triple(0, StrokeEvent.Sent, false) }, strokes.asked)
        assertEquals(listOf(
            asked(KeyCapGroup.Escape, KeyMoment.Click), asked(KeyCapGroup.Modifier, KeyMoment.Click), asked(KeyCapGroup.Modifier, KeyMoment.Click, true),
        ), feel.asked)
        assertEquals(List(3) { KeyMoment.Click }, sounds.strokes.map { it.first.moment })
    }

    @Test fun hapticFeedbackOffFeelsNothingAndTheSoundsStillGetEachMoment() {
        settings.saveHaptics(false)
        show()
        bringTryBar()
        tap("Space")
        assertTrue(out.played.isEmpty())
        assertEquals(listOf(KeyMoment.Down, KeyMoment.Up), sounds.strokes.map { it.first.moment })
    }

    @Test fun theSoundsAreKeptReadyWhileTheBarIsThereAndLetGoWhenThePageLeaves() {
        show()
        assertEquals(1, sounds.bars.size)
        pageShown = false
        compose.waitForIdle()
        assertTrue(sounds.bars.isEmpty())
        assertEquals(listOf("bar shown", "bar gone"), sounds.calls)
    }
}
