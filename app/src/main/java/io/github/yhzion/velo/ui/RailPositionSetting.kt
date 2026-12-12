package io.github.yhzion.velo.ui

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
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTheme

/**
 * Where the workspace rail sits (Workspace → Layout → Rail position); phone only, not sent with `app.setting`.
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
 * one that gives the answers the test chose. A `shakeSensor` is what the app knows of the sensor a shake is felt with:
 * the code [RailShakeSource.askSensor] answered (0 none), or [RailNative.SENSOR_UNKNOWN] before that answer
 * ([io.github.yhzion.velo.AppController.shakeSensor]); the core decides what each means.
 */
interface RailRules {
    /** Whether the rail is on the left for [position] and the side [savedOnLeft] that Dynamic keeps. */
    fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean): Boolean
    /** The settings that put the rail on the other side (the command palette, the switch actions). */
    fun flip(position: RailPosition, onLeft: Boolean): RailFlip
    /** The action that moves the rail now, or null when none does (a fixed position). */
    fun activeAction(position: RailPosition, action: RailSwitchAction, shakeSensor: Int): RailSwitchAction?
    /** The action the Switch action button shows for the saved [action]; the saved value is not changed. */
    fun shownAction(action: RailSwitchAction, shakeSensor: Int): RailSwitchAction
    /** Why the Switch action menu cannot pick [action] on this device, or [RailUnselectable.None] when it can. */
    fun unselectable(action: RailSwitchAction, shakeSensor: Int): RailUnselectable
    /** Whether picking [picked] in the Switch action menu saves it over the [saved] action. */
    fun savesPick(saved: RailSwitchAction, picked: RailSwitchAction, shakeSensor: Int): Boolean
    /** The side to save, true for the left, as the user changes the Rail position [from] one [to] another. */
    fun enter(from: RailPosition, to: RailPosition, savedOnLeft: Boolean): Boolean
}

/**
 * The settings a packed flip stands for ([RailNative.flip], `Flipped.pack` in `input/RailSide.zig`): the position's
 * code in the bits of [RailNative.FLIP_POSITION_MASK], and the left when [RailNative.FLIP_LEFT_BIT] is set.
 */
internal fun unpackRailFlip(packed: Int) =
    RailFlip(RailPosition.ofCode(packed and RailNative.FLIP_POSITION_MASK), packed and RailNative.FLIP_LEFT_BIT != 0)

/** The action of a code [RailNative.activeAction] gave, or null for [RailNative.NO_ACTION]. */
internal fun railActionOfCode(code: Int): RailSwitchAction? = if (code == RailNative.NO_ACTION) null else RailSwitchAction.ofCode(code)

/** The core's rail side rules ([RailNative]). A call whose values share a type names them: JNI takes them by position alone. */
object NativeRailRules : RailRules {
    override fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean) = RailNative.effectiveOnLeft(position.code, savedOnLeft)
    override fun flip(position: RailPosition, onLeft: Boolean) = unpackRailFlip(RailNative.flip(position.code, onLeft))
    override fun activeAction(position: RailPosition, action: RailSwitchAction, shakeSensor: Int) =
        railActionOfCode(RailNative.activeAction(position = position.code, action = action.code, shakeSensor = shakeSensor))
    override fun shownAction(action: RailSwitchAction, shakeSensor: Int) =
        RailSwitchAction.ofCode(RailNative.shownAction(action = action.code, shakeSensor = shakeSensor))
    override fun unselectable(action: RailSwitchAction, shakeSensor: Int) =
        RailUnselectable.ofCode(RailNative.unselectable(action = action.code, shakeSensor = shakeSensor))
    override fun savesPick(saved: RailSwitchAction, picked: RailSwitchAction, shakeSensor: Int) =
        RailNative.savesPick(saved = saved.code, picked = picked.code, shakeSensor = shakeSensor)
    override fun enter(from: RailPosition, to: RailPosition, savedOnLeft: Boolean) =
        RailNative.enter(from = from.code, to = to.code, savedOnLeft = savedOnLeft)
}

/** The line under Shake in the Switch action menu on a device that has no motion sensor to feel a shake ([RailUnselectable.NoMotionSensor]). */
const val NoMotionSensorNote = "No motion sensor on this device"

/**
 * The Rail position row of the Layout card: Left, Right or Dynamic, and in Dynamic the Switch action row under it.
 * The [rules] say which action the button shows and which choices can be picked on this device ([shakeSensor]); one
 * that cannot is listed but cannot be picked, with the reason's note under it ([RailUnselectable.note]). They also say
 * what a choice saves: the side to keep as the position changes ([RailRules.enter]: entering Dynamic keeps the rail
 * where it is), and whether a picked action is saved ([RailRules.savesPick]). The choices are kept on this phone only.
 */
@Composable
internal fun RailPositionSetting(s: Settings, rules: RailRules, shakeSensor: Int) {
    WorkspaceChoice("Rail position", RailCaption, tag = "workspace-rail-position") {
        VeloSegmented(RailPosition.entries, s.railPosition, { it.label }, Modifier.testTag("workspace-rail-position-options"),
            cellPadding = VeloTheme.space.s16, optionTag = { "workspace-rail-position-${it.saved}-option" }, onPick = { to ->
                s.saveRailOnLeft(rules.enter(s.railPosition, to, s.railOnLeft))
                s.saveRailPosition(to)
            })
    }
    if (s.railPosition == RailPosition.Dynamic) {
        GroupDivider()
        RailSwitchActionRow(rules.shownAction(s.railSwitchAction, shakeSensor), { rules.unselectable(it, shakeSensor) },
            onPick = { if (rules.savesPick(s.railSwitchAction, it, shakeSensor)) s.saveRailSwitchAction(it) })
    }
}

/**
 * The Switch action row: its name and the [shown] action, which a menu changes. A choice the core says is
 * [unselectable] is listed but cannot be picked, with the reason's note under it. Every choice picked reaches [onPick],
 * which saves it only when the core says so (a saved Shake shown as the double tap stays saved when the double tap is
 * picked).
 */
@Composable
private fun RailSwitchActionRow(shown: RailSwitchAction, unselectable: (RailSwitchAction) -> RailUnselectable, onPick: (RailSwitchAction) -> Unit) {
    // A test draws the menu open, as the board that shows it does (SettingsOpen).
    val opensMenu = LocalSettingsOpen.current.railSwitchActionMenu
    var choosing by remember { mutableStateOf(opensMenu) }
    WorkspaceChoice("Switch action", SwitchCaption, tag = "workspace-rail-switch-action", saidByControl = true) {
        Box {
            // Keep the full gesture in the menu and spoken description. The selected value shares a row with its label.
            val value = if (shown == RailSwitchAction.LongPressSidebar) "Hold sidebar button" else shown.label
            MenuButton(value, { choosing = true }, contentDescription = "Switch action: ${shown.label}. $SwitchCaption", tag = "workspace-rail-switch-action-menu")
            SelectMenu(choosing, { choosing = false }, RailSwitchAction.entries, shown, { it.label },
                modifier = Modifier.testTag("select-menu"),
                onPick = onPick,
                optionTag = { "select-menu-option-${it.saved}" },
                enabled = { unselectable(it) == RailUnselectable.None },
                note = { unselectable(it).note })
        }
    }
}
