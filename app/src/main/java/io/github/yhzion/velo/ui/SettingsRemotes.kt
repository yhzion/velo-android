package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.yhzion.velo.R
import io.github.yhzion.velo.SshKey
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.ForwardInfo
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.ui.theme.ActionRow
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.MenuDivider
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.choiceFocus
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.shownSetting
import io.github.yhzion.velo.ui.theme.statusColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import io.github.yhzion.velo.RemoteServer
import io.github.yhzion.velo.ServerMark

internal const val REMOTE_PROGRAM_COPY = "Programs may copy to this phone"
/** What the switch lets a program on a remote do: copy to the phone's clipboard, from the pane on screen only (#650). */
internal const val REMOTE_PROGRAM_COPY_LINE =
    "A program such as tmux or Neovim that copies in the pane you're looking at puts the text on this phone's clipboard."

internal const val REMOTE_PROGRAM_SOUND = "Programs may play sound on this phone"
/** What the switch lets a program on a remote do: play sound here, after Velo asks, while the app is on screen (#1289). */
internal const val REMOTE_PROGRAM_SOUND_LINE =
    "While Velo is on screen, this phone is the remote's Rex Speaker, its default output on Linux. Velo asks before it plays a program's sound."

internal const val REMOTE_PROGRAM_MICROPHONE = "Programs may use this phone's microphone"
/** What the switch lets a program on a remote do: hear this phone, after Velo asks, while the app is on screen (#1289). */
internal const val REMOTE_PROGRAM_MICROPHONE_LINE =
    "While Velo is on screen, this phone is the remote's Rex Microphone. Velo asks before it sends what the microphone hears."

internal const val REMOTE_PROGRAM_COPY_NOTE = "Each remote has its own Links and questions from Rex switch, in its details."

/** What the Remotes row of the phone key says while the keys are [list]: nothing while they load. */
internal fun phoneKeyLine(list: KeyList): String = when (list) {
    KeyList.Loading -> ""
    KeyList.Unavailable -> PHONE_KEY_UNAVAILABLE
    is KeyList.Ready -> list.keys.firstOrNull { it.phone }?.let(::keySummary) ?: PHONE_KEY_NOT_MADE
}

/** The phone key row when the keys were read and the phone has none yet. */
internal const val PHONE_KEY_NOT_MADE = "Made when a login first needs it"

/** The phone key row when the Keystore cannot open the keys now ([KEYS_UNAVAILABLE] on the key page). */
internal const val PHONE_KEY_UNAVAILABLE = "Can't be read right now"

/**
 * What the SSH key row says of [key]: its type without its prefix or curve ("ed25519", "rsa",
 * "ecdsa"), and the ends of its fingerprint, which tell keys apart at a glance.
 */
fun keySummary(key: SshKey): String {
    val type = key.publicLine.trim().substringBefore(' ').removePrefix("ssh-").substringBefore('-')
    val print = key.fingerprint.removePrefix("SHA256:")
    val shown = when {
        print.isEmpty() -> null
        print.length <= 8 -> key.fingerprint
        else -> "SHA256:${print.take(4)}…${print.takeLast(4)}"
    }
    return listOfNotNull(type, shown).joinToString(" · ")
}

/** The phone key's fingerprint on its card: the first twelve and the last five of its digest, or all of a short one. */
fun cardFingerprint(key: SshKey): String {
    val print = key.fingerprint.removePrefix("SHA256:")
    return if (print.length <= 17) key.fingerprint else "SHA256:${print.take(12)}…${print.takeLast(5)}"
}

/**
 * The Tailscale row's dot: the Tailscale page's chip ([tailnetChip]), as the sidebar's This Device
 * dot is, so the three agree in every state; none while the node is off.
 */
internal fun remotesDotStatus(state: TailnetState, paused: Boolean): Status? =
    if (state == TailnetState.Off) null else tailnetChip(state, paused).status

