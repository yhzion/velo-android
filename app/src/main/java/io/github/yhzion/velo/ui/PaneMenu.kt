package io.github.yhzion.velo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.R
import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.shellBlock
import io.github.yhzion.velo.core.takesInput
import io.github.yhzion.velo.ui.theme.MenuDivider
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloTheme

/** A paste the menu asks about before it is sent: the dialog's [title] ([pasteQuestion]) and the clipboard's [text]. */
private class PasteAsked(val title: String, val text: String)

/**
 * The menu of the pane [block] ([paneMenu]), opened by the keyboard picker or the rail.
 * Every item acts on that pane. A paste that must be confirmed ([pasteQuestion]) shows its dialog
 * in the menu's place: the menu counts as open until the dialog is answered. [onMoveToNewTab]
 * moves the pane out as the overview's New Tab card does, so that its notice and Undo follow.
 * Forward Port… only closes the menu: [onForwardPort] opens the workspace's dialog for the pane.
 * [onCloseOthers] closes the tab's other panes, asked about first or not (#663, #1333). [onRename] opens the dialog that names the pane
 * (#665); without it the menu has no Rename Pane…. A pane of another creator than Rex's terminal (#1220) has none of
 * what works through that creator alone: Compose…, Forward Port… ([needsShell]) and Pane notifications…. Its Paste
 * takes text alone, asked about as a terminal without bracketed paste is, and none while its plugin is unavailable.
 * Block Actions… is such a pane's alone (#1388): the list of what the block can do takes the menu's place. An action
 * that opens a text field in the block is typed into it by [onTypeInto], which brings up the keyboard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PaneMenu(
    window: WindowInfo, block: String, onDismiss: () -> Unit, conn: HostConnection,
    onCopyMode: (String) -> Unit,
    onAutoSplit: (String) -> Unit, onFind: (String) -> Unit, onNotifications: (String) -> Unit, onClose: (String) -> Unit,
    onCloseOthers: (tab: String, block: String) -> Unit, onCompose: (String, String) -> Unit, showing: (() -> Unit) -> () -> Unit,
    keyboard: Boolean = false, expanded: Boolean = true, onMoveToTab: ((String) -> Unit)? = null, onMoveToNewTab: (String) -> Unit,
    onForwardPort: (String) -> Unit,
    beforePaste: () -> Boolean = { false }, onRename: ((String) -> Unit)? = null, onTypeInto: (block: String, text: String) -> Unit = { _, _ -> },
) {
    val panes = tabBlocks(window)
    val label = paneLabel(panes, block) ?: return
    val context = LocalContext.current
    val floating = window.floating.any { it.block == block }
    val zoomed = window.zoomed == block
    // Without the titles ([HostConnection.steady]), which the menu does not show: a new one does not compose it again.
    val session = conn.steady.session
    val mutedTabs = conn.store.mutedTabs
    val muted = mutedTabs.isMuted(conn.url, window.id)
    val canCompose = expanded && session != null && conn.steady.showsComposerPane(session, block)
    val paneRow = if (expanded && session != null) window.paneRow(conn.steady, session, block) else null
    val shell = conn.steady.shellBlock(block)
    // Kept by the menu, which stays open (unseen) while it asks; closing the menu, or another pane, ends the question.
    var pasteAsked by retain(block, expanded) { mutableStateOf<PasteAsked?>(null) }
    var actionsAsked by retain(block, expanded) { mutableStateOf<BlockActionsAsked?>(null) }
    // Every action changes or reads the panes, so it follows the compact rule; Close may open its dialog first.
    fun act(f: () -> Unit) = showing { onDismiss(); f() }()
    fun perform(action: PaneAction) = when (action) {
        is PaneSplit, PaneAction.Float, PaneAction.Dock, PaneAction.RestoreInNewTab, PaneAction.NewFloating,
        PaneAction.Minimize, PaneAction.Zoom, PaneAction.Restore -> act { runPaneLayoutAction(action, block, conn::op, onClose, onAutoSplit) }
        // The list is asked for at the tap: it is what the block can do in its state then.
        PaneAction.BlockActions -> actionsAsked = BlockActionsAsked().also { asked -> conn.blockActions(block) { asked.answer = it } }
        // On the tab, not the pane: the core works the ratios out from the tab's layout (#324).
        PaneAction.Balance -> act { conn.op("balanceSplits", "window" to window.id) }
        // A pane move, which tells of itself and offers Undo as a move across the overview does.
        PaneAction.MoveToNewTab -> act { onMoveToNewTab(block) }
        // The picker takes over from the menu, so the menu only closes; it is no layout command.
        PaneAction.MoveToTab -> { onDismiss(); onMoveToTab?.invoke(block) }
        PaneAction.MarkUnread -> {
            session?.let { conn.activityReadState.manual.mark(UnreadTarget(it, window.id, block)) }
            onDismiss()
        }
        PaneAction.MarkRead -> {
            paneRow?.let { conn.activityReadState.markRead(it, conn.connected) }
            onDismiss()
        }
        PaneAction.Mute -> { mutedTabs.mute(conn.url, window.id); onDismiss() }
        PaneAction.Unmute -> { mutedTabs.unmute(conn.url, window.id); onDismiss() }
        PaneAction.Copy -> act { copyPane(context, conn, block) }
        // The ID itself, as `rex` and an agent take it.
        PaneAction.CopyId -> act { copyToClipboard(context, block) }
        PaneAction.Rename -> { onDismiss(); onRename?.invoke(block) }
        // What the keyboard composes goes first ([TerminalInputView.finishCompositionBeforePaste]); a keyboard
        // paste that waits for its question keeps the pane, and the menu only closes.
        PaneAction.Paste -> if (beforePaste()) onDismiss() else {
            // A file another app copied goes as the toolbar's Paste sends it (#109); a text clip as before. A pane of
            // another creator takes no upload (#1220): it is told so, and nothing is sent.
            val file = clipboardFile(context)
            if (file != null) act { pasteFileIntoPane(context, conn, block, file) } else {
                val text = clipboardText(context)
                val title = pasteQuestion(text, conn.pastesBracketed(block))
                if (title != null) pasteAsked = PasteAsked(title, text)
                else act { if (text.isNotEmpty()) conn.paste(block, text, confirmed = false) }
            }
        }
        // The workspace lists the pane's ports in its own dialog, so the menu only closes; it is no layout command.
        PaneAction.ForwardPort -> { onDismiss(); onForwardPort(block) }
        PaneAction.Compose -> { onDismiss(); session?.let { onCompose(it, block) } }
        PaneAction.TextLarger -> act { conn.textSize(block) { it * HostConnection.TEXT_SIZE_STEP } }
        PaneAction.TextSmaller -> act { conn.textSize(block) { it / HostConnection.TEXT_SIZE_STEP } }
        PaneAction.TextReset -> act { conn.textSize(block) { 1f } }
        PaneAction.Close -> { onDismiss(); runPaneLayoutAction(action, block, conn::op, onClose, onAutoSplit) }
        PaneAction.CloseOthers -> { onDismiss(); onCloseOthers(window.id, block) }
    }
    fun run(action: PaneAction) {
        // Read at the tap (#1220): a menu drawn a moment before the pane's state changed does not reach a pane that
        // no longer takes the item. It only closes.
        val gone = action.needsShell && !conn.state.shellBlock(block) || action.needsInput && !conn.state.takesInput(block)
        if (gone) onDismiss() else perform(action)
    }
    pasteAsked?.let { asked ->
        // Asked while connected: a connection lost meanwhile has nothing to paste into, nor has a pane whose plugin
        // became unavailable (#1220); either is read again at the tap.
        val takes = conn.connected && conn.steady.takesInput(block)
        VeloDialog(asked.title, onDismiss, confirmText = "Paste", focusCancel = true, onConfirm = {
            act { if (conn.connected && conn.state.takesInput(block)) conn.paste(block, asked.text, confirmed = true) }
        }, text = PasteRunsLinesText, confirmEnabled = takes)
    }
    BlockActionsMenu(expanded, actionsAsked, enabled = conn.connected && conn.steady.takesInput(block), keyboard = keyboard, onDismiss = onDismiss) { action ->
        act {
            if (conn.state.takesInput(block)) {
                if (action.press != null) onTypeInto(block, action.press)
                else conn.op("blockAction", "block" to block, "method" to action.method, "args" to action.args)
            }
        }
    }
    VeloMenu(expanded && pasteAsked == null && actionsAsked == null, onDismissRequest = onDismiss, anchor = if (keyboard) ({ null }) else null, keepImeTarget = true,
        modifier = if (keyboard) Modifier.dismissWithEscape(onDismiss) else Modifier,
    ) {
        val first = remember { FocusRequester() }
        Text(label, Modifier.padding(horizontal = VeloTheme.sizes.rowPadding, vertical = VeloTheme.sizes.menuPadding).semantics { heading() },
            color = VeloTheme.surface.secondary, style = VeloTheme.type.body)
        MenuDivider()
        // Commands go to the server: without the connection they are listed and disabled.
        val connected = conn.connected
        val unread = paneRow != null && conn.activityReadState.activity(paneRow, connected).badge != null
        val items = paneMenu(floating, zoomed, panes.size, canCompose, window.layout != null, minimized = window.minimized,
            connected = connected, canMoveToNewTab = canMoveToNewTab(window, block),
            canMoveToTab = onMoveToTab != null && showsMoveHandle(conn.steady.windows), canStash = canStash(window, block),
            tiledPanes = window.layout?.blocks()?.size ?: 0, tabZoomed = window.zoomed != null, unread = unread, muted = muted,
            tunnels = conn.steady.canForwardPorts(), otherPanes = otherPanes(window, block)?.size ?: 0,
            canRename = onRename != null, canNewFloating = conn.steady.canNewFloating,
            shell = shell, available = conn.steady.takesInput(block))
        Text("Split", Modifier.padding(horizontal = VeloTheme.sizes.rowPadding), style = VeloTheme.type.caption)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for (direction in listOf(PaneSplit.Left, PaneSplit.Right, PaneSplit.Above, PaneSplit.Below, PaneSplit.Auto)) {
                // A keyboard opens the menu only on a pane it can type into, so connected: it starts on Split Right.
                val focus = if (keyboard && direction == PaneSplit.Right) Modifier.focusRequester(first) else Modifier
                Box(focus.sizeIn(minWidth = 48.dp, minHeight = VeloTheme.sizes.menuItem)
                    .semantics { contentDescription = direction.label }
                    .clickable(enabled = connected, role = Role.Button) { run(direction) }.padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center) {
                    // The button's name is its content description: the icon says which side the new pane takes.
                    Icon(direction.glyph(), null, Modifier.size(VeloTheme.sizes.icon),
                        tint = if (connected) VeloTheme.surface.text else VeloTheme.surface.disabled)
                }
            }
        }
        for (item in items.filter { it.action !is PaneSplit && it.action != PaneAction.Close && it.action != PaneAction.CloseOthers }) {
            val spoken = item.label.takeIf { item.action == PaneAction.MarkUnread || item.action == PaneAction.MarkRead }
            MenuItem(text = item.label, enabled = item.enabled, glyph = item.action.glyph(), note = item.note,
                contentDescription = spoken, onClick = { run(item.action) })
        }
        MenuItem("Copy mode", { act { onCopyMode(block) } }, icon = Icons.Default.ContentCopy, enabled = connected)
        MenuItem("Find in Pane…", { act { onFind(block) } }, icon = Icons.Default.Search,
            enabled = connected)
        // A pane's notifications follow what Rex's terminal reports of its programs (#1220).
        if (shell) MenuItem("Pane notifications…", { onDismiss(); onNotifications(block) }, icon = Icons.Default.Notifications,
            enabled = connected)
        val closes = items.filter { it.action == PaneAction.Close || it.action == PaneAction.CloseOthers }
        if (closes.isNotEmpty()) MenuDivider()
        for (item in closes) {
            MenuItem(text = item.label, enabled = item.enabled, destructive = true, glyph = item.action.glyph(), onClick = { run(item.action) })
        }
        if (keyboard) LaunchedEffect(block) { first.requestFocus() }
    }
}

@Composable
internal fun KeyboardPanePicker(
    panes: List<String>, tabPanes: List<String>, focused: String?, blocks: Map<String, BlockInfo>,
    minimized: List<String> = emptyList(), onDismiss: () -> Unit, onPick: (String) -> Unit,
) {
    if (panes.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    VeloMenu(true, onDismiss, modifier = Modifier.dismissWithEscape(onDismiss), anchor = { null }) {
        val first = remember { FocusRequester() }
        for ((index, block) in panes.withIndex()) {
            val label = keyboardPaneLabel(tabPanes, block, focused, blocks[block]) ?: continue
            // Under its name, the resume candidate line; a pane without a record has no note (#800).
            MenuItem(label, onClick = { onPick(block) }, note = blocks[block].resumeLine(), lines = 1,
                modifier = if (index == 0) Modifier.focusRequester(first) else Modifier)
        }
        minimized.forEach { block ->
            // A minimized pane's row says it here too, as its capsule cannot (#800).
            MenuItem("View on This Device: ${paneName(blocks[block])}", onClick = { onPick(block) }, lines = 2,
                note = blocks[block].resumeLine())
        }
        LaunchedEffect(panes.first()) { first.requestFocus() }
    }
}

/**
 * An item of the hardware keys' pane picker: [block]'s place in [tabPanes] ([paneLabel]), " (focused)" for the
 * [focused] one, then its name by the one rule ([paneName], #208), as the palette's Focus Pane names it. Null for a
 * pane not in [tabPanes].
 */
