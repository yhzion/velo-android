package io.github.yhzion.velo.ui

import android.widget.Toast
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.toOffset
import io.github.yhzion.velo.AppColorScheme
import io.github.yhzion.velo.LocalAppAppearance
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TerminalPalette
import io.github.yhzion.velo.VeloApplication
import io.github.yhzion.velo.ui.icon.ShellIconTheme
import io.github.yhzion.velo.ui.icon.TabIconColorMode
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.LocalOverlayCount
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.MenuButton
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.SelectMenu
import io.github.yhzion.velo.ui.theme.SettingMenuRow
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.choiceFocus
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.saidBy
import io.github.yhzion.velo.ui.theme.segmentRow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

internal const val OverviewCaption = "Arrange tab previews."
internal const val RailCaption = "Dynamic can switch sides."
internal const val SwitchCaption = "What moves the rail to the other side."
internal const val LastTabCaption = "Keep leaves it open. Close closes it too."
internal const val CONFIRM_CLOSE = "Confirm before closing"
// Never asks about nothing, so the row itself says when no close can be taken back: with Undo Close lasts at Off, or on a server without it.
internal const val ConfirmCloseCaption = "Automatic closes idle shells at once. Without Undo Close, a close is final."
internal const val BalanceCaption = "Only for changes on this phone."
internal const val TintCaption = "Workspace and Settings take the look’s tint."
// Not "does not apply": space-free search would read "not apply" as "tap" and find this row for the key bar's taps.
internal const val TintServerColorsNote = "Tint has no effect while this appearance uses Server colors."

/** Keep a workspace setting's explanation with its title in both layouts. */
@Composable
internal fun WorkspaceChoice(label: String, caption: String, tag: String, saidByControl: Boolean = false, control: @Composable () -> Unit) {
    SettingRow(label, tag = tag, saidByControl = saidByControl, caption = caption, control = control)
}

/**
 * The core setting that carries how long a close is held for Undo Close (#793): the seconds of
 * [UndoCloseLasts], 0 for Off.
 */
internal const val UNDO_CLOSE_SETTING = "undoCloseSecs"

@Composable
internal fun InterfaceSettings(host: SettingsHost, session: SettingsSession) {
    val s = host.settings
    Column(Modifier.fillMaxWidth().testTag("workspace-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Appearance", Modifier.testTag("appearance-interface-header"), first = true)
        GroupCard(Modifier.testTag("appearance-interface-group")) {
            InterfaceSize(s)
            GroupDivider()
            InterfaceColorScheme(s)
            GroupDivider()
            InterfaceTint(s)
        }
        GroupHeader("Toolbar", Modifier.testTag("workspace-layout-header"))
        GroupCard(Modifier.testTag("workspace-layout-group")) {
            RailPositionSetting(s, host.railRules, host.shakeSensor)
            GroupDivider()
            NavigationRow(SettingsLevel.CustomizeTabs.title, { session.openLevel(SettingsLevel.CustomizeTabs) },
                tag = "workspace-customize-tabs")
        }
        GroupHeader("Overview", Modifier.testTag("workspace-overview-header"))
        GroupCard(Modifier.testTag("workspace-overview-group")) {
            OverviewLayoutSetting(s)
            GroupDivider()
            SwitchRow("Show New Tab card", s.overviewNewTabCard, s::saveOverviewNewTabCard, tag = "workspace-overview-new-tab-card")
            GroupDivider()
            SwitchRow("Show New Session chip", s.overviewNewSessionChip, s::saveOverviewNewSessionChip, tag = "workspace-overview-new-session-chip")
        }
        GroupHeader("Panes", Modifier.testTag("workspace-panes-header"))
        GroupCard(Modifier.testTag("workspace-panes-group")) {
            PaneAppearance(host)
            GroupDivider()
            NavigationRow(SettingsLevel.CustomizePanes.title, { session.openLevel(SettingsLevel.CustomizePanes) },
                tag = "workspace-customize-panes")
        }
        GroupHeader("Closing", Modifier.testTag("workspace-undo-header"))
        GroupCard(Modifier.testTag("workspace-undo-group")) {
            ConfirmCloseRow(s)
            GroupDivider()
            SettingMenuRow("Undo Close lasts", "workspace-undo-close", UndoCloseLasts.entries, s.undoCloseLasts, { it.label },
                optionTag = { "workspace-undo-close-${it.saved}-option" }) { lasts ->
                s.saveUndoCloseLasts(lasts)
                // Every remote's core hears it: the next close anywhere is held for that time.
                host.pushSetting(UNDO_CLOSE_SETTING, lasts.secs)
            }
        }
    }
}