/** Remote Hosts keeps device networking, the phone key, the saved hosts and what their programs may do on this phone. */
@Composable
internal fun RemoteSettings(host: SettingsHost, openDevice: () -> Unit, openSshKey: () -> Unit) {
    val opened = LocalSettingsOpen.current
    val session = LocalSettingsSession.current
    // What Add Remote… holds lives in the settings' session: folding the screen, or leaving the page, keeps what was typed (H1).
    val draft = session?.slot(AddRemoteSlot) { newAddDraft(opened.addingRemote) } ?: remember { newAddDraft(opened.addingRemote) }
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var iconId by rememberSaveable { mutableStateOf<String?>(null) }
    // The forwarded port waiting for the answer to its question, and the name its row had. The forward says which server it is
    // of, so the answer is about that one whatever the address reaches by then (#1421).
    var stopping by retain { mutableStateOf<Pair<ForwardInfo, String>?>(null) }
    val c = VeloTheme.surface
    val state = host.tailnetState
    // Reading the phone key is Keystore work: off the main thread, as the key page reads it.
    var reads by remember { mutableIntStateOf(0) }
    val keys by produceState<KeyList>(KeyList.Loading, host, reads) {
        value = offMain(host.io) { readKeys(host.sshSecrets::keys) }
    }
    // Back on screen: a key the Keystore could not open is read again, as the key page does.
    LifecycleResumeEffect(Unit) {
        if (keys == KeyList.Unavailable) reads++
        onPauseOrDispose {}
    }
    Column(Modifier.fillMaxWidth().testTag("remotes-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("This device", Modifier.testTag("remotes-this-device-header"), first = true)
        GroupCard(Modifier.testTag("remotes-this-device-group")) {
            PageRow(
                "remotes-tailscale", "Tailscale", tailnetStatusLine(state, host.tailnetPaused),
                painterResource(R.drawable.ic_brand_tailscale), c.text, openDevice,
            ) {
                remotesDotStatus(state, host.tailnetPaused)?.let {
                    Box(Modifier.testTag("remotes-tailscale-dot").size(VeloTheme.space.s8).clip(Capsule).background(statusColor(it)))
                }
            }
        }
        // The key ssh:// logins offer first: one for the phone, whatever remote it logs in to.
        GroupHeader(SSH_GROUP, Modifier.testTag("remotes-ssh-header"))
        GroupCard(Modifier.testTag("remotes-ssh-group")) {
            PageRow("remotes-ssh-key", SSH_KEY_ROW, phoneKeyLine(keys),
                rememberVectorPainter(Icons.Default.Key), c.text, openSshKey, line = "fingerprint")
        }
        GroupHeader("Saved", Modifier.shownSetting(REMOTES_SAVED).testTag("remotes-saved-header"))
        GroupCard(Modifier.testTag("remotes-saved-group")) {
            for (remote in host.saved) {
                key(remote.id) {
                    SavedRemoteRow(remote, menuOpen = opened.remoteMenu == remote.id, server = host.remoteServer(remote), sameServer = host.sameServerAs(remote), ago = host::ago,
                        open = session?.let { { it.openRemote(remote.id) } },
                        // The sidebar's order (#317): its menu asks the rules only while it is open.
                        steps = { up -> remoteStep(host.reorderRules, host.saved.map { it.id }, remote.id, up) },
                        onMove = { move -> host.moveRemote(move.remote, move.before) }) { action ->
                        when (action) {
                            RemoteAction.Rename -> renamingId = remote.id
                            RemoteAction.Details -> session?.openRemote(remote.id)
                            RemoteAction.Remove -> removingId = remote.id
                            RemoteAction.Disconnect -> host.disconnectRemote(remote.id)
                            RemoteAction.Connect -> host.connectRemote(remote.id)
                            RemoteAction.NewSession, RemoteAction.AddNewTabToHomeScreen, RemoteAction.MoveUp, RemoteAction.MoveDown -> Unit
                            RemoteAction.ChangeIcon -> iconId = remote.id
                        }
                    }
                    // The remote's ports forwarded to the phone (#226) until Velo ends or they are stopped here, and those
                    // the person chose to restore, open or not (#1421).
                    for (row in forwardRows(host.forwards(remote), host.forwardsServer(remote), host::savedForwards) { host.restoreFailure(remote, it) }) {
                        key(row.running?.id ?: row.saved) { ForwardedPort(row, remote, host) { forward, label -> stopping = forward to label } }
                    }
                }
            }
            // A remote just added over ssh: its jump hosts and proxy are set in its details, found by its id as the list now is.
            // The host keeps the offer (not this page): the connection screen of the remote took the settings' place meanwhile.
            host.addedOffer?.let { offer -> host.saved.firstOrNull { it.id == offer.remoteId } }?.takeIf { session != null }?.let { remote ->
                ActionRow(addedRemoteCommand(remote), Icons.Default.Settings, { host.clearAddedOffer(); session?.openRemote(remote.id) }, tag = "remotes-added-details")
                GroupDivider()
            }
            ActionRow(AddRemoteCommand, Icons.Default.Add, { draft.open = true }, tag = "remotes-add-remote-row")
        }
        // When the latest Stable the rows compare with is read (#620): with Velo's own update check, and not while it is off.
        Text(if (host.checksUpdates) SAVED_NOTE_CHECKING else SAVED_NOTE_NOT_CHECKING,
            Modifier.fillMaxWidth().testTag("remotes-saved-note").padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, top = VeloTheme.space.s8),
            style = VeloTheme.type.caption, color = c.secondary)
        // What programs on a remote may do on this phone (#650, #1289): nothing until the person turns it on. Each switch
        // is one for every remote, under the saved ones whose details hold each remote's own Links and questions from Rex
        // (#557). Cores hear only the copy switch: the phone alone decides whether it offers its speaker and microphone.
        GroupHeader("Permissions", Modifier.testTag("remotes-control-header"))
        GroupCard(Modifier.testTag("remotes-control-group")) {
            SwitchRow(REMOTE_PROGRAM_COPY, host.settings.programCopy, { on ->
                host.settings.saveProgramCopy(on)
                host.pushSetting("programCopy", on)
            }, subtitle = REMOTE_PROGRAM_COPY_LINE, tag = "remotes-program-copy", paragraph = true)
            GroupDivider()
            SwitchRow(REMOTE_PROGRAM_SOUND, host.settings.offerSpeaker, host.settings::saveOfferSpeaker,
                subtitle = REMOTE_PROGRAM_SOUND_LINE, tag = "remotes-program-sound", paragraph = true)
            GroupDivider()
            SwitchRow(REMOTE_PROGRAM_MICROPHONE, host.settings.offerMicrophone, host.settings::saveOfferMicrophone,
                subtitle = REMOTE_PROGRAM_MICROPHONE_LINE, tag = "remotes-program-microphone", paragraph = true)
        }
        Text(REMOTE_PROGRAM_COPY_NOTE,
            Modifier.fillMaxWidth().testTag("remotes-program-copy-note").padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, top = VeloTheme.space.s8),
            style = VeloTheme.type.caption, color = c.secondary)
    }
    if (draft.open) {
        AddRemoteDialog(add = { label, url, route -> host.addRemote(label, url, route, session?.generation ?: 0) }, onDismiss = { draft.open = false }, saved = host.saved, tailnetState = state, draft = draft)
    }
    stopping?.let { (asked, label) ->
        // A forward that ended meanwhile, or whose remote was removed, has nothing to stop: the question ends with it, and
        // does not come back with a later forward of the port. One that is restored has: it may be between two tunnels (#1421).
        val forward = host.forwardNow(asked)
        if (forward == null) {
            LaunchedEffect(asked) { stopping = null }
        } else {
            VeloDialog(stopForwardTitle(label), onDismissRequest = { stopping = null },
                text = stopForwardNote(forward.server?.let(host::savedForwards).orEmpty().any { it.isOf(forward) }), confirmText = "Stop forwarding",
                destructive = true, tagPrefix = "stop-forward", onConfirm = {
                    stopping = null
                    host.stopForward(forward)
                })
        }
    }
    host.saved.firstOrNull { it.id == removingId }?.let { remote ->
        RemoveRemoteDialog(remote, remove = { host.removeRemote(remote.id) }, onDismiss = { removingId = null })
    }
    host.saved.firstOrNull { it.id == renamingId }?.let { remote ->
        RenameDialog(
            "Rename remote", remote.label, allowEmpty = false,
            onRename = { host.renameRemote(remote.id, it) }, onDismiss = { renamingId = null },
        )
    }
    host.saved.firstOrNull { it.id == iconId }?.let { remote ->
        RemoteIconDialog(remote.label.ifEmpty { "Remote" }, remote.icon, forDevice = false, onSave = { host.setRemoteIcon(remote.id, it) },
            onDismiss = { iconId = null })
    }
}