internal fun keyboardPaneLabel(tabPanes: List<String>, block: String, focused: String?, info: BlockInfo?): String? {
    val place = paneLabel(tabPanes, block) ?: return null
    return place + (if (block == focused) " (focused)" else "") + " · " + paneName(info)
}

internal fun Modifier.dismissWithEscape(onDismiss: () -> Unit): Modifier = onPreviewKeyEvent {
    if (it.key != Key.Escape) return@onPreviewKeyEvent false
    if (it.type == KeyEventType.KeyUp) onDismiss()
    true
}

/** Local vectors for pane layout actions, Material icons for the rest. */
@Composable
internal fun PaneAction.glyph(): Painter = when (this) {
    PaneAction.Float -> painterResource(R.drawable.ic_pane_float)
    PaneAction.Dock -> painterResource(R.drawable.ic_pane_dock)
    PaneSplit.Left -> painterResource(R.drawable.ic_split_left)
    PaneSplit.Right -> painterResource(R.drawable.ic_split_right)
    PaneSplit.Above -> painterResource(R.drawable.ic_split_above)
    PaneSplit.Below -> painterResource(R.drawable.ic_split_below)
    PaneSplit.Auto -> painterResource(R.drawable.ic_split_auto)
    else -> rememberVectorPainter(icon)
}

