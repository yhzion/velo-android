package io.github.yhzion.velo.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.github.yhzion.velo.RailNative
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.MenuButton
import io.github.yhzion.velo.ui.theme.SelectMenu
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.VeloSegmented

/**
 * Where the workspace rail sits (Appearance → Interface → Rail position); phone only, not sent with `app.setting`.
 * It ties the [saved] string and the [label] to the core's [code] (`input/RailSide.zig`, `Position`).
 */
enum class RailPosition(
    /** The value kept in the settings. */
    val saved: String,
    /** The label on the control. */
    val label: String,
    /** The value the core's rules take and give ([RailRules]). */
    val code: Int,
) {
    Left("left", "Left", 0), Right("right", "Right", 1), Dynamic("dynamic", "Dynamic", 2);

    companion object {
        /** The position a saved value stands for; a missing or unknown one is [Right]. */
        fun parse(value: String?): RailPosition = entries.firstOrNull { it.saved == value } ?: Right
        /** The position of a code the core gave; an unknown one is [Right], as in the core (`Position.fromCode`). */
        fun ofCode(code: Int): RailPosition = entries.firstOrNull { it.code == code } ?: Right
    }
}

/**
 * What moves the rail to the other side while the [RailPosition] is [RailPosition.Dynamic]. It ties the [saved]
 * string and the [label] to the core's [code] (`input/RailSide.zig`, `Action`).
 */
enum class RailSwitchAction(
    /** The value kept in the settings. */
    val saved: String,
    /** The label in the menu and on its button. */
    val label: String,
    /** The value the core's rules take and give ([RailRules]). */
    val code: Int,
) {
    DoubleTapRail("double-tap-rail", "Double tap rail", 0),
    LongPressSidebar("long-press-sidebar", "Long press sidebar button", 1),
    Shake("shake", "Shake", 2);

    companion object {
        /** The action a saved value stands for; a missing or unknown one is [DoubleTapRail]. */
        fun parse(value: String?): RailSwitchAction = entries.firstOrNull { it.saved == value } ?: DoubleTapRail
        /** The action of a code the core gave; an unknown one is [DoubleTapRail], as in the core (`Action.fromCode`). */
        fun ofCode(code: Int): RailSwitchAction = entries.firstOrNull { it.code == code } ?: DoubleTapRail
    }
}

/**
 * Why the Switch action menu cannot pick an action on this device ([RailRules.unselectable]), or [None] when it can.
 * It ties the core's [code] (`input/RailSide.zig`, `Unselectable`) to the [note] the menu shows under the action.
 */
enum class RailUnselectable(
    /** The value the core gives. */
    val code: Int,
    /** The line under the action in the menu, or null for none. */
    val note: String?,
) {
    None(0, null), NoMotionSensor(1, NoMotionSensorNote);

    companion object {
        /** The reason of a code the core gave; an unknown one is [None], so the action can be picked. */
        fun ofCode(code: Int): RailUnselectable = entries.firstOrNull { it.code == code } ?: None
    }
}

/** The settings after the rail moved to the other side ([RailRules.flip]): save both. */
data class RailFlip(val position: RailPosition, val onLeft: Boolean)

/**
 * The rail side rules. The app's are the core's ([NativeRailRules]); a JVM test, which cannot load the core, passes
 * one that gives the answers the test chose.
 */
interface RailRules {
    /** Whether the rail is on the left for [position] and the side [savedOnLeft] that Dynamic keeps. */
    fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean): Boolean
    /** The settings that put the rail on the other side (the command palette, the switch actions). */
    fun flip(position: RailPosition, onLeft: Boolean): RailFlip
    /** The action that moves the rail now, or null when none does (a fixed position). */
    fun activeAction(position: RailPosition, action: RailSwitchAction, shakeAvailable: Boolean): RailSwitchAction?
    /** The action the Switch action button shows for the saved [action]; the saved value is not changed. */
    fun shownAction(action: RailSwitchAction, shakeAvailable: Boolean): RailSwitchAction
    /** Why the Switch action menu cannot pick [action] on this device, or [RailUnselectable.None] when it can. */
    fun unselectable(action: RailSwitchAction, shakeAvailable: Boolean): RailUnselectable
}

/**
 * The settings a packed flip stands for ([RailNative.flip], `Flipped.pack` in `input/RailSide.zig`): the position's
 * code in the bits of [RailNative.FLIP_POSITION_MASK], and the left when [RailNative.FLIP_LEFT_BIT] is set.
 */
