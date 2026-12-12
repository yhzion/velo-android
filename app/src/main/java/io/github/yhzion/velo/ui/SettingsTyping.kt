package io.github.yhzion.velo.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.ShownTap
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.WarningNote
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.paragraph
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.textAt
import io.github.yhzion.velo.ui.theme.shownSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Typing, in Settings › Keyboard (#402, boards SetTyping and SetFeelSpec): the switches, how loud the key sounds are,
// the six key feels, and a bar of keys to try them on. What is dimmed, what is said of the phone and of the audio
// output, and when a change is answered with a tap are the core's ([TypingFeelRules]); the bar is the workspace's own
// ([KeyBar], [KeyStrokes]), with nowhere to send its keys.

/** What Typing's switches say under their names. */
internal const val KeyboardButtonOnlyCaption = "A tap on a pane only selects it."
internal const val KeyBarSurfaceCaption = "Each key draws on a surface of its own, so a key lifts the moment your finger leaves."
internal const val HapticsCaption = "Each key clicks as it goes down and comes back up."
internal const val KeySoundsCaption = "Only while your phone's sound is on."

/** The line over the key feels while none can be chosen. */
internal const val FeelOffNote = "Turn on Haptic feedback or Key sounds to choose a feel."

/**
 * What a screen reader calls the Try it bar: said by the bar's title, as a heading before its keys. A name on the bar
 * itself would be no stop in a screen reader's order and would make the whole page one (#235, #336).
 */
internal const val TryBarName = "Try your key feel"

/**
 * The Try it bar's keys (board SetTyping): one of each group of the bar, the two keys with a sound of their own (Space,
 * Enter), a modifier that latches (Ctrl) and two keys a hold repeats (Up, Backspace). Seven: an eighth would leave a
 * key under the least width on the narrowest phone.
 */
internal val TryKeys = listOf("Esc", "Tab", "Ctrl", "Up", "Space", "Enter", "Backspace")

/** The key that answers a change of setting with a tap. */
internal const val TryTapKey = "Tab"

/** What a screen reader says for [key] of the Try it bar: "Try Escape". */
internal fun tryKeyName(key: String): String = "Try ${spokenKeyName(key)}"

/** Where [key] is across the Try it bar, for its sound: the middle of its cell, 0 the bar's left edge and 1 its right. */
internal fun tryKeyPosition(key: String): Float = (TryKeys.indexOf(key).coerceAtLeast(0) + 0.5f) / TryKeys.size

/**
 * The time now, in ms, on the clock the frames and the touches are told by (`SystemClock.uptimeMillis`): when the tap
 * that answers a change ends, for the key's way back up ([ShownTap.up]). A test, whose frames have a clock of their
 * own, gives that one.
 */
internal val LocalUptimeMillis = staticCompositionLocalOf<() -> Long> { SystemClock::uptimeMillis }

/**
 * The tap that answers a change of setting (board SetTyping `tap`): the bar's Tab key is shown going down and, after
 * the rules' time, coming back up, and it is felt and heard as far as the senses are on, as the group is set at that
 * moment. Whether a change is answered is the core's ([TypingFeelRules.tap]).
 *
 * The sound of a tap is one call that plays its press and its release, and nothing takes the release back. So every
 * tap is felt whole too: its release is felt the rules' time after its press, whatever follows it (another pick before
 * it ends, a finger on the key), and the feel stays on the sound's beat. The key's way back up is counted from the
 * moment its release is felt ([uptimeMillis]), as a finger's is from its leaving.
 */
private class AnsweringTap(private val scope: CoroutineScope, private val uptimeMillis: () -> Long) {
    /** The tap as the bar's key shows it: down now, with no finger on it, or not. */
    val shown = ShownTap()
    private var held = false
    /** The taps whose release is still to come. */
    private var down = 0
    lateinit var rules: TypingFeelRules
    lateinit var feel: KeyFeelPlayer
    lateinit var sounds: TypingSounds
    lateinit var settings: Settings
    var group: KeyCapGroup = KeyCapGroup.Base

    /** [change] was saved; [on]: what a switch was turned to. */
    fun answer(change: TypingChange, on: Boolean = true) {
        val s = settings
        if (!rules.tap(change, on, s.haptics, s.keySounds, held)) return
        // A tap that follows one still down keeps the key down: it comes up with the last one's release.
        down++
        shown.down()
        // The feel as it is set now, for the press and for its release: a pick made before the release is another tap's.
        val preset = s.keyFeelPreset
        feel.play(group, KeyMoment.Down, preset = preset)
        sounds.preview(s.keySound, s.keySoundVolume)
        scope.launch {
            delay(rules.tapMillis.toLong())
            // Seen from the moment it is felt: the face is on its way up in the frame that follows.
            if (--down == 0) shown.up(uptimeMillis())
            feel.play(group, KeyMoment.Up, preset = preset)
        }
    }

    /** A finger did [touch] on the key: from its landing the finger holds the face, and the tap is no longer shown. */
    fun finger(touch: KeyTouch) {
        held = touch == KeyTouch.Down
        if (held) shown.up()
    }
}

/**
 * Typing: Keep keyboard open, Open keyboard from its button only (#654), Haptic feedback and Key sounds; under Key
 * sounds, what keeps them silent now (a phone on vibrate or muted, an audio output too slow for them); Volume; the key
 * feels; the Try it bar and the line under it. Each save is answered at once: a feel or a
 * loudness picked, or a sense switched on, taps the bar's Tab key ([AnsweringTap]).
 */
@Composable
internal fun TypingSettings(s: Settings, sounds: TypingSounds) {
    val space = VeloTheme.space
    val rules = LocalTypingFeelRules.current
    val group = rules.group(s.haptics, s.keySounds, sounds.ringerMode, sounds.outputSlow)
    // The settings themselves, read at each moment: the switch turned on is felt in the tap that answers it, and a feel
    // picked is the one a key of the bar has from then on.
    val feel = rememberKeyFeel({ s.haptics }, { s.keyFeelPreset })
    val scope = rememberCoroutineScope()
    val uptimeMillis = LocalUptimeMillis.current
    val tap = remember(scope, uptimeMillis) { AnsweringTap(scope, uptimeMillis) }
    tap.rules = rules
    tap.feel = feel
    tap.sounds = sounds
    tap.settings = s
    tap.group = rememberKeyCapGroup(TryTapKey)
    GroupHeader("Typing", Modifier.testTag("keyboard-typing-header"))
    GroupCard(Modifier.testTag("keyboard-typing-group")) {
        SwitchRow("Keep keyboard open", s.keepKeyboard, s::saveKeepKeyboard, tag = "keyboard-keep-open")
        GroupDivider()
        SwitchRow("Open keyboard from its button only", s.keyboardButtonOnly, s::saveKeyboardButtonOnly,
            subtitle = KeyboardButtonOnlyCaption, tag = "keyboard-button-only", subtitleLine = CaptionLine)
        GroupDivider()
        // The key bar on a surface of its own (#809): the switch over the phone's own default — the LG
        // Velvet on, every other device off until it is tried there. The debugging flag
        // (`velo_key_bar_surface`) is not shown here: it is adb's to flip, and wins while it is set.
        SwitchRow("Draw keys on their own surface", surfaceKeyBarOn(null, s.keyBarSurface, Build.DEVICE),
            { on -> s.saveKeyBarSurface(on) },
            subtitle = KeyBarSurfaceCaption, tag = "keyboard-bar-surface", subtitleLine = CaptionLine)
        GroupDivider()
        SwitchRow("Haptic feedback", s.haptics, { on ->
            s.saveHaptics(on)
            tap.answer(TypingChange.Haptics, on)
        }, subtitle = HapticsCaption, tag = "keyboard-haptics", subtitleLine = CaptionLine)
        GroupDivider()
        SwitchRow("Key sounds", s.keySounds, { on ->
            s.saveKeySounds(on)
            tap.answer(TypingChange.KeySounds, on)
        }, subtitle = KeySoundsCaption, tag = "keyboard-key-sounds", subtitleLine = CaptionLine)
        group.note.words?.let { words ->
            // Said once as it comes and as it changes: the phone was silenced or let ring, or the output was judged too
            // slow, while the page is open.
            WarningNote(words, Modifier.groupBleed().padding(start = space.s12, end = space.s12, bottom = space.s12).testTag("keyboard-silence-note")
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite })
        }
        GroupDivider()
        SettingRow("Volume", tag = "keyboard-volume", labelFills = false, enabled = !group.volumeDimmed) {
            VeloSegmented(KeyVolume.entries, KeyVolume.of(s.keySoundVolume), { it.label }, Modifier.testTag("keyboard-volume-switch"),
                optionTag = { "keyboard-volume-${it.id}" }, cellPadding = VeloTheme.medium(14.dp), enabled = !group.volumeDimmed) { volume ->
                s.saveKeySoundVolume(volume.id)
                tap.answer(TypingChange.Volume)
            }
        }
        GroupDivider()
        KeyFeelList(s.keyFeelPreset, group.feelDimmed) { choice ->
            s.saveKeySound(choice.setting)
            tap.answer(TypingChange.Feel)
        }
        TryIt(s, sounds, feel, tap)
        Text(group.hint.words, Modifier.groupBleed().testTag("keyboard-try-hint").fillMaxWidth().padding(horizontal = space.s16, vertical = space.s12)
            .semantics { liveRegion = LiveRegionMode.Polite }, style = VeloTheme.type.caption.paragraph(HintLine), color = VeloTheme.surface.secondary)
    }
}

