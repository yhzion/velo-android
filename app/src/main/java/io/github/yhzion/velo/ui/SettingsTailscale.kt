package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.LabelFit
import io.github.yhzion.velo.ui.theme.MinTouch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.em
import io.github.yhzion.velo.R
import io.github.yhzion.velo.NeedsLogsReason
import io.github.yhzion.velo.SendLogsExplanation
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TailnetConnection
import io.github.yhzion.velo.TailnetRelay
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.TailnetLockedOutHealth
import io.github.yhzion.velo.TailnetLockedOutKeyUnknown
import io.github.yhzion.velo.TailnetLockedOutReason
import io.github.yhzion.velo.TailnetLockedOutSummary
import io.github.yhzion.velo.TailnetLockedOutTitle
import io.github.yhzion.velo.tailnetLockSignCommand
import io.github.yhzion.velo.TailnetUdp
import io.github.yhzion.velo.ControlUrlError
import io.github.yhzion.velo.controlHost
import io.github.yhzion.velo.controlOrigin
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.LocalShownSetting
import io.github.yhzion.velo.ui.theme.shownSetting
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.SettingLine
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.RaisedCard
import io.github.yhzion.velo.ui.theme.StateChip
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloSwitch
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.hairline
import io.github.yhzion.velo.ui.theme.monoAt
import io.github.yhzion.velo.ui.theme.paragraph
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.textAt

/** Where the devices of the tailnet are managed and removed. */
private const val TAILSCALE_MACHINES_URL = "https://console.tailscale.com/admin/machines"

/** The node's state on the Tailscale page's chip: a word or two, and its colour. */
data class TailnetChip(val text: String, val status: Status)

/** What the node's switch says it does when off, while nothing about the node needs saying. */
const val NodeOffExplanation = "Off: Velo connects through the phone's network."

/** The chip of the node's [state]; while Android holds the network back ([paused]) it is Paused, unless the node is off. */
fun tailnetChip(state: TailnetState, paused: Boolean): TailnetChip = when {
    paused && state != TailnetState.Off -> TailnetChip("Paused", Status.Warning)
    state is TailnetState.Running -> TailnetChip("Connected", Status.Ok)
    state == TailnetState.Starting -> TailnetChip("Starting", Status.Active)
    state is TailnetState.NeedsLogin -> TailnetChip("Needs login", Status.Warning)
    state == TailnetState.LoggedOut -> TailnetChip("Logged out", Status.Off)
    state == TailnetState.NeedsLogs -> TailnetChip("Needs logs", Status.Danger)
    state is TailnetState.LockedOut -> TailnetChip("Locked out", Status.Danger)
    state is TailnetState.Error -> TailnetChip("Error", Status.Danger)
    else -> TailnetChip("Off", Status.Off)
}

/**
 * An error the node reported ([TailnetState.Error.message]) as a sentence: Tailscale and Velo word them as fragments
 * ("no network", "the node is stopped"), so the first letter is capital and a full stop ends it. A message that is a
 * sentence already stays as it is.
 */
fun tailnetErrorSentence(message: String): String {
    val text = message.trim()
    if (text.isEmpty()) return text
    val capital = text.replaceFirstChar { it.uppercaseChar() }
    return if (capital.last() in ".!?") capital else "$capital."
}

/**
 * The line under the node's switch: why the node is held back or failed, or else what turning it off does. An error the
 * Connection part already says ([saidBelow]) is not said twice: the card then says what off does, as for any state that
 * needs no words of its own.
 */
fun nodeCaption(state: TailnetState, paused: Boolean, saidBelow: String? = null): String = when {
    state is TailnetState.Error && tailnetErrorSentence(state.message) == saidBelow -> NodeOffExplanation
    state is TailnetState.Error -> "Error: ${tailnetErrorSentence(state.message)}"
    paused && state != TailnetState.Off -> tailnetStatusLine(state, paused = true)
    else -> NodeOffExplanation
}

/**
 * Which row of the Tailscale page stands for the control server (#918), where the search and a link that name it go:
 * the server's own row while one of the person's is set; Log out once the node has logged in to Tailscale's own
 * server, as logging out is what lets it change; Advanced while the card offers logging in; else the node's switch,
 * since Advanced comes under it once the node is off or asks to log in.
 */