internal fun unpackRailFlip(packed: Int) =
    RailFlip(RailPosition.ofCode(packed and RailNative.FLIP_POSITION_MASK), packed and RailNative.FLIP_LEFT_BIT != 0)

/** The action of a code [RailNative.activeAction] gave, or null for [RailNative.NO_ACTION]. */
internal fun railActionOfCode(code: Int): RailSwitchAction? = if (code == RailNative.NO_ACTION) null else RailSwitchAction.ofCode(code)

/** The core's rail side rules ([RailNative]). */
object NativeRailRules : RailRules {
    override fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean) = RailNative.effectiveOnLeft(position.code, savedOnLeft)
    override fun flip(position: RailPosition, onLeft: Boolean) = unpackRailFlip(RailNative.flip(position.code, onLeft))
    override fun activeAction(position: RailPosition, action: RailSwitchAction, shakeAvailable: Boolean) =
        railActionOfCode(RailNative.activeAction(position.code, action.code, shakeAvailable))
    override fun shownAction(action: RailSwitchAction, shakeAvailable: Boolean) =
        RailSwitchAction.ofCode(RailNative.shownAction(action.code, shakeAvailable))
    override fun unselectable(action: RailSwitchAction, shakeAvailable: Boolean) =
        RailUnselectable.ofCode(RailNative.unselectable(action.code, shakeAvailable))
}

/** The line under Shake in the Switch action menu on a device that has no motion sensor to feel a shake ([RailUnselectable.NoMotionSensor]). */
const val NoMotionSensorNote = "No motion sensor on this device"

/**
 * Whether the device has a motion sensor a shake can be felt with: linear acceleration, or else the accelerometer.
 * The app asks it once ([io.github.yhzion.velo.AppController.shakeAvailable]).
 */
fun hasMotionSensor(context: Context): Boolean {
    val sensors = context.getSystemService(SensorManager::class.java) ?: return false
    return sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION) != null || sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
}

/**
 * The Rail position row of the Interface card: Left, Right or Dynamic, and in Dynamic the Switch action row under it.
 * The [rules] say which action the button shows and which choices can be picked on this device ([shakeAvailable]); one
 * that cannot is listed but cannot be picked, with the reason's note under it ([RailUnselectable.note]). The choices are
 * kept on this phone only.
 */
@Composable
internal fun RailPositionSetting(s: Settings, rules: RailRules, shakeAvailable: Boolean) {
    SettingRow("Rail position", tag = "appearance-rail-position") {
        VeloSegmented(RailPosition.entries, s.railPosition, { it.label }, Modifier.testTag("appearance-rail-position-options"),
            optionTag = { "appearance-rail-position-${it.saved}-option" }, onPick = s::saveRailPosition)
    }
    if (s.railPosition == RailPosition.Dynamic) {
        GroupDivider()
        RailSwitchActionRow(rules.shownAction(s.railSwitchAction, shakeAvailable), { rules.unselectable(it, shakeAvailable) },
            s::saveRailSwitchAction)
    }
}

/**
 * The Switch action row: its name and the [shown] action, which a menu changes. A choice the core says is
 * [unselectable] is listed but cannot be picked, with the reason's note under it. Only another action than the shown
 * one reaches [onPick], so a saved action shown as another (a Shake without a sensor) is kept until another action is
 * picked.
 */
@Composable
private fun RailSwitchActionRow(shown: RailSwitchAction, unselectable: (RailSwitchAction) -> RailUnselectable, onPick: (RailSwitchAction) -> Unit) {
    // A test draws the menu open, as the board that shows it does (SettingsOpen).
    val opensMenu = LocalSettingsOpen.current.railSwitchActionMenu
    var choosing by remember { mutableStateOf(opensMenu) }
    SettingRow("Switch action", tag = "appearance-rail-switch-action", saidByControl = true) {
        Box {
            MenuButton(shown.label, { choosing = true }, contentDescription = "Switch action: ${shown.label}", tag = "appearance-rail-switch-action-menu")
            SelectMenu(choosing, { choosing = false }, RailSwitchAction.entries, shown, { it.label },
                modifier = Modifier.testTag("select-menu"),
                onPick = { choice -> if (choice != shown) onPick(choice) },
                optionTag = { "select-menu-option-${it.saved}" },
                enabled = { unselectable(it) == RailUnselectable.None },
                note = { unselectable(it).note })
        }
    }
}