/**
 * The key feels (board SetTyping): a small heading, then six rows of which one is chosen, as the terminal's fonts are
 * listed. While [dimmed] a line says what to turn on, and the rows are written in the disabled grey and take no tap;
 * the chosen one keeps its fill and its tick.
 */
@Composable
private fun KeyFeelList(chosen: KeyFeelPreset, dimmed: Boolean, onPick: (KeyFeelPreset) -> Unit) {
    val c = VeloTheme.surface
    val space = VeloTheme.space
    val caption = VeloTheme.type.caption.paragraph(CaptionLine)
    Text("Key feel", Modifier.groupBleed().testTag("keyboard-feel-caption").fillMaxWidth()
        .padding(start = space.s16, end = space.s16, top = space.s12, bottom = space.s4).semantics { heading() }, style = caption, color = c.secondary)
    if (dimmed) Text(FeelOffNote, Modifier.groupBleed().testTag("keyboard-feel-off-note").fillMaxWidth()
        .padding(start = space.s16, end = space.s16, bottom = space.s4), style = caption, color = c.secondary)
    // The search's "Key feel" ([SettingsCatalog]) is this list: a page opened at it marks it.
    Column(Modifier.groupBleed().shownSetting("keyboard-feel").testTag("keyboard-feel-list").fillMaxWidth()
        .padding(start = space.s4, end = space.s4, bottom = space.s8).selectableGroup()) {
        for (choice in KeyFeelPreset.entries) {
            val checked = choice == chosen
            Row(
                Modifier.fillMaxWidth().testTag("keyboard-feel-${choice.setting}").heightIn(min = VeloTheme.medium(56.dp)).clip(rounded(VeloTheme.medium(10.dp)))
                    .background(if (checked) c.selected else Color.Transparent)
                    .selectable(checked, enabled = !dimmed, role = Role.RadioButton) { onPick(choice) }
                    .padding(horizontal = space.s12, vertical = space.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(space.s12),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(1.dp))) {
                    Text(choice.label, Modifier.fillMaxWidth().testTag("keyboard-feel-${choice.setting}-name"), style = VeloTheme.type.body,
                        color = if (dimmed) c.disabled else c.text)
                    Text(choice.line, Modifier.fillMaxWidth().testTag("keyboard-feel-${choice.setting}-line"), style = caption,
                        color = if (dimmed) c.disabled else c.secondary)
                }
                if (checked) Icon(Icons.Default.Check, null, Modifier.testTag("keyboard-feel-check").size(space.s20), tint = if (dimmed) c.disabled else c.accent)
            }
        }
    }
}