internal enum class ControlServerRow { Field, LogOut, Advanced, Node }

/** Whether the node's card offers logging in ([ControlLoginAction]) with these [s] while the node is in [state]. */
internal fun offersLogIn(s: Settings, state: TailnetState): Boolean =
    state is TailnetState.NeedsLogin || state == TailnetState.LoggedOut ||
        !s.tailnetControlLocked && (state == TailnetState.Off || state is TailnetState.Error)

/** The row that stands for the control server with these [s] while the node is in [state] ([ControlServerRow]). */
internal fun controlServerRow(s: Settings, state: TailnetState): ControlServerRow = when {
    controlHost(s.tailnetControlUrl) != null -> ControlServerRow.Field
    s.tailnetControlLocked -> ControlServerRow.LogOut
    offersLogIn(s, state) -> ControlServerRow.Advanced
    else -> ControlServerRow.Node
}

/** The tag the search and links give the control server: the row standing for it marks itself by it ([controlServerRow]). */
internal const val CONTROL_SERVER = "tailscale-control-server"

/** What the control server's field says under itself; the search finds Control server by it too. */
internal const val ControlServerHelp = "For Headscale or another control server you run. Log out before you change it."

/**
 * What a copy button remembers: which copy was made last ([copied], by the name its button gave) and what it says
 * ([words], "Address copied." and the like), for two seconds. The words show beside the button as a polite live
 * region ([CopiedNote]), so a screen reader hears them, and Android 13 and later, which show their own confirmation
 * of a copy, are not told twice by a toast.
 */
@Stable
internal class CopyFeedback(private val scope: CoroutineScope) {
    /** Which copy was made last, by the name its button gave; null while no note shows. */
    var copied by mutableStateOf<String?>(null)
        private set

    /** What [copied] put on the clipboard, as its note says it; "" while no note shows. */
    var words by mutableStateOf("")
        private set
    private var clear: Job? = null

    /** The copy named [what] was made; [note] says what it copied. */
    fun done(what: String, note: String) {
        clear?.cancel()
        copied = what
        words = note
        clear = scope.launch {
            delay(COPIED_MS)
            copied = null
        }
    }

    /** What the note beside the copy named [what] says; null while that copy is not the last one. */
    fun note(what: String): String? = if (copied == what) words else null
}

private const val COPIED_MS = 2_000L

@Composable
internal fun rememberCopyFeedback(): CopyFeedback {
    val scope = rememberCoroutineScope()
    return remember(scope) { CopyFeedback(scope) }
}

/**
 * The note of the copy made, its [words] ("Address copied."): a polite live region that is always there and no
 * height while it says nothing, so a screen reader is told when its words change (as [LiveText] on the SSH key page
 * is) and nothing moves. A parent that spaces its children ([Arrangement.spacedBy]) spaces an empty note too: put it
 * in the same child as what it follows ([WithCopiedNote]), or give it its own spacing only while it speaks, as the
 * address row does (padding in its [modifier]).
 */
@Composable
internal fun CopiedNote(words: String?, modifier: Modifier = Modifier) {
    Text(
        words ?: "",
        modifier.then(if (words == null) Modifier.height(0.dp) else Modifier).clearAndSetSemantics {
            liveRegion = LiveRegionMode.Polite
            if (words != null) contentDescription = words
        },
        style = VeloTheme.type.caption, color = VeloTheme.surface.secondary,
    )
}

/**
 * [content] with the copy [note] under it, as one child of the parent that lays them out, so the parent's spacing is
 * not added for a note that says nothing: [gap] separates them only while the note speaks, the parent's spacing in
 * its place.
 */
@Composable
internal fun WithCopiedNote(note: String?, gap: Dp, noteModifier: Modifier = Modifier, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier) {
        content()
        CopiedNote(note, Modifier.padding(top = if (note != null) gap else 0.dp).then(noteModifier))
    }
}

/** The Connection part's word for the relay in use ([TailnetRelay]): a region's code as the node writes it. */
internal fun relayText(relay: TailnetRelay): String = when (relay) {
    TailnetRelay.None -> "None yet"
    is TailnetRelay.Region -> relay.region
}

/** The Connection part's word for the [visible] devices: the peers of the tailnet that are online. */
internal fun visibleText(visible: Int): String = if (visible == 0) "None visible" else "$visible visible"