/** The slot the settings keep Add Remote…'s draft in ([AddRemoteDraft]). */
private val AddRemoteSlot = SettingsSlot<AddRemoteDraft>("remotes-add-remote")

/** A draft for Add Remote…, open and filled when the settings were opened at it ([SettingsOpen.addingRemote]). */
private fun newAddDraft(start: RemoteDraft?) = AddRemoteDraft(start?.label.orEmpty(), start?.address.orEmpty()).apply { open = start != null }

/** What the row that offers the details of the ssh remote just added says: jump hosts and a proxy are set there. */
internal fun addedRemoteCommand(remote: Remote) = "Set up ${remote.label.ifEmpty { "Remote" }}'s jump hosts and proxy"

/** What stopping a forwarded port asks, by the forward's [label]. */
internal fun stopForwardTitle(label: String) = "Stop forwarding $label?"

/** What stopping a forwarded port costs; one that is restored automatically ([restores]) is not any more (#1421). */
internal fun stopForwardNote(restores: Boolean) =
    "Programs on this phone that use the port lose it. The remote can forward it again." + if (restores) " Velo will no longer restore it." else ""

/** What the switch that restores a forward is called and says (#1421), and the row a search for it goes to: each forward has its own. */
internal const val RESTORE_FORWARD = "Restore automatically"
internal const val RESTORE_FORWARD_LINE = "Opens the same port again after Velo restarts or the remote drops it"
internal const val REMOTES_SAVED = "remotes-saved"