/**
 * Confirm before closing (#1333), [ConfirmClose]; kept on this phone only. A menu as the row under it has, since the
 * three choices side by side do not fit beside the label on a phone.
 */
@Composable
private fun ConfirmCloseRow(s: Settings) {
    val tag = "workspace-confirm-close"
    var choosing by remember { mutableStateOf(false) }
    WorkspaceChoice(CONFIRM_CLOSE, ConfirmCloseCaption, tag = tag, saidByControl = true) {
        Box {
            val value = s.confirmClose.label
            MenuButton(value, { choosing = true }, contentDescription = "$CONFIRM_CLOSE: $value. $ConfirmCloseCaption", tag = "$tag-menu")
            SelectMenu(choosing, { choosing = false }, ConfirmClose.entries, s.confirmClose, { it.label }, s::saveConfirmClose,
                modifier = Modifier.testTag("$tag-options"), optionTag = { "$tag-${it.saved}-option" }, spoken = { it.label })
        }
    }
}

@Composable
private fun InterfaceColorScheme(settings: Settings) {
    val context = LocalContext.current
    val tag = "appearance-color-scheme"
    SettingRow("Color scheme", tag = tag) {
        SchemeOptions(tag, LocalAppAppearance.current.scheme) { choice ->
            val app = context.applicationContext as? VeloApplication
            if (app?.selectAppColorScheme(settings, choice) != true) {
                Toast.makeText(context, "Couldn’t save color scheme", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/**
 * Tint with theme (#1115): the workspace and Settings take the colors of the current appearance's terminal look.
 * Server colors has no colors to give, so the switch is disabled and shows off in that slot. The saved choice
 * returns when a look is applied.
 */
@Composable
private fun InterfaceTint(settings: Settings) {
    val server = settings.terminalPalettes.slot(LocalAppAppearance.current).active == TerminalPalette.Remote
    SwitchRow("Tint with theme", settings.tintWithTheme && !server, settings::saveTintWithTheme,
        subtitle = if (server) TintServerColorsNote else TintCaption, enabled = !server, readableWhenDisabled = true,
        tag = "appearance-tint-with-theme", subtitleLine = CaptionLine)
}

/** The nodes survive a page jump. Their right to scroll the page and finish a key press does not. */
private class SchemeOption {
    val focus = FocusRequester()
    val reveal = BringIntoViewRequester()
    val interactions = MutableInteractionSource()
    var layout: LayoutCoordinates? = null

    // Read the clipped bounds at dispatch, including scrolls that never caused recomposition.
    // Compare both rectangles in the same pass. After a fold localToWindow can
    // still reflect the previous placement. A sliver without the label is not enough.
    fun visibleCenter(): Offset? {
        val box = layout?.takeIf { it.isAttached } ?: return null
        val center = box.boundsInWindow(clipBounds = false).center
        return box.size.center.toOffset().takeIf { center in box.boundsInWindow() }
    }
}

private class SchemeKeyboard {
    // A focus gain or a fresh key can claim the choice even after a jump elsewhere.
    var claimed by mutableStateOf<SchemeOption?>(null)
        private set
    var revealRequest by mutableIntStateOf(0)
        private set
    private val presses = mutableMapOf<Key, PressInteraction.Press>()

    fun claim(option: SchemeOption?) {
        if (claimed === option) return
        cancel()
        claimed = option
    }

    fun cancel() {
        for (press in presses.values) claimed?.interactions?.tryEmit(PressInteraction.Cancel(press))
        presses.clear()
    }

    // Handle both halves of an activation here. Swallowing just the release would
    // leave selectable pressed. Pointer and accessibility clicks still go to selectable.
    fun key(event: KeyEvent, option: SchemeOption, active: Boolean, pick: () -> Unit): Boolean {
        val key = event.key
        if (key != Key.Enter && key != Key.NumPadEnter && key != Key.Spacebar && key != Key.DirectionCenter) return false
        if (!active) {
            cancel()
            return true
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            claim(option)
            if (key in presses) return true
            val center = option.visibleCenter()
            if (center == null) {
                // This press only asks to see the choice. Its release cannot select it.
                revealRequest++
                return true
            }
            val press = PressInteraction.Press(center)
            presses[key] = press
            option.interactions.tryEmit(press)
        } else if (event.type == KeyEventType.KeyUp && claimed === option) {
            val press = presses.remove(key) ?: return true
            if (option.visibleCenter() != null && !event.nativeKeyEvent.isCanceled) {
                option.interactions.tryEmit(PressInteraction.Release(press))
                pick()
            } else option.interactions.tryEmit(PressInteraction.Cancel(press))
        }
        return true
    }
}

// A new measurement can request a reveal only for the navigation that measured it.
private class SchemeLayout(val owner: SchemeKeyboard)

/** Use the shared segment geometry, with a focus target per choice. Moving the page between
 * layouts detaches the buttons, and the one with keyboard focus need not be selected. */
@Composable
private fun SchemeOptions(tag: String, selected: AppColorScheme, onPick: (AppColorScheme) -> Unit) {
    val choices = AppColorScheme.entries
    val targets = remember { choices.associateWith { SchemeOption() } }
    // A repeat link can leave the same node focused without another focus event.
    // Only pending reveals and presses belong to the old navigation.
    var focused by remember { mutableStateOf<SchemeOption?>(null) }
    val shown = LocalShownSetting.current
    val keyboard = remember(shown) { SchemeKeyboard() }
    val session = LocalSettingsSession.current
    // The session can accept a new jump before its request reaches this row.
    fun destination() = session?.shown ?: shown
    fun isCurrent() = destination() === shown
    // Capture before detach. A jump to this row keeps the actual focus throughout
    // the jump. Other destinations require a fresh claim in the current navigation.
    val beforeDetach = focused
    val claimed = keyboard.claimed
    fun retained() = beforeDetach?.takeIf { destination()?.initial == tag || (isCurrent() && claimed === it) }
    val window = LocalSettingsWindowSize.current ?: settingsWindowSize()
    val density = LocalDensity.current
    LaunchedEffect(keyboard, window, density, VeloTheme.uiSize) {
        if (focused == null) retained()?.focus?.requestFocus()
    }

    val space = VeloTheme.space
    val colors = VeloTheme.surface
    val inset = VeloTheme.sizes.cellInset
    val style = VeloTheme.type.segmentLabel
    val measurer = rememberTextMeasurer()
    val labels = choices.map { measurer.measure(it.name, style, softWrap = false).size }
    val input = LocalInputModeManager.current
    val page = LocalPageScroll.current
    val overlays = LocalOverlayCount.current
    // A dialog can retain its focused node when another window gets the keys.
    // Observe losses, since the initial window state can precede the first focus dispatch.
    val owner = LocalWindowInfo.current
    var lostWindowFocus by remember(owner) { mutableStateOf(false) }
    LaunchedEffect(owner) {
        snapshotFlow { owner.isWindowFocused }.drop(1).collect { lostWindowFocus = !it }
    }
    fun active() = !lostWindowFocus && (overlays?.open ?: 0) == 0
    DisposableEffect(keyboard, active()) {
        onDispose { keyboard.cancel() }
    }
    BoxWithConstraints(Modifier.testTag("$tag-options").selectableGroup()) {
        val row = with(density) {
            val check = space.s16.roundToPx()
            segmentRow(labels.map { it.width + check + space.s4.roundToPx() },
                maxOf(check, labels.maxOf { it.height }), constraints.maxWidth, false,
                VeloTheme.sizes.segmentHeight.roundToPx(), inset.roundToPx(), space.s8.roundToPx(),
                space.s4.roundToPx(), MinTouch.roundToPx())
        }
        // Changing destinations cancels the old work but does not itself request
        // a scroll. Only a measured reflow or a new key can do that.
        val layout = remember(constraints.maxWidth, row == null, density, VeloTheme.uiSize, page?.state?.viewportSize) {
            SchemeLayout(keyboard)
        }
        LaunchedEffect(keyboard, keyboard.revealRequest, layout) {
            val target = retained() ?: return@LaunchedEffect
            if (layout.owner !== keyboard && keyboard.revealRequest == 0) return@LaunchedEffect
            if (input.inputMode != InputMode.Keyboard) return@LaunchedEffect
            // The row owns its jump. A scroll at an intermediate width can outlast that layout.
            fun ownsFocus() = isCurrent() && focused === target
            snapshotFlow {
                !ownsFocus() || (active() && shown?.pendingTag != tag && page?.state?.isScrollInProgress != true)
            }.first { it }
            if (ownsFocus() && input.inputMode == InputMode.Keyboard) target.reveal.bringIntoView()
        }
        val shape = if (row == null) rounded(VeloTheme.radii.small) else Capsule
        @Composable
        fun option(choice: AppColorScheme, bounds: Modifier) {
            val target = targets.getValue(choice)
            val picked = choice == selected
            val ink = if (picked) colors.onGlass else VeloTheme.colors.textOnRaised
            val face = if (row == null) Modifier.heightIn(min = MinTouch) else Modifier.height(with(density) { row.cell.toDp() })
            // Only the ripple and the face are rounded. The whole touch target takes a tap.
            Box(bounds.bringIntoViewRequester(target.reveal).focusRequester(target.focus)
                .onGloballyPositioned { target.layout = it }
                .onFocusChanged {
                    if (it.isFocused) {
                        focused = target
                        keyboard.claim(target)
                    } else if (focused === target) {
                        focused = null
                        keyboard.claim(null)
                    }
                }
                .onPreviewKeyEvent { keyboard.key(it, target, isCurrent() && active()) { onPick(choice) } }
                .choiceFocus(shape)
                .selectable(picked, interactionSource = target.interactions, indication = null, role = Role.RadioButton) { onPick(choice) }
                .semantics { contentDescription = choice.name }, contentAlignment = Alignment.Center) {
                Row(Modifier.fillMaxWidth().then(face).testTag("$tag-${choice.name.lowercase()}")
                    .clip(shape).background(if (picked) colors.glassSelected else Color.Transparent)
                    .indication(target.interactions, LocalIndication.current)
                    .then(if (row == null) Modifier.padding(horizontal = space.s12, vertical = space.s8) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(space.s4, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (picked && row != null) Icon(Icons.Default.Check, null, Modifier.size(space.s16), tint = ink)
                    Text(choice.name, Modifier.then(if (row == null) Modifier.weight(1f) else Modifier).saidBy(choice.name),
                        style = style, color = ink)
                    if (row == null) {
                        if (picked) Icon(Icons.Default.Check, null, Modifier.size(space.s16), tint = ink)
                        else Spacer(Modifier.size(space.s16))
                    }
                }
            }
        }
        if (row != null) {
            Spacer(Modifier.matchParentSize().wrapContentHeight().height(with(density) { row.track.toDp() })
                .background(colors.glass, Capsule))
        }
        // Insets can change the available width independently of the host window. Keep
        // each selectable in the same composition slot as the choices wrap into a list.
        FlowRow(
            modifier = if (row == null) Modifier else Modifier.padding(horizontal = inset),
            maxItemsInEachRow = if (row == null) 1 else choices.size,
        ) {
            for ((i, choice) in choices.withIndex()) {
                val bounds = if (row == null) Modifier.fillMaxWidth()
                    else with(density) { Modifier.width(row.widths[i].toDp()).height(row.touch.toDp()) }
                option(choice, bounds)
            }
        }
    }
}

@Composable
internal fun CustomizeTabs(s: Settings) {
    Column(Modifier.fillMaxWidth().testTag("customize-tabs-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Tab icons", Modifier.testTag("appearance-icons-header"), first = true)
        GroupCard(Modifier.testTag("appearance-icons-group")) {
            SettingMenuRow("Show colored icons", "appearance-icon-color", TabIconColorMode.entries, s.tabIconColorMode,
                { it.label }, optionTag = { "appearance-icon-color-${it.saved}" }, onPick = s::saveTabIconColorMode)
            GroupDivider()
            SettingMenuRow("Shell icon color", "appearance-shell-theme", ShellIconTheme.entries, s.shellIconTheme,
                { it.label }, optionTag = { "appearance-shell-theme-${it.saved}" }, onPick = s::saveShellIconTheme)
        }
        GroupHeader("Closing tabs", Modifier.testTag("workspace-closing-header"))
        GroupCard {
            WorkspaceChoice("Session on last tab closed", LastTabCaption, tag = "workspace-last-tab") {
                VeloSegmented(LastTabClose.entries, s.lastTabClose, { it.label }, Modifier.testTag("workspace-last-tab-options"),
                    optionTag = { "workspace-last-tab-${it.saved}-option" }, onPick = s::saveLastTabClose)
            }
        }
        GroupHeader("Gestures", Modifier.testTag("fullscreen-gestures-header"))
        GroupCard {
            SwitchRow(FourFingerSetting, s.fourFingerFullScreen, s::saveFourFingerFullScreen,
                subtitle = FourFingerHint, paragraph = true, tag = FourFingerTag)
        }
    }
}

@Composable
internal fun CustomizePanes(host: SettingsHost) {
    val s = host.settings
    Column(Modifier.fillMaxWidth().testTag("customize-panes-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Splits & focus", Modifier.testTag("workspace-splits-header"), first = true)
        GroupCard {
            SwitchRow("Balance splits after opening or closing", s.autoBalanceSplits, { on ->
                s.saveAutoBalanceSplits(on)
                // Every remote's core hears it: the core balances after this phone's own split or close.
                host.pushSetting("autoBalanceSplits", on)
            }, subtitle = BalanceCaption, tag = "workspace-auto-balance")
        }
        GroupHeader("Floating windows", Modifier.testTag("workspace-floating-header"))
        GroupCard { CapsuleCornerRow(shownCorner(s.capsuleCorner), s::saveCapsuleCorner) }
    }
}
