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
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.ui.screenSafeDrawing

import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.rounded

/**
 * What "Add Remote…" holds while it is open (H1): whether it is open, the [name] typed and the address [typed] (or scanned). The
 * settings keep it in their session, so folding or unfolding the screen, or leaving the page and coming back, does not lose what was
 * typed; it is in memory only and goes with the settings. A draft with something typed beyond what it opened with is [dirty].
 */
@Stable
internal class AddRemoteDraft(label: String = "", address: String = "") {
    // What the dialog opened with (a link or a test may fill it): leaving it so loses nothing the person typed.
    private var startName = label
    private var startAddress = address
    private var openState by mutableStateOf(false)

    /** Opening or closing it ends the scans started before: what they read is of a dialog that is gone (see [scanToken]). */
    var open: Boolean
        get() = openState
        set(value) {
            if (value != openState) scanToken = Any()
            openState = value
        }

    /**
     * What a scan holds that it started under: the scan's result is put in the draft only while this is still the same object
     * ([acceptsScan]). A close, a clear and an opening replace it, so a result that arrives after any of them, even before the
     * dialog that asked for it has left the composition, is not shown in the next opening.
     */
    var scanToken = Any()
        private set
    var name by mutableStateOf(label)
    var typed by mutableStateOf(RemoteAddressInput(address))

    /** Something was typed or scanned beyond what the dialog opened with: closing it now would lose that. */
    val dirty get() = name != startName || typed.text != startAddress

    /** The dialog was closed with nothing typed beyond what it opened with: only a scan's refusal, which it left, is forgotten. */
    fun closed() {
        scanToken = Any()
        typed = typed.withoutRefusal()
    }

    /** A scan that started under [token] may still tell what it read. */
    fun acceptsScan(token: Any?): Boolean = token != null && token === scanToken

    /** Forgets what was typed: the dialog was left on purpose, or its remote was added. */
    fun clear() {
        scanToken = Any()
        startName = ""
        startAddress = ""
        name = ""
        typed = RemoteAddressInput()
    }
}

/**
 * "Add Remote…" (canvas DlgAddRemote block): a label and a typed address (any locator the core
 * accepts), or a scanned HTTPS URL from the QR button in the address field, with examples under
 * it, and nothing else (D4): an ssh login's jump hosts and proxy are set in the remote's details, which Settings offer once it is
 * added. [add] returns the label of the remote that already has the URL (the dialog stays open and
 * says so), else null once saved; an address a [saved] remote has says so before Add is pressed. A blank label becomes the machine
 * name. The address, which a remote needs, has the keys first. [label] and [address] fill it as it opens when no [draft] is given;
 * a [draft] holds what is typed outside the dialog, and Back, Escape and a tap beside it ask before they drop what it holds.
 */
@Composable
internal fun AddRemoteDialog(
    add: (label: String, url: String, route: SshRouteDraft) -> String?, onDismiss: () -> Unit, label: String = "", address: String = "",
    saved: List<Remote>,
    tailnetState: TailnetState = Tailnet.state,
    draft: AddRemoteDraft = remember { AddRemoteDraft(label, address) },
    scanner: @Composable (onUnavailable: () -> Unit, onCodes: (List<String>) -> Unit) -> Unit = { onUnavailable, onCodes -> QrScanner(onUnavailable, onCodes) },
) {
    val context = LocalContext.current
    var taken by remember { mutableStateOf<String?>(null) }
    var discarding by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    // What the running scan started under ([AddRemoteDraft.scanToken]): another draft, or a close, clear or opening since, ends its say.
    var scanStartedUnder by remember { mutableStateOf<Any?>(null) }
    fun startScan() {
        scanStartedUnder = draft.scanToken
        scanning = true
    }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val fieldFocus = remember { FocusRequester() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) startScan() else scanning = false; cameraDenied = !it }
    val typed = draft.typed
    val accepted = typed.acceptedUrl
    // A saved remote has the address: said at once, as Add's answer would say it.
    val have = accepted?.let { remoteWithUrl(saved, it) }?.label
    val ready = accepted != null && have == null
    val lockedOut = tailnetState as? TailnetState.LockedOut
    var showLockout by remember(lockedOut != null) { mutableStateOf(false) }

    // Back, Escape, a tap beside the dialog and Cancel: ask first while something is typed.
    fun leave() { if (draft.dirty) discarding = true else { draft.closed(); onDismiss() } }

    VeloDialog("Add Remote", ::leave, confirmText = "Add", modifier = Modifier.testTag("add-remote-dialog"), confirmEnabled = ready,
        fieldFocus = fieldFocus, tagPrefix = "add-remote", scrimTag = "dialog-scrim", onConfirm = {
            val url = draft.typed.acceptedUrl
            if (url != null && ready) {
                val already = add(draft.name.trim(), url, SshRouteDraft())
                if (already != null) taken = already else {
                    draft.clear()
                    onDismiss()
                }
            }
        }) {
        if (lockedOut != null) {
            TailnetLockWarningRow(expanded = showLockout, onClick = { showLockout = !showLockout })
            if (showLockout) TailnetLockBlock(lockedOut.nodeKey, lockedOut.rotationKey, tagPrefix = "add-remote-locked-out")
        }
        VeloTextField(draft.name, { draft.name = it; taken = null }, Modifier.fillMaxWidth(), label = "Label",
            placeholder = accepted?.let(::remoteLabel).orEmpty(), tagPrefix = "add-remote-label")
        VeloTextField(typed.text, { draft.typed = RemoteAddressInput(it); taken = null }, Modifier.fillMaxWidth().focusRequester(fieldFocus),
            label = "Address", help = ADDRESS_PLACEHOLDER, mono = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            error = typed.problem ?: (have ?: taken)?.let { "Already added as $it" }, tagPrefix = "add-remote-address",
            trailing = {
                // Read here, inside the dialog: its surface has the overlay's colours.
                val glass = VeloTheme.surface
                Box(
                    Modifier.testTag("add-remote-scan-qr").size(VeloTheme.medium(40.dp).coerceAtLeast(MinTouch)).clip(CircleShape).background(glass.glassSelected)
                        .clickable(role = Role.Button, onClickLabel = null) {
                            cameraUnavailable = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                            if (cameraUnavailable) cameraDenied = false
                            else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                startScan()
                                cameraDenied = false
                            } else permission.launch(Manifest.permission.CAMERA)
                        },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Default.QrCodeScanner, "Scan QR code", Modifier.size(VeloTheme.medium(18.dp)), tint = glass.text) }
            })
        if (cameraUnavailable) Text(CameraUnavailableMessage, color = VeloTheme.surface.secondary)
        if (cameraDenied) CameraDeniedNotice { cameraDenied = false }
        if (scanning) {
            Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(rounded(VeloTheme.radii.card))) {
                scanner({ scanning = false; cameraUnavailable = true }) { payloads ->
                    scanning = false
                    if (draft.acceptsScan(scanStartedUnder)) {
                        draft.typed = draft.typed.scan(payloads)
                        taken = null
                    }
                }
            }
        }
        AddressExamples()
    }
    if (discarding) VeloDialog("Discard this remote?", onDismissRequest = { discarding = false }, confirmText = "Discard", cancelText = "Keep editing",
        text = "The label and address you typed are not saved.", destructive = true, tagPrefix = "add-remote-discard", onConfirm = {
            discarding = false
            draft.clear()
            onDismiss()
        })
}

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
