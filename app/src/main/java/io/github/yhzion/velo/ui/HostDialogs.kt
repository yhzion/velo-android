package io.github.yhzion.velo.ui

import io.github.yhzion.velo.ui.theme.monoAt
import io.github.yhzion.velo.ui.theme.lineBox
import io.github.yhzion.velo.ui.theme.Eyebrow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.remoteLabel
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.readyToConfirm
import io.github.yhzion.velo.core.route
import io.github.yhzion.velo.core.withTypedHopAdded
import io.github.yhzion.velo.ui.screenSafeDrawing

import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.rounded

/**
 * "Add Remote…" (canvas DlgAddRemote block): a label and a typed address (any locator the core
 * accepts), or a scanned HTTPS URL from the QR button in the address field, with examples under
 * it. [add] returns the label of the remote that already has the URL (the dialog stays open and
 * says so), else null once saved. A blank label becomes the machine name. The address, which a
 * remote needs, has the keys first. [label] and [address] fill it as it opens.
 *
 * For an address the core takes as an ssh login, an Advanced row under the address holds the login's jump hosts and proxy (#886,
 * [SshRouteRows]); there is none for any other address, which judges nothing of what the rows hold. What they hold goes to [add] with
 * the label and the URL, and Add stays disabled while a hop or a proxy field in it is refused; a hop typed and not yet added is added
 * then. An address a saved remote already has keeps the rows that remote has, and the dialog says so. [saved] are the remotes it
 * offers as a jump host.
 */
@Composable
fun AddRemoteDialog(
    add: (label: String, url: String, route: SshRouteDraft) -> String?, onDismiss: () -> Unit, label: String = "", address: String = "",
    saved: List<Remote>,
    tailnetState: TailnetState = Tailnet.state,
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(label) }
    var typed by remember { mutableStateOf(RemoteAddressInput(address)) }
    var taken by remember { mutableStateOf<String?>(null) }
    // Memory only: the draft holds the proxy's password, which is never kept.
    var route by remember { mutableStateOf(SshRouteDraft()) }
    var advanced by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scanning = it; cameraDenied = !it }
    val accepted = typed.acceptedUrl
    val sshLogin = accepted?.takeIf(::isSshLocator)
    // Only an ssh login's rows are on screen to be judged: another address saves none of what they hold.
    val refused = sshLogin?.let { !route.readyToConfirm(target = it) } ?: false
    val ready = accepted != null && !refused
    val lockedOut = tailnetState as? TailnetState.LockedOut
    var showLockout by remember(lockedOut != null) { mutableStateOf(false) }

    VeloDialog("Add Remote", onDismiss, confirmText = "Add", modifier = Modifier.testTag("add-remote-dialog"), confirmEnabled = ready,
        fieldFocus = fieldFocus, tagPrefix = "add-remote", scrimTag = "dialog-scrim", onConfirm = {
            val url = typed.acceptedUrl
            if (url != null && !refused) {
                val have = add(name.trim(), url, route.withTypedHopAdded())
                if (have != null) taken = have else onDismiss()
            }
        }) {
        if (lockedOut != null) {
            TailnetLockWarningRow(expanded = showLockout, onClick = { showLockout = !showLockout })
            if (showLockout) TailnetLockBlock(lockedOut.nodeKey, lockedOut.rotationKey, tagPrefix = "add-remote-locked-out")
        }
        VeloTextField(name, { name = it; taken = null }, Modifier.fillMaxWidth(), label = "Label",
            placeholder = accepted?.let(::remoteLabel).orEmpty(), tagPrefix = "add-remote-label")
        VeloTextField(typed.text, { typed = RemoteAddressInput(it); taken = null }, Modifier.fillMaxWidth().focusRequester(fieldFocus),
            label = "Address", help = ADDRESS_PLACEHOLDER, mono = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            error = typed.problem ?: taken?.let { "Already added as $it" }, tagPrefix = "add-remote-address",
            trailing = {
                // Read here, inside the dialog: its surface has the overlay's colours.
                val glass = VeloTheme.surface
                Box(
                    Modifier.testTag("add-remote-scan-qr").size(VeloTheme.medium(40.dp)).clip(CircleShape).background(glass.glassSelected)
                        .clickable(role = Role.Button, onClickLabel = null) {
                            cameraUnavailable = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                            if (cameraUnavailable) cameraDenied = false
                            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                scanning = true
                                cameraDenied = false
                            } else permission.launch(Manifest.permission.CAMERA)
                        },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.QrCodeScanner, "Scan QR code", Modifier.size(VeloTheme.medium(18.dp)), tint = glass.text) }
            })
        // Only for an address the core takes as an ssh login (#886).
        sshLogin?.let { login ->
            SshRouteRows(advanced, { advanced = !advanced }, route, { route = it; taken = null }, saved, target = login, tagPrefix = "add-remote")
            // An address a saved remote already has: nothing of these rows is kept, and that remote's are the ones to change.
            val kept = route.withTypedHopAdded().route()
            if (kept != null && !kept.isEmpty()) taken?.let { label ->
                Text(notSavedNote(label), Modifier.fillMaxWidth().testTag("add-remote-route-not-saved"), style = VeloTheme.type.caption,
                    color = VeloTheme.surface.secondary)
            }
        }
        if (cameraUnavailable) Text(CameraUnavailableMessage, color = VeloTheme.surface.secondary)
        if (cameraDenied) CameraDeniedNotice { cameraDenied = false }
        if (scanning) {
            Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(rounded(VeloTheme.radii.card))) {
                QrScanner(onUnavailable = { scanning = false; cameraUnavailable = true }) { payloads ->
                    scanning = false
                    typed = typed.scan(payloads)
                    taken = null
                }
            }
        }
        AddressExamples()
    }
}

