package io.github.yhzion.velo.ui

import androidx.compose.runtime.staticCompositionLocalOf

// The Arrows key's hold as the person sets it (#792): how long the key waits after the finger slid out of its dead
// zone before it sends the first arrow, and how far apart the arrows go while it holds — Up and Down apart from Left
// and Right, since a list moves a row at a time and a prompt a column. The core's rule takes the three (`Timing` in
// `native/src/input/ArrowStick.zig`); the bar gives them with each event, and these are the settings' choices.

/**
 * How long the Arrows key waits before its first send: the choices of Settings › Keyboard › Joystick › Repeat delay, in
 * the order the control draws them. [millis] is the fixed wait of a choice, null for [System]: the phone's own
 * long-press timeout, which Android's accessibility "Touch and hold delay" can lengthen, and which the key has waited
 * since it was written (#669). That is the default, so nothing changes until the person picks another. [saved] is the
 * value kept in the settings; neither it nor a choice's millis may change once shipped.
 */
enum class JoystickDelay(val saved: String, val millis: Long?) {
    System("system", null),
    Short("short", 250),
    Long("long", 600),
    Longest("longest", 900);

    /** What the control and a screen reader call the choice, on a phone whose long-press timeout is [systemMillis]. */
    fun label(systemMillis: Long): String = "${millis ?: systemMillis} ms"

    companion object {
        /** The delay a saved value stands for; a missing or unknown one is [System]. */
        fun parse(value: String?): JoystickDelay = entries.firstOrNull { it.saved == value } ?: System
    }
}

/**
 * How far apart the Arrows key's sends are while the finger holds toward one side of it: the choices of Settings ›
 * Keyboard › Joystick › Up and Down and Left and Right, in the order the control draws them. [millis] is what the
 * core's rule is given and [label] what the control draws; [saved] is the value kept in the settings. [Standard] is the
 * 60 ms of every held key of the bar (`KeyRepeatIntervalMillis`), which is what the key did before there was a setting.
 *
 * Nothing faster than [Standard] is offered: a held key's sound and haptic are planned on that 60 ms beat
 * (`KeyOnset.beat`, `KeyStrokes`), so a send between two places of it would be heard and felt late, on the next (#792).
 */
enum class JoystickInterval(val saved: String, val millis: Long, val label: String) {
    Standard("standard", 60, "60 ms"),
    Slow("slow", 120, "120 ms"),
    Slowest("slowest", 200, "200 ms");

    companion object {
        /** The interval a saved value stands for; a missing or unknown one is [Standard]. */
        fun parse(value: String?): JoystickInterval = entries.firstOrNull { it.saved == value } ?: Standard
    }
}

/**
 * The Arrows key's hold as the core's rule takes it (`ArrowStick.Timing`, #792): the [delayMillis] from the finger's
 * leaving the dead zone to the first send, then [verticalMillis] between sends toward Up or Down and [horizontalMillis]
 * between sends toward Left or Right. `Settings.joystickTiming` builds it from the three settings, giving
 * [JoystickDelay.System] the phone's own long-press timeout.
 */
data class JoystickTiming(val delayMillis: Long, val verticalMillis: Long, val horizontalMillis: Long)

/**
 * The Arrows key's hold for the bar drawn under it: the settings' in the workspace, null elsewhere — a preview's bar,
 * which has no settings behind it, holds the key as it always has (the phone's long-press timeout, and 60 ms).
 */
val LocalJoystickTiming = staticCompositionLocalOf<JoystickTiming?> { null }