/** The Connection part's word for whether UDP works ([TailnetUdp]). */
internal fun udpText(udp: TailnetUdp): String = when (udp) {
    TailnetUdp.Works -> "Works"
    TailnetUdp.DoesNotWork -> "Doesn't work"
    TailnetUdp.Unknown -> "Not known yet"
}

/**
 * The Connection part of the Tailscale page (#788), while the node is on: the step the node is on, and once it has
 * waited 15 seconds "Can't connect" with the reason; under them the relay in use, how many devices are visible and
 * whether UDP works; and Tailscale's health warnings, as the node writes them. The warning quoted as the reason is
 * not listed again, nor is Tailscale's raw Tailnet Lock warning while the lockout block above already explains it
 * (#889). A screen reader takes the step and its reason as one stop, each row as one stop that says its label and
 * its value (#151), and hears a change without a tap.
 */
@Composable
private fun ConnectionPart(connection: TailnetConnection, hideLockedOutWarning: Boolean = false) {
    val c = VeloTheme.surface
    val cantConnect = connection.cantConnect
    GroupHeader("Connection", Modifier.testTag("tailscale-connection-header"))
    GroupCard(Modifier.testTag("tailscale-connection")) {
        Column(
            Modifier.groupBleed().testTag("tailscale-connection-step").fillMaxWidth().heightIn(min = VeloTheme.sizes.row).groupInset()
                .padding(vertical = VeloTheme.space.s6).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.Center,
        ) {
            Text(cantConnect?.let { "Can't connect" } ?: connection.step.text, Modifier.fillMaxWidth().testTag("tailscale-connection-step-text"),
                style = VeloTheme.type.body, color = if (cantConnect != null) c.dangerText else c.text)
            if (cantConnect != null) {
                Text(tailnetErrorSentence(cantConnect), Modifier.fillMaxWidth().testTag("tailscale-connection-reason"),
                    style = VeloTheme.type.caption.paragraph(1.45.em), color = c.secondary)
            }
        }
        GroupDivider()
        ConnectionRow("Relay", relayText(connection.relay), tag = "tailscale-connection-relay")
        GroupDivider()
        ConnectionRow("Devices", visibleText(connection.visible), tag = "tailscale-connection-devices")
        GroupDivider()
        ConnectionRow("UDP", udpText(connection.udp), tag = "tailscale-connection-udp")
        connection.warnings.forEachIndexed { index, warning ->
            if (warning == cantConnect || hideLockedOutWarning && TailnetLockedOutHealth in warning) return@forEachIndexed
            GroupDivider()
            SelectionContainer {
                Text(warning, Modifier.groupBleed().fillMaxWidth().testTag("tailscale-connection-warning-$index").groupInset()
                    .padding(vertical = VeloTheme.space.s10), style = VeloTheme.type.caption.paragraph(1.45.em), color = c.secondary)
            }
        }
    }
}

/** A row of the Connection part: its [label] and [value], said as one stop ("Relay: fra", #151, #788). */
@Composable
private fun ConnectionRow(label: String, value: String, tag: String) {
    val c = VeloTheme.surface
    SettingLine(
        Modifier.groupBleed().testTag(tag).fillMaxWidth().heightIn(min = VeloTheme.sizes.row).groupInset().padding(vertical = VeloTheme.space.s6)
            .clearAndSetSemantics { contentDescription = "$label: $value" },
        gap = VeloTheme.space.s14,
        label = { Text(label, style = VeloTheme.type.body, color = c.text) },
        value = { Text(value, style = VeloTheme.type.value, color = c.secondary) },
    )
}

/**
 * Tailscale (canvas SetTailscale block): the node's card with its state and its switch, the switch that sends the
 * node's logs to Tailscale (#787), logging in when it needs to; the Connection part while the node is on (#788); This
 * node, its name with Rename, the icon of the sidebar's This Device row with Change (SetDevice board, #318) and its
 * addresses to copy; the admin console
 * for the other devices; and Log out, which asks first, as a rename does.
 */