/** What the dialog says under the Advanced rows once Add found the address saved already: nothing of them is kept. */
internal fun notSavedNote(label: String): String = "Not saved: $label is already saved. Change its jump hosts and proxy in its details."

/** What an address looks like: a Rex server's and an ssh login's, in a box under the fields. */
@Composable
private fun AddressExamples() {
    val c = VeloTheme.surface
    val mono = monoAt(13f)
    Column(
        Modifier.fillMaxWidth().testTag("add-remote-examples").clip(rounded(VeloTheme.space.s16)).background(c.glass)
            .padding(horizontal = VeloTheme.medium(14.dp), vertical = VeloTheme.space.s12),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(6.dp)),
    ) {
        Eyebrow("EXAMPLES", color = c.secondary)
        Text("https://rex.example.ts.net", Modifier.fillMaxWidth().testTag("add-remote-example-https").lineBox(mono), style = mono, color = c.text)
        Text("ssh://user@rex.example.ts.net", Modifier.fillMaxWidth().testTag("add-remote-example-ssh").lineBox(mono), style = mono, color = c.text)
    }
}

/** "Remove Remote…": asks first. Removing forgets the remote on this phone; no server is told. */
@Composable
fun RemoveRemoteDialog(remote: Remote, remove: () -> Unit, onDismiss: () -> Unit) {
    VeloDialog("Remove ${remote.label.ifEmpty { "Remote" }}?", onDismiss, confirmText = "Remove",
        destructive = true, onConfirm = { remove(); onDismiss() }) {
        Text(remote.url, style = VeloTheme.type.body, color = VeloTheme.surface.text)
        Text("It is removed from this phone only. Its sessions keep running on the computer.",
            style = VeloTheme.type.body, color = VeloTheme.surface.secondary)
    }
}

/** The words of the offer for a remote the user disconnected (#630). */
fun disconnectedOfferText(label: String): String = "“${label.ifEmpty { "Remote" }}” is disconnected."

/** The offer's other button: the remote stays disconnected. */
const val NotNowCommand = "Not now"

/**
 * A remote the user disconnected (#630) was asked for, as by a tap on its row or from the palette. Nothing is sent
 * to it. Connect opens it again and makes it the remote the workspace draws ([connect]); Not now, Back and a tap
 * beside the dialog leave it as it is ([onDismiss]).
 */
@Composable
fun ConnectRemoteDialog(remote: Remote, connect: () -> Unit, onDismiss: () -> Unit) {
    VeloDialog(disconnectedOfferText(remote.label), onDismiss, confirmText = ConnectRemoteCommand, cancelText = NotNowCommand,
        modifier = Modifier.testTag("connect-remote-dialog"), tagPrefix = "connect-remote", scrimTag = "dialog-scrim",
        onConfirm = { connect(); onDismiss() }) {
        Text("Velo sends nothing to it until you connect it again.", style = VeloTheme.type.body, color = VeloTheme.surface.secondary)
    }
}

/**
 * The same offer where a home-screen shortcut's or a pane notification's notice goes
 * ([io.github.yhzion.velo.disconnectedLaunchGate]): the launch took the workspace's place, so the words stand alone,
 * with Connect and Not now spaced as that notice's buttons are. Nothing is sent to the remote unless Connect is chosen.
 */
@Composable
internal fun DisconnectedRemoteNotice(remote: Remote, connect: () -> Unit, leave: () -> Unit) {
    BackHandler(onBack = leave)
    val c = VeloTheme.surface
    Column(Modifier.fillMaxSize().testTag("disconnected-notice").windowInsetsPadding(WindowInsets.screenSafeDrawing)
        .padding(VeloTheme.sizes.overlayPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.overlayPadding, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(disconnectedOfferText(remote.label), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.text, textAlign = TextAlign.Center)
        VeloButton(ConnectRemoteCommand, connect, kind = ButtonKind.Primary, tag = "disconnected-connect")
        VeloButton(NotNowCommand, leave, kind = ButtonKind.Secondary, tag = "disconnected-leave")
    }
}