/**
 * A forward under its remote (#1421): its address, where it is or why it is not open, a button that tries again when that
 * failed, one that stops an open one through [stop], with the name its question gives it, and the switch that restores it.
 * A sign-in's has no switch, nor has one of a server that nothing can be kept for. Another remote can have the same name:
 * the buttons and the switch name the address as well then.
 */
@Composable
private fun ForwardedPort(row: ForwardRow, remote: Remote, host: SettingsHost, stop: (ForwardInfo, String) -> Unit) {
    val c = VeloTheme.surface
    val name = "${row.label} of ${remoteName(remote)}" + if (host.saved.any { it.id != remote.id && remoteName(it) == remoteName(remote) }) " (${remote.url})" else ""
    Row(
        Modifier.groupBleed().fillMaxWidth().heightIn(min = VeloTheme.sizes.row).groupInset().padding(start = VeloTheme.space.s16),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = VeloTheme.space.s8)) {
            Text(row.label, style = VeloTheme.type.body, color = c.text)
            Text(row.detail, style = VeloTheme.type.caption, color = c.secondary)
        }
        if (row.retry && row.saved != null && row.server != null) RowIconButton(Icons.Default.Refresh, "Try $name again", { host.retryForward(remote, row.server, row.saved) })
        if (row.running != null) RowIconButton(Icons.Default.Close, "Stop forwarding $name", { stop(row.running, name) })
    }
    if (row.saved != null && row.server != null) Box(Modifier.padding(start = VeloTheme.space.s16)) {
        SwitchRow(RESTORE_FORWARD, row.restores, { host.saveForward(row.server, row.saved, it) },
            Modifier.semantics { contentDescription = "Restore $name automatically" },
            subtitle = RESTORE_FORWARD_LINE, tag = "forward-restore-${row.saved.localPort}")
    }
    GroupDivider()
}