@Composable
internal fun DeviceSettings(host: SettingsHost) {
    val s = host.settings
    val state = host.tailnetState
    val space = VeloTheme.space
    val c = VeloTheme.surface
    val uri = LocalUriHandler.current
    val login = rememberTailnetLogin(host.tailnetLogin)
    // The name is kept with the question: the answer is for what was asked.
    var asking by retain(s.tailnetControl.login) { mutableStateOf<Pair<TailnetAction, String>?>(null) }
    var renaming by retain { mutableStateOf(false) }
    var choosingIcon by retain { mutableStateOf(false) }
    val name = s.tailnetName.ifEmpty { (state as? TailnetState.Running)?.name.orEmpty() }
    val controlHost = remember(s.tailnetControlUrl) { controlHost(s.tailnetControlUrl) }
    // Only a change of role can move an active Control server mark. Yield to a real page scroll.
    val request = LocalShownSetting.current
    if (request?.tag == CONTROL_SERVER) LocalPageScroll.current?.CancelOnScrollEffect(request)
    val controlAt = controlServerRow(s, state)
    fun standsForControl(row: ControlServerRow) = CONTROL_SERVER.takeIf { controlAt == row }
    Column(Modifier.fillMaxWidth().testTag("tailscale-content").padding(top = space.s8, bottom = space.s24)) {
        RaisedCard(Modifier.testTag("tailscale-status-card"), padding = space.s18 + VeloTheme.sizes.edge) {
            SettingLine(
                Modifier.fillMaxWidth(), gap = space.s12, fit = LabelFit.WithCaption,
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(space.s12)) {
                        Box(Modifier.testTag("tailscale-logo").size(VeloTheme.sizes.controlHeight).clip(rounded(space.s12)).background(c.glass), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_brand_tailscale), null, Modifier.size(VeloTheme.medium(24.dp)), tint = c.text)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s2)) {
                            Text("Tailscale", Modifier.fillMaxWidth().testTag("tailscale-title"), style = textAt(20f, FontWeight.SemiBold), color = c.text)
                            Text("Velo's own node on this phone", Modifier.fillMaxWidth().testTag("tailscale-subtitle"), style = VeloTheme.type.caption, color = c.secondary)
                        }
                    }
                },
                value = {
                    val chip = tailnetChip(state, host.tailnetPaused)
                    StateChip(chip.text, chip.status, Modifier.testTag("tailscale-state-chip"))
                },
            )
            Box(Modifier.fillMaxWidth().height(hairline()).background(c.divider))
            NodeSwitch(s.tailnet, host::setTailnet,
                nodeCaption(state, host.tailnetPaused, saidBelow = host.tailnetConnection?.cantConnect?.let(::tailnetErrorSentence)), standsForControl(ControlServerRow.Node))
            if (state == TailnetState.NeedsLogs) NeedsLogsRow(host)
            if (state is TailnetState.LockedOut) TailnetLockBlock(state.nodeKey, state.rotationKey)
            if (offersLogIn(s, state)) {
                ControlLoginAction(s.tailnetControlUrl, s.tailnetControlLocked,
                    if (state == TailnetState.LoggedOut) "Log in again" else "Log in", { host.logInToTailnet(uri, it) },
                    marks = standsForControl(ControlServerRow.Advanced))
            }
            // No browser took the login page: its address, to open elsewhere.
            login.unopened?.let {
                SelectionContainer { Text("Open in a browser: $it", style = VeloTheme.type.caption, color = c.secondary) }
            }
            // Under the sign-in action, so under the control server's row too, and there before the first login (#787).
            LogsSwitch(s.tailnetSendLogs, s.tailnet, host::setTailnetSendLogs)
        }
        // What the node shows of its way to the tailnet, while it is on (#788).
        host.tailnetConnection?.let { ConnectionPart(it, hideLockedOutWarning = state is TailnetState.LockedOut) }
        GroupHeader("This node", Modifier.testTag("tailscale-this-node-header"))
        GroupCard(Modifier.testTag("tailscale-this-node-group")) {
            SettingLine(
                Modifier.groupBleed().shownSetting("tailscale-name").testTag("tailscale-name-row").fillMaxWidth().heightIn(min = VeloTheme.sizes.row)
                    .padding(start = space.s16, end = space.s8, top = space.s4, bottom = space.s4),
                gap = space.s12, fit = LabelFit.WithCaption,
                label = {
                    Text("Node name", Modifier.fillMaxWidth().testTag("tailscale-name-label"), style = VeloTheme.type.caption, color = c.secondary)
                    Text(name.ifEmpty { "Not named yet" }, Modifier.fillMaxWidth().testTag("tailscale-name-value"), style = VeloTheme.type.body, color = c.text)
                },
                value = {
                    VeloButton("Rename", { renaming = true }, kind = ButtonKind.Text, row = true, tag = "tailscale-rename-button",
                        contentDescription = "Rename node")
                },
            )
            GroupDivider()
            SidebarIconRow(LocalRemoteIconRules.current.parse(s.deviceIcon, forDevice = true)) { choosingIcon = true }
            if (controlHost != null) {
                GroupDivider()
                SettingRow("Control server", tag = CONTROL_SERVER) {
                    Text(controlHost, style = VeloTheme.type.value, color = c.secondary)
                }
            }
            if (state is TailnetState.Running && state.ips.isNotEmpty()) {
                GroupDivider()
                Addresses(state.ips)
            }
        }
        GroupHeader("Other devices", Modifier.testTag("tailscale-other-devices-header"))
        GroupCard(Modifier.testTag("tailscale-other-devices-group")) {
            if (s.tailnetControlUrl.isEmpty()) AdminConsoleRow()
            else if (controlHost != null) Text(controlHost, Modifier.padding(vertical = space.s12), style = VeloTheme.type.body, color = c.text)
        }
        if (s.tailnetControlLocked) Column(Modifier.padding(top = space.s24), verticalArrangement = Arrangement.spacedBy(space.s8)) {
            VeloButton("Log out", { asking = TailnetAction.LogOut to name },
                Modifier.shownSetting("tailscale-log-out")
                    .shownSetting(standsForControl(ControlServerRow.LogOut), "tailscale-log-out").fillMaxWidth(),
                kind = ButtonKind.Destructive, tag = "tailscale-log-out-button")
            Text(tailnetQuestion(TailnetAction.LogOut, name).text, Modifier.fillMaxWidth().testTag("tailscale-log-out-caption").padding(horizontal = space.s8),
                style = VeloTheme.type.caption.paragraph(1.45.em), color = c.secondary, textAlign = TextAlign.Center)
        }
    }
    if (renaming) RenameDialog("Rename this node", name, allowEmpty = false, onRename = { typed ->
        val wanted = typed.filter { ch -> ch.isLetterOrDigit() || ch == '-' }
        if (renameAsksFirst(wanted, s.tailnetName)) asking = TailnetAction.Rename to wanted
    }, onDismiss = { renaming = false })
    if (choosingIcon) RemoteIconDialog("This device", s.deviceIcon, forDevice = true, onSave = host::setDeviceIcon,
        onDismiss = { choosingIcon = false })
    asking?.let { (action, asked) ->
        val q = tailnetQuestion(action, asked)
        VeloDialog(q.title, onDismissRequest = { asking = null }, text = q.text, confirmText = q.confirm, destructive = q.destructive,
            onConfirm = {
                asking = null
                when (action) {
                    TailnetAction.LogOut -> host.logoutTailnet()
                    TailnetAction.Rename -> host.setTailnetName(asked)
                }
            })
    }
}