/**
 * The Try it bar (board SetTyping): the workspace's key bar with [TryKeys] on the panes' black. Every press, release,
 * latch and repeat is seen, felt ([feel]) and heard ([sounds]) as on the workspace, from the same moments
 * ([KeyStrokes]); nothing is sent to a terminal. Ctrl latches, and lets go where the next key would have used it; a
 * double tap locks it until it is tapped again ([BarModifiers], #654). The sounds are kept ready while the bar is here.
 */
@Composable
private fun TryIt(s: Settings, sounds: TypingSounds, feel: KeyFeelPlayer, tap: AnsweringTap) {
    val layout = LocalKeyLayoutRules.current
    val groups = remember(layout) { TryKeys.associateWith(layout::group) }
    val modifierRules = LocalModifierLockRules.current
    val uptimeMillis = LocalUptimeMillis.current
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    val modifiers = remember(modifierRules, uptimeMillis, doubleTapMillis) { BarModifiers(modifierRules, uptimeMillis, doubleTapMillis) }
    val taps = remember(tap) { mapOf(TryTapKey to tap.shown) }
    val strokes = rememberKeyStrokes(feel, { stroke -> sounds.stroke(stroke, tryKeyPosition(stroke.key)) })
    val owner = remember { Any() }
    DisposableEffect(sounds) {
        sounds.barShown(owner, true)
        onDispose { sounds.barShown(owner, false) }
    }
    KeyBarBand(s, "keyboard-try", spacing = VeloTheme.medium(10.dp)) { radius ->
        Text("Try it", Modifier.testTag("keyboard-try-title").semantics { contentDescription = TryBarName; heading() },
            style = textAt(12f).paragraph(TryTitleLine), color = VeloTheme.surface.secondary)
        // One row whatever the window: the bar is a sample of keys, not the saved layout.
        KeyBar(TryKeys, modifiers.latched, Modifier, radius = radius, upright = false, locked = modifiers.locked,
            onTouch = { key, touch ->
                if (key == TryTapKey) tap.finger(touch)
                strokes.touch(key, groups.getValue(key), touch, key in REPEAT_KEYS, modifiers.touched(key, touch))
            },
            tag = "keyboard-try", spoken = ::tryKeyName, taps = taps) { key, repeated ->
            val tapped = if (key in StickyKeys) modifiers.tapped(key) else null
            strokes.sent(key, groups.getValue(key), repeated, key in REPEAT_KEYS, tapped != null && key !in tapped.latched)
            // Any other key uses what is armed, as on the workspace: a locked modifier stays.
            if (tapped != null) modifiers.state = tapped else modifiers.used()
        }
    }
}

/** The line of the Try it bar's title: 16 at 12, as the canvas sets it. */
private val TryTitleLine = (16f / 12f).em