/**
 * A row that opens a page: its icon, its name over a [line] about it, what [trailing] adds, and a
 * chevron. [tag] names its parts (`-row`, `-logo`, `-label`, `-status` or the given [line]).
 */
@Composable
private fun PageRow(
    tag: String, label: String, status: String, icon: Painter, tint: Color, onClick: () -> Unit, line: String = "status",
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val c = VeloTheme.surface
    Row(
        Modifier.groupBleed().testTag("$tag-row").fillMaxWidth().heightIn(min = VeloTheme.medium(64.dp))
            .choiceFocus(rounded(VeloTheme.radii.small)).clickable(role = Role.Button, onClick = onClick)
            .groupInset().padding(vertical = VeloTheme.space.s8),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s14),
    ) {
        Icon(icon, null, Modifier.testTag("$tag-logo").size(VeloTheme.medium(22.dp)), tint = tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s2)) {
            Text(label, Modifier.fillMaxWidth().testTag("$tag-label"), style = VeloTheme.type.body, color = c.text)
            Text(status, Modifier.fillMaxWidth().testTag("$tag-$line"), style = VeloTheme.type.caption, color = c.secondary)
        }
        trailing()
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(VeloTheme.space.s16), tint = c.secondary)
    }
}

/**
 * A saved remote: its name over its address, and its "…" menu, which marks the row while open.
 * A line under it parts it from the next. Its Move Up and Move Down (#317) go where [steps] says, by [onMove].
 * One the user disconnected (#630) is greyed out until it is connected again, and its menu offers Connect in place
 * of Disconnect.
 * One that is another address of a server another saved remote connects ([sameServer], #855) says so under its
 * address, as its sidebar row does.
 */
@Composable
private fun SavedRemoteRow(
    remote: Remote, menuOpen: Boolean, server: RemoteServer? = null, sameServer: Boolean = false, ago: (Long) -> String = { agoText(it) }, steps: (up: Boolean) -> RemoteMove? = { null }, onMove: (RemoteMove) -> Unit = {},
    open: (() -> Unit)? = null,
    onAction: (RemoteAction) -> Unit,
) {
    val c = VeloTheme.surface
    val name = remote.label.ifEmpty { "Remote" }
    // Disconnected remotes still open their details, even on the menu's selected fill.
    val ink = if (remote.disconnected) c.secondary else c.text
    var menu by remember { mutableStateOf(menuOpen) }
    Row(
        // The row whose menu is open stays marked while the menu covers the page around it.
        Modifier.groupBleed().testTag("saved-remote-row-$name").fillMaxWidth().heightIn(min = VeloTheme.medium(64.dp))
            .background(if (menu) c.selected else Color.Transparent)
            // The menu button keeps 4 from the border; the row's words 16, as every row's.
            .padding(start = VeloTheme.space.s16, end = VeloTheme.space.s4, top = VeloTheme.space.s8, bottom = VeloTheme.space.s8),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s14),
    ) {
        // A tap on the remote itself opens its details; the menu button beside it keeps the quick actions.
        // The tap is a node of its own under the row's words, so the name and the address keep their own stops and are
        // not merged into one that says the name again inside the address.
        Box(Modifier.weight(1f).testTag("saved-remote-open-$name")) {
        if (open != null) Box(Modifier.matchParentSize().clickable(role = Role.Button, onClick = open).semantics { contentDescription = "Open details of $name" })
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s14),
        ) {
        Icon(painterResource(remoteIconDrawable(remote.icon, forDevice = false)), null, Modifier.size(VeloTheme.medium(22.dp)).testTag("saved-remote-icon-$name"), tint = if (remote.disconnected) c.secondary else c.accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s2)) {
            Text(name, Modifier.fillMaxWidth().testTag("saved-remote-name-$name"), style = VeloTheme.type.body, color = ink,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(remote.url, Modifier.fillMaxWidth().testTag("saved-remote-address-$name"), style = VeloTheme.type.caption, color = c.secondary,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (sameServer) Text(SAME_SERVER_NOTE, Modifier.fillMaxWidth().testTag("saved-remote-same-server-$name"), style = VeloTheme.type.caption,
                color = c.secondary)
            if (server != null) OlderServerLine(name, server, ago)
        }
        }
        }
        Box {
            RowIconButton(Icons.Default.MoreHoriz, "Actions for $name", { menu = true }, Modifier.testTag("saved-remote-menu-$name"))
            VeloMenu(menu, { menu = false }, Modifier.testTag("remote-menu")) {
                // The details item matches the sidebar's menu; Remove stands apart.
                val up = steps(true)
                val down = steps(false)
                for (item in savedRemoteMenu(isSshLocator(remote.url), up = up != null, down = down != null, disconnected = remote.disconnected)) {
                    if (item.action == RemoteAction.Remove) MenuDivider()
                    MenuItem(item.label, onClick = {
                        menu = false
                        when (item.action) {
                            RemoteAction.MoveUp -> up?.let(onMove)
                            RemoteAction.MoveDown -> down?.let(onMove)
                            else -> onAction(item.action)
                        }
                    }, glyph = remoteActionGlyph(item.action, remote), Modifier.testTag("remote-menu-${remoteActionTag(item.action)}"), enabled = item.enabled,
                        destructive = item.action == RemoteAction.Remove)
                }
            }
        }
    }
    GroupDivider(full = true)
}