/**
 * Shared by the sign-in card, Settings and pairing. A draft never changes a running node. The Advanced row also marks
 * itself as the setting [marks] when a page is opened at it ([shownSetting]).
 */
@Composable
internal fun ControlLoginAction(
    saved: String, locked: Boolean, label: String, submit: (String) -> Unit, externalIcon: Boolean = false, marks: String? = null,
) {
    var expanded by retain(saved) { mutableStateOf(false) }
    var draft by retain(saved) { mutableStateOf(saved) }
    val origin = remember(draft) { controlOrigin(draft) }
    if (!locked) {
        NavigationRow("Advanced", { expanded = !expanded }, tag = "tailscale-advanced",
            modifier = Modifier.shownSetting(marks, "tailscale-advanced").semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            icon = if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight)
        if (expanded) VeloTextField(draft, { draft = it }, Modifier.fillMaxWidth(), label = "Control server", placeholder = "Tailscale",
            help = ControlServerHelp,
            error = if (origin == null) ControlUrlError else null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            tagPrefix = "tailscale-control-server")
    }
    VeloButton(label, { if (locked) submit(saved) else if (origin != null) submit(origin) else expanded = true },
        Modifier.fillMaxWidth().testTag("login-button"), kind = ButtonKind.Primary,
        icon = if (externalIcon) painterResource(R.drawable.ic_open_external) else null, iconAtEnd = externalIcon)
}