private val PaneAction.icon
    get() = when (this) {
        is PaneSplit, PaneAction.Float, PaneAction.Dock -> error("drawn from a drawable: $this")
        PaneAction.RestoreInNewTab, PaneAction.MoveToNewTab -> Icons.Default.OpenInNew
        PaneAction.BlockActions -> Icons.Default.Widgets
        PaneAction.NewFloating -> Icons.Default.Add
        PaneAction.Minimize -> Icons.Default.Minimize
        PaneAction.MoveToTab -> Icons.Default.DragIndicator
        PaneAction.Zoom -> Icons.Default.Fullscreen
        PaneAction.Restore -> Icons.Default.FullscreenExit
        PaneAction.Balance -> Icons.Default.GridView
        PaneAction.MarkUnread -> Icons.Default.MarkEmailUnread
        PaneAction.MarkRead -> Icons.Default.MarkEmailRead
        PaneAction.Mute -> Icons.AutoMirrored.Filled.VolumeOff
        PaneAction.Unmute -> Icons.AutoMirrored.Filled.VolumeUp
        PaneAction.Copy, PaneAction.CopyId -> Icons.Default.ContentCopy
        PaneAction.Paste -> Icons.Default.ContentPaste
        PaneAction.ForwardPort -> Icons.Default.SettingsEthernet
        PaneAction.Compose, PaneAction.Rename -> Icons.Default.Edit
        PaneAction.TextLarger -> Icons.Default.TextIncrease
        PaneAction.TextSmaller -> Icons.Default.TextDecrease
        PaneAction.TextReset -> Icons.Default.FormatSize
        PaneAction.Close, PaneAction.CloseOthers -> Icons.Default.Close
    }