/** The note under the saved remotes while Velo checks its own update automatically (#620). */
internal const val SAVED_NOTE_CHECKING = "Velo reads the Latest Stable from Rex's release list whenever it checks for its own updates."

/** The note while it does not: Velo reads the list only with that check. */
internal const val SAVED_NOTE_NOT_CHECKING = "Check for updates automatically is off, so Velo does not read Rex's release list: " +
    "the Latest Stable stays as last read."

/**
 * A saved remote's third line (#620), only when its server is older than the latest Stable: a caution dot and
 * "Rex 1.0.0 · 1.0.1 available", with "(last seen …)" after the version of a remote not connected. Read as one item.
 */
@Composable
private fun OlderServerLine(name: String, server: RemoteServer, ago: (Long) -> String) {
    val latest = server.stable ?: return
    if (server.mark != ServerMark.Older) return
    val c = VeloTheme.surface
    val warning = statusColor(Status.Warning)
    val lastSeen = if (server.live) null else "last seen ${ago(server.seen.seenAt)}"
    val version = server.seen.version
    val said = listOfNotNull("Rex $version", lastSeen, "${latest.version} available").joinToString(", ")
    Row(Modifier.fillMaxWidth().testTag("saved-remote-server-$name").clearAndSetSemantics { contentDescription = said },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s6)) {
        Box(Modifier.testTag("saved-remote-server-dot-$name").size(VeloTheme.sizes.mark).clip(Capsule).background(warning))
        Text(buildAnnotatedString {
            append("Rex $version")
            if (lastSeen != null) append(" ($lastSeen)")
            append(" · ")
            // Keep the version with "available", even when larger type needs more than two lines.
            withStyle(SpanStyle(color = warning)) { append("${latest.version}\u00A0available") }
        }, Modifier.weight(1f).testTag("saved-remote-server-text-$name"), style = VeloTheme.type.caption,
            color = if (server.live) c.text else c.secondary)
    }
}

/** A remote menu item's name in test tags, as the boards name it. */
private fun remoteActionTag(action: RemoteAction) = when (action) {
    RemoteAction.Rename -> "rename"
    RemoteAction.Details -> "details"
    RemoteAction.Remove -> "remove"
    RemoteAction.Disconnect -> "disconnect"
    RemoteAction.Connect -> "connect"
    RemoteAction.NewSession -> "new-session"
    RemoteAction.AddNewTabToHomeScreen -> "add-new-tab-to-home-screen"
    RemoteAction.ChangeIcon -> "change-icon"
    RemoteAction.MoveUp -> "move-up"
    RemoteAction.MoveDown -> "move-down"
}