/**
 * The icon the sidebar's This Device row draws (SetDevice board, tailscale-icon-row): a caption over the [icon] (20) and
 * its label, 12 apart, and Change, which opens the icon dialog. A screen reader says it as the Node name row: the caption,
 * the label, then the button.
 */
@Composable
private fun SidebarIconRow(icon: RemoteIconChoice, onChange: () -> Unit) {
    val c = VeloTheme.surface
    val space = VeloTheme.space
    SettingLine(
        Modifier.groupBleed().shownSetting("tailscale-icon").testTag("tailscale-icon-row").fillMaxWidth().heightIn(min = VeloTheme.sizes.row)
            .padding(start = space.s16, end = space.s8, top = space.s4, bottom = space.s4),
        gap = space.s12, fit = LabelFit.WithCaption,
        label = {
            Text("Sidebar icon", Modifier.fillMaxWidth().testTag("tailscale-icon-label"), style = VeloTheme.type.caption, color = c.secondary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(space.s12)) {
                Icon(painterResource(remoteIconDrawableOf(icon.id)), null, Modifier.size(VeloTheme.medium(20.dp)).testTag("tailscale-icon-glyph"), tint = c.text)
                Text(icon.label, Modifier.weight(1f).testTag("tailscale-icon-value"), style = VeloTheme.type.body, color = c.text)
            }
        },
        value = {
            VeloButton("Change", onChange, kind = ButtonKind.Text, row = true, tag = "tailscale-icon-button",
                contentDescription = "Change sidebar icon")
        },
    )
}

/**
 * The node's switch in its card: the whole row takes the tap; the line under it says what off does, or what is wrong.
 * It also marks itself as the setting [marks] stands for when a page is opened at it ([controlServerRow]).
 */
@Composable
private fun NodeSwitch(on: Boolean, onChange: (Boolean) -> Unit, caption: String, marks: String?) =
    CardSwitch(on, onChange, "Connect through Velo's own Tailscale node", caption, "tailscale-node", marks)

/**
 * The "Send logs to Tailscale" switch (#787), off until the person turns it on; its line says what on means, and the note under
 * it what changing it does now ([sendLogsNote]: it depends on whether the node runs, [nodeOn]).
 */
@Composable
private fun LogsSwitch(on: Boolean, nodeOn: Boolean, onChange: (Boolean) -> Unit) {
    CardSwitch(on, onChange, "Send logs to Tailscale", SendLogsExplanation, "tailscale-send-logs")
    Text(sendLogsNote(nodeOn, on), Modifier.fillMaxWidth().testTag("tailscale-send-logs-note"), style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
}

/** What changing the switch does while the node runs: the node starts again, so every remote reconnects. */
internal const val SEND_LOGS_RESTART_NOTE = "Changing this restarts the node, so every remote reconnects."

/** What turning the switch on does while the node is off and the switch is off: it switches the node on too. */
internal const val SEND_LOGS_NODE_OFF_NOTE = "The node is off. Turning this on also switches the node on."

/** What turning the switch off does while the node is off: it is saved for the node's next start, and nothing starts. */
internal const val SEND_LOGS_SAVED_NOTE = "The node is off, so turning this off is only saved for its next start."

/** The note under the switch for a node that runs or not ([nodeOn]) and the switch as it is now ([logsOn]). */
internal fun sendLogsNote(nodeOn: Boolean, logsOn: Boolean): String = when {
    nodeOn -> SEND_LOGS_RESTART_NOTE
    logsOn -> SEND_LOGS_SAVED_NOTE
    else -> SEND_LOGS_NODE_OFF_NOTE
}

/**
 * A switch of the node's card ([tag] names its parts): the whole row takes the tap; the line under its words says what
 * it does. A page opened at it, or at the setting it [marks] for, ([shownSetting]) brings it into view and marks it.
 */
@Composable
private fun CardSwitch(on: Boolean, onChange: (Boolean) -> Unit, label: String, caption: String, tag: String, marks: String? = null) {
    val c = VeloTheme.surface
    Row(
        Modifier.shownSetting(tag).shownSetting(marks, tag).fillMaxWidth().testTag("$tag-row").toggleable(on, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = VeloTheme.sizes.row.coerceAtLeast(MinTouch)).padding(vertical = VeloTheme.space.s6),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s14),
    ) {
        // The words are as wide as the wider of them, as the board sets them.
        Box(Modifier.weight(1f)) {
            Column(Modifier.width(IntrinsicSize.Max), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(3.dp))) {
                Text(label, Modifier.fillMaxWidth().testTag("$tag-label"), style = VeloTheme.type.body, color = c.text)
                Text(caption, Modifier.fillMaxWidth().testTag("$tag-caption"), style = VeloTheme.type.caption, color = c.secondary)
            }
        }
        VeloSwitch(on, Modifier.testTag("$tag-switch"))
    }
}

