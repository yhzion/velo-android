package io.github.yhzion.velo.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.platform.LocalUriHandler
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ConnectionFailure
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.NeedsLogsReason
import io.github.yhzion.velo.SendLogsTurnOnNote
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.TailnetState
import io.github.yhzion.velo.core.remoteHost
import io.github.yhzion.velo.tailnetReaches
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.GlassIconButton
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whether the pairing screen puts the camera under the form rather than beside it: on a compact
 * window ([isCompact]) that is not wider than tall. A compact window held sideways (the folded
 * phone, about 880 × 344 dp) has room beside the form, and under it the camera would be a strip.
 */
fun pairingStacks(widthDp: Float, heightDp: Float): Boolean = isCompact(widthDp, heightDp) && widthDp < heightDp

/**
 * "Add by QR code": scan the code `rex server tailscale pair` shows, or type the address. [add] saves
 * the remote on the phone and returns the label of the one that already has the URL, else null;
 * once saved, [onDone] leaves the screen.
 */
@Composable
fun PairingScreen(add: (url: String) -> String?, onDone: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    // An activity made again has the address as it was typed (#1367).
    var address by retain { mutableStateOf(RemoteAddressInput()) }
    var taken by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var cameraUnavailable by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scanning = it; cameraDenied = !it }
    fun submit(accepted: String?) {
        if (accepted == null) return
        val have = add(accepted)
        if (have != null) taken = have else onDone()
    }

    // Clear of the soft keyboard: the field and Add stay reachable while typing.
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val config = LocalConfiguration.current
    val screen = Modifier.fillMaxSize().background(c.surface).windowInsetsPadding(WindowInsets.screenSafeDrawing).padding(s.rowPadding)
    val form: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(s.gap)) {
                GlassIconButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", onBack)
                Text("Add by QR code", color = c.text, style = VeloTheme.type.screenTitle)
            }
            Spacer(Modifier.height(s.menuPadding))
            Text(
                "On the computer run `rex server tailscale pair`, then scan its QR code or type the remote's address.",
                color = c.secondary,
            )
            Spacer(Modifier.height(s.rowPadding))
            VeloTextField(
                value = address.text,
                onValueChange = { address = RemoteAddressInput(it); taken = null },
                label = "Address",
                placeholder = ADDRESS_PLACEHOLDER,
                error = address.problem ?: taken?.let { "Already added as $it" },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit(address.acceptedUrl) }),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(s.overlayPadding))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(s.gap), verticalArrangement = Arrangement.spacedBy(s.gap)) {
                VeloButton("Add", { submit(address.acceptedUrl) }, kind = ButtonKind.Primary, enabled = address.acceptedUrl != null)
                VeloButton("Scan QR code", onClick = {
                    cameraUnavailable = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                    if (cameraUnavailable) cameraDenied = false
                    else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        scanning = true
                        cameraDenied = false
                    } else permission.launch(Manifest.permission.CAMERA)
                })
            }
            if (cameraUnavailable) {
                Text(CameraUnavailableMessage, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = c.secondary)
            }
            if (cameraDenied) {
                Spacer(Modifier.height(s.overlayPadding))
                CameraDeniedNotice { cameraDenied = false }
            }
        }
    }
    val camera: @Composable (Modifier) -> Unit = { modifier ->
        if (scanning) {
            Box(modifier.clip(rounded(VeloTheme.radii.card))) {
                QrScanner(onUnavailable = { scanning = false; cameraUnavailable = true }) { payloads ->
                    scanning = false
                    taken = null
                    address = scanAndSave(address, payloads, ::submit)
                }
            }
        }
    }
    // A narrow upright window has no room for the camera beside the form: it goes under the form
    // and takes the height the form leaves. Without the camera the form stays in the middle.
    if (pairingStacks(config.screenWidthDp.toFloat(), config.screenHeightDp.toFloat())) {
        Column(screen, verticalArrangement = Arrangement.spacedBy(s.rowPadding)) {
            form(if (scanning) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().weight(1f))
            camera(Modifier.weight(1f).fillMaxWidth())
        }
    } else {
        Row(screen, horizontalArrangement = Arrangement.spacedBy(s.rowPadding)) {
            form(Modifier.weight(1f).fillMaxHeight())
            camera(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/**
 * One camera frame on the first-run screen: the field takes what [RemoteAddressInput.scan] made of
 * [payloads], and only an address it accepted is [save]d. Rex's App Store code and a pairing link
 * save nothing and leave their sentence in the field (#659).
 */
internal fun scanAndSave(address: RemoteAddressInput, payloads: List<String>, save: (String) -> Unit): RemoteAddressInput =
    address.scan(payloads).also { scanned -> scanned.acceptedUrl?.let(save) }

/**
 * Only a failed route can be helped by joining a tailnet. An HTTP response already reached the host, and a route
 * that a tailnet does not reach — a host on another VPN, or a name nowhere near one — stays as it is (#794). A login
 * does not join a tailnet that requires logs: the node is turned away again. That state ([TailnetState.NeedsLogs])
 * offers Turn on instead (#787), which sends the node's logs to Tailscale.
 */
internal fun pairingOffersLogin(
    failure: ConnectionFailure?,
    state: TailnetState,
    host: String?,
    magicDnsSuffix: String,
    everJoined: Boolean,
): Boolean =
    state !is TailnetState.Running && state != TailnetState.NeedsLogs && state !is TailnetState.LockedOut && failure != null && (failure.code == "unreachable" ||
        failure.code == "connect_failed" && !failure.text.contains("(HTTP ")) &&
        tailnetReaches(host, magicDnsSuffix, everJoined)

/**
 * Keep the saved address while an optional Tailscale login opens the route to it, or Turn on does where the tailnet
 * requires logs (#787). Either asks for the host to be opened once it connects, as another host may be the active one.
 */
@Composable
internal fun PairingConnection(app: AppController, conn: HostConnection, onDone: () -> Unit) {
    val state = Tailnet.state
    val login = rememberTailnetLogin(app)
    val uri = LocalUriHandler.current
    val failure = conn.failure
    var opensTheHost by rememberSaveable(conn.url) { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(conn, conn.connected) {
        if (conn.connected) {
            if (opensTheHost) app.activate(conn.url)
            done()
        }
    }
    val waiting = login.wanted || login.waitingFor != null
    // The leave for the phone's local network (#716), asked for from a remote that was just added and waits for it.
    val localNetworkAsk = rememberLocalNetworkAsk(app)
    val phase = connectionPhase(conn.state.status, removed = false, noNetwork = app.defaultNetwork.noNetwork)
    val offerLogin = pairingOffersLogin(failure, state, remoteHost(conn.url),
        app.settings.tailnetMagicDnsSuffix, app.settings.tailnetEverJoined)
    Column(Modifier.fillMaxSize().background(VeloTheme.surface.surface).windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(VeloTheme.sizes.rowPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.menuPadding, Alignment.CenterVertically)) {
        Text(conn.url, style = VeloTheme.type.screenTitle, color = VeloTheme.surface.text)
        Text(if (waiting) "Waiting for Tailscale login…" else failure?.text ?: phase.words,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VeloTheme.surface.secondary)
        // A tailnet that requires logs turns the node away: Turn on sends the logs and starts the node again (#787).
        // Pairing goes on by itself when it runs, as it does after a login, and opens the host as a login does.
        if (state == TailnetState.NeedsLogs) {
            SelectionContainer {
                Text(NeedsLogsReason, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VeloTheme.surface.dangerText)
            }
            VeloButton("Turn on", { opensTheHost = true; app.setTailnetSendLogs(true) }, kind = ButtonKind.Primary, tag = "pairing-send-logs-button")
            Text(SendLogsTurnOnNote, color = VeloTheme.surface.secondary)
        } else if (state is TailnetState.LockedOut) {
            TailnetLockBlock(state.nodeKey, state.rotationKey)
        } else if (offerLogin || waiting) {
            if (waiting) {
                VeloButton("Open the login page again", { app.reopenTailnetPage(uri) },
                    enabled = !login.wanted, kind = ButtonKind.Primary)
            } else ControlLoginAction(app.settings.tailnetControlUrl, app.settings.tailnetControlLocked, "Log in to Tailscale", {
                opensTheHost = true
                app.logInToTailnet(uri, it)
            })
            login.unopened?.let { SelectionContainer { Text("Open in a browser: $it") } }
        }
        if (phase == ConnectionPhase.LocalNetwork) {
            Text(LOCAL_NETWORK_MESSAGE, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VeloTheme.surface.secondary)
            VeloButton("Allow Local Access", localNetworkAsk.allow, kind = ButtonKind.Primary)
            if (localNetworkAsk.asked()) VeloButton("Open Settings", localNetworkAsk.settings)
        }
        if (phase.canReconnect && !waiting) {
            VeloButton("Reconnect", { app.reconnect(conn) })
        }
        VeloButton("Done", onDone, kind = ButtonKind.Text)
    }
}

internal const val CameraUnavailableMessage = "No camera is available. Type the address instead."

/** Said when the camera permission was denied: scanning cannot start, and only the system settings can allow it. */
const val CAMERA_DENIED_MESSAGE = "Camera access is off. Allow it in Settings to scan a code."

/**
 * [CAMERA_DENIED_MESSAGE] with a button to the app's page in the system settings, where the
 * permission can be allowed. When the user comes back from there with the camera allowed,
 * [onGranted] runs, so the notice does not claim the camera is off any longer.
 */
@Composable
fun CameraDeniedNotice(onGranted: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val granted by rememberUpdatedState(onGranted)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) granted()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.menuPadding)) {
        Text(CAMERA_DENIED_MESSAGE, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = VeloTheme.surface.danger)
        VeloButton("Open Settings", {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        })
    }
}

/** The back camera, reporting the decoded QR payloads from one frame for the form to validate. */
@Composable
internal fun QrScanner(onUnavailable: () -> Unit, onCodes: (List<String>) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val decoder = remember { PairingQrDecoder() }
    val stopped = remember { AtomicBoolean() }
    val disposed = remember { mutableStateOf(false) }
    val frameLock = remember { Any() }
    val preview = remember { Preview.Builder().build() }
    val analysis = remember {
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
    }
    val unavailable by rememberUpdatedState(onUnavailable)
    val reportCodes by rememberUpdatedState(onCodes)
    val future = remember(context) { ProcessCameraProvider.getInstance(context) }
    DisposableEffect(Unit) {
        onDispose {
            disposed.value = true
            stopped.set(true)
            // Wait only for the in-flight luminance copy and close, not for ZXing.
            synchronized(frameLock) { }
            analysis.clearAnalyzer()
            if (future.isDone) runCatching { future.get().unbind(preview, analysis) }
            executor.shutdown()
        }
    }
    AndroidView(factory = { ctx ->
        val view = PreviewView(ctx)
        future.addListener({
            if (stopped.get()) return@addListener
            val provider = try {
                future.get()
            } catch (_: java.util.concurrent.ExecutionException) {
                unavailable()
                return@addListener
            }
            preview.surfaceProvider = view.surfaceProvider
            analysis.setAnalyzer(executor) { proxy ->
                val source = synchronized(frameLock) {
                    try {
                        if (stopped.get()) return@setAnalyzer
                        val y = proxy.planes.firstOrNull() ?: return@setAnalyzer
                        val crop = proxy.cropRect
                        // In YUV_420_888 the Y plane always has pixel stride 1.
                        decoder.luminanceSource(
                            y.buffer, proxy.width, proxy.height, y.rowStride,
                            crop.left, crop.top, crop.right, crop.bottom, proxy.imageInfo.rotationDegrees,
                        )
                    } finally {
                        proxy.close()
                    }
                } ?: return@setAnalyzer
                val payloads = decoder.decode(source)
                if (payloads.isNotEmpty() && stopped.compareAndSet(false, true)) {
                    ContextCompat.getMainExecutor(ctx).execute {
                        if (!disposed.value) reportCodes(payloads)
                    }
                }
            }
            try {
                val lens = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
                    else CameraSelector.DEFAULT_FRONT_CAMERA
                provider.bindToLifecycle(owner, lens, preview, analysis)
            } catch (_: androidx.camera.core.CameraInfoUnavailableException) {
                unavailable()
            } catch (_: IllegalArgumentException) {
                unavailable()
            } catch (_: IllegalStateException) {
                unavailable()
            }
        }, ContextCompat.getMainExecutor(ctx))
        view
    }, modifier = Modifier.fillMaxSize())
}