/**
 * Why the node is held back, and the way out (#787): the reason, which stays selectable, beside **Turn on**, which
 * turns on "Send logs to Tailscale" and starts the node again. Only while the node needs logs.
 */
@Composable
private fun NeedsLogsRow(host: SettingsHost) {
    val c = VeloTheme.surface
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12)) {
        SelectionContainer {
            Text(NeedsLogsReason, Modifier.weight(1f).testTag("tailscale-needs-logs-text"),
                style = VeloTheme.type.caption.paragraph(1.45.em), color = c.secondary)
        }
        VeloButton("Turn on", { host.setTailnetSendLogs(true) }, kind = ButtonKind.Primary, small = true, tag = "tailscale-send-logs-turn-on")
    }
}

/**
 * The named Tailnet Lock lockout block (#889, #902): shown in Settings › Remotes › Tailscale, in
 * place of the sign-in button on the start screen and pairing screen, and when opened from Add
 * Remote's lockout warning. Names the lockout, shows `tailscale lock sign <node-key> <rotation-key>`
 * (or the one-argument form while [rotationKey] is unknown) in a selectable monospace block with a
 * Copy command button (reusing [CodeBlock] and [COPY_COMMAND]), or says that the node key is not
 * known yet when [nodeKey] is empty. Velo never runs the command.
 */
@Composable
internal fun TailnetLockBlock(
    nodeKey: String,
    rotationKey: String = "",
    modifier: Modifier = Modifier,
    tagPrefix: String = "tailscale-locked-out",
) {
    val c = VeloTheme.surface
    val space = VeloTheme.space
    val clipboard = LocalClipboardManager.current
    val feedback = rememberCopyFeedback()
    val command = tailnetLockSignCommand(nodeKey, rotationKey)
    Column(
        modifier.fillMaxWidth().testTag(tagPrefix),
        verticalArrangement = Arrangement.spacedBy(space.s8),
    ) {
        Text(
            TailnetLockedOutTitle,
            Modifier.fillMaxWidth().testTag("$tagPrefix-title").semantics { heading() },
            style = VeloTheme.type.bodyStrong,
            color = c.dangerText,
        )
        SelectionContainer {
            Text(
                TailnetLockedOutReason,
                Modifier.fillMaxWidth().testTag("$tagPrefix-text").semantics { liveRegion = LiveRegionMode.Polite },
                style = VeloTheme.type.caption.paragraph(1.45.em),
                color = c.secondary,
            )
        }
        if (command != null) {
            CodeBlock(command, textTag = "$tagPrefix-command")
            WithCopiedNote(feedback.note("command"), space.s8, Modifier.fillMaxWidth().testTag("$tagPrefix-copied"), Modifier.fillMaxWidth()) {
                VeloButton(
                    COPY_COMMAND,
                    { clipboard.setText(AnnotatedString(command)); feedback.done("command", "Command copied.") },
                    Modifier.fillMaxWidth(),
                    kind = ButtonKind.Primary,
                    icon = rememberVectorPainter(Icons.Default.ContentCopy),
                    tag = "$tagPrefix-copy",
                )
            }
        } else {
            Text(
                TailnetLockedOutKeyUnknown,
                Modifier.fillMaxWidth().testTag("$tagPrefix-key-unknown"),
                style = VeloTheme.type.caption.paragraph(1.45.em),
                color = c.secondary,
            )
        }
    }
}

/**
 * Warning shown above the rows of [AddRemoteDialog] while Tailnet Lock keeps this node off
 * the tailnet (#889); tapping it expands [TailnetLockBlock] with the sign command and copy button.
 */
@Composable
internal fun TailnetLockWarningRow(expanded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val space = VeloTheme.space
    Row(
        modifier.fillMaxWidth().testTag("add-remote-locked-out-warning").heightIn(min = VeloTheme.sizes.row)
            .clip(rounded(VeloTheme.radii.tile)).background(c.glass)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .padding(horizontal = space.s12, vertical = space.s8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(space.s8),
    ) {
        Icon(Icons.Default.Warning, null, Modifier.size(VeloTheme.sizes.iconInline), tint = c.dangerText)
        Text(
            TailnetLockedOutSummary,
            Modifier.weight(1f),
            style = VeloTheme.type.value,
            color = c.dangerText,
        )
        Icon(
            if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null,
            Modifier.size(space.s16),
            tint = c.secondary,
        )
    }
}

/** The node's addresses, each with a button that copies it. */
@Composable
private fun Addresses(ips: List<String>) {
    val c = VeloTheme.surface
    val clipboard = LocalClipboardManager.current
    val feedback = rememberCopyFeedback()
    // Stacked two apart, so each button keeps the least touch size whatever the interface size.
    val touch = VeloTheme.sizes.controlHeight.coerceAtLeast(MinTouch)
    Column(
        Modifier.groupBleed().testTag("tailscale-addresses").fillMaxWidth()
            .padding(start = VeloTheme.space.s16, end = VeloTheme.space.s8, top = VeloTheme.space.s12, bottom = VeloTheme.space.s8),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s2),
    ) {
        Text("Addresses", Modifier.fillMaxWidth().testTag("tailscale-addresses-label"), style = VeloTheme.type.caption, color = c.secondary)
        for (ip in ips) {
            val id = if (':' in ip) "ipv6" else "ipv4"
            val note = feedback.note(ip)
            Row(
                Modifier.fillMaxWidth().testTag("tailscale-address-$id").heightIn(min = touch),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8),
            ) {
                Text(ip, Modifier.weight(1f).testTag("tailscale-address-$id-value"), style = monoAt(14f), color = c.text)
                // The note's gap to the button only while it speaks: an empty note takes none of the row's spacing.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CopiedNote(note, Modifier.padding(end = if (note != null) VeloTheme.space.s8 else 0.dp).testTag("tailscale-address-$id-copied"))
                    Box(
                        Modifier.testTag("tailscale-address-$id-copy").size(touch).clip(rounded(touch / 2))
                            .clickable(role = Role.Button, onClickLabel = "Copy $ip") { clipboard.setText(AnnotatedString(ip)); feedback.done(ip, "Address copied.") },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Default.ContentCopy, "Copy $ip", Modifier.size(VeloTheme.sizes.iconInline), tint = VeloTheme.colors.textOnRaised) }
                }
            }
        }
    }
}

/** Where the other devices of the tailnet are removed: Tailscale's admin console, in the browser. */
@Composable
private fun AdminConsoleRow() {
    val c = VeloTheme.surface
    val uri = LocalUriHandler.current
    var browserUnavailable by remember { mutableStateOf(false) }
    Row(
        Modifier.groupBleed().testTag("tailscale-admin-console-link").fillMaxWidth().heightIn(min = VeloTheme.sizes.row)
            .clickable(role = Role.Button) {
                try {
                    uri.openUri(TAILSCALE_MACHINES_URL)
                } catch (_: IllegalArgumentException) {
                    browserUnavailable = true
                }
            }.groupInset().padding(end = VeloTheme.space.s4),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        Text("Open Tailscale admin console", Modifier.weight(1f), style = VeloTheme.type.body, color = c.text)
        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(VeloTheme.space.s16), tint = c.secondary)
    }
    if (browserUnavailable) SelectionContainer {
        Text("Open in a browser: $TAILSCALE_MACHINES_URL", Modifier.padding(bottom = VeloTheme.space.s12), style = VeloTheme.type.caption, color = c.secondary)
    }
}
