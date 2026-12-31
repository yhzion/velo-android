package io.github.yhzion.velo.ui

import io.github.yhzion.velo.PaneNotificationGate
import io.github.yhzion.velo.PaneNotificationLaunches
import io.github.yhzion.velo.LaunchKind
import io.github.yhzion.velo.PaneNotificationNotice
import io.github.yhzion.velo.Tailnet
import io.github.yhzion.velo.newTabWithArgs
import io.github.yhzion.velo.notYetRows
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import android.Manifest
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Text
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.HomeShortcuts
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.NativeShortcutRules
import io.github.yhzion.velo.ShortcutLabels
import io.github.yhzion.velo.ShortcutTarget
import io.github.yhzion.velo.newTabShortcut
import io.github.yhzion.velo.shortcutLabels
import io.github.yhzion.velo.PaneAddress
import io.github.yhzion.velo.LocalPaneOpenRules
import io.github.yhzion.velo.core.PaneJump
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.WindowInfo
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.shellBlock
import io.github.yhzion.velo.core.takesInput
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.ToastSurface
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.KeyTouch
import io.github.yhzion.velo.ui.theme.ShownTap
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.veloSizes
import io.github.yhzion.velo.ui.theme.feel

/** Fold posture as observed by the activity. */
data class FoldInfo(val tabletop: Boolean = false, val hingeTopPx: Int = 0)

private data class TabTransfer(val remote: Remote, val conn: HostConnection, val row: TabRow)

@Composable
internal fun TransferTabDialog(tabName: String, destinations: List<SessionInfo>, onDismiss: () -> Unit, onMove: (String) -> Unit) {
    var picked by retain { mutableStateOf<String?>(null) }
    val target = destinations.firstOrNull { it.id == picked }
    VeloDialog(title = "Move Tab to Session", onDismissRequest = onDismiss, confirmText = "Move",
        confirmEnabled = target != null, focusCancel = true, onConfirm = { target?.let { onMove(it.id) } },
        text = when {
            destinations.isEmpty() -> "No destination is available for this tab."
            target == null -> "Choose a session for $tabName."
            else -> "Move $tabName to ${target.label.ifBlank { target.id }}?"
        }) {
        for (s in destinations) {
            val label = when {
                s.label.isBlank() -> s.id
                destinations.count { it.label == s.label } > 1 -> "${s.label} (${s.id})"
                else -> s.label
            }
            VeloButton(label, { picked = s.id }, kind = if (s.id == picked) ButtonKind.Primary else ButtonKind.Secondary)
        }
    }
}

/** The question Reset Terminal asks first (#647): Cancel sends nothing, and Reset asks the server for the focused pane. */
@Composable
internal fun ResetTerminalDialog(onDismiss: () -> Unit, onReset: () -> Unit) {
    VeloDialog(
        title = ResetTerminalTitle,
        onDismissRequest = onDismiss,
        confirmText = ResetTerminalConfirm,
        focusCancel = true,
        text = ResetTerminalText,
        tagPrefix = "reset-terminal",
        onConfirm = {
            onReset()
            onDismiss()
        },
    )
}

/**
 * The active remote's session: [conn] is the connection the panes, key bar and palette act on.
 * [onSettings] opens the app's settings (the sidebar's gear, the palette) at the page a `rex://settings/…` link names
 * when it has one ([RexLink.Settings]), and else at its start, and [onTailscale]
 * This Device's own screen (its row).
 */
@OptIn(ExperimentalLayoutApi::class, kotlinx.coroutines.FlowPreview::class)
@Composable
internal fun Workspace(
    app: AppController, conn: HostConnection, input: TerminalInputView, fold: FoldInfo, notification: PaneNotificationGate?,
    launches: PaneNotificationLaunches, settingsOpen: Boolean, onSettings: (RexLink.Settings?) -> Unit, onTailscale: () -> Unit,
) {
    // The state without the titles, which an agent changes many times a second: the workspace is not composed
    // again for each. What draws a title reads [HostConnection.state] itself: the caption, the rail's wheel, the
    // overview's cards, the minimized panes, the pane picker, the palette and the dialogs.
    val state = conn.steady
    val s = app.settings
    val view = LocalView.current
    // What is open and holds what the person typed or chose, or asks something, is retained: an activity made again, as for
    // a new system font size, has it as it was (#1367). A retained value must hold nothing of the activity: the question of
    // a link acts through it, so that one goes and a tap on the link asks it again.
    var sidebar by retain { mutableStateOf(false) }
    var fullScreen by retain(app) { mutableStateOf(false) }
    val sidebarShown = sidebar && !fullScreen
    val terminalKeyboardAllowed = !fullScreen || s.fullScreenKeyboard
    var keyboardBeforeFullScreen by retain(app) { mutableStateOf<FullScreenImeTarget?>(null) }
    // An Activity row's pane opens in steps, each once the remote's state shows the last (#642): that outlives the tap
    // and the sidebar closing over it. A row chosen meanwhile ends it, so does the person asking the remote to show
    // anything else ([HostConnection.navigations]), and so does another remote becoming the one drawn, by a row, a
    // chip or an SSH question's notification: the opener reads which remote is drawn as it sends each step.
    val scope = rememberCoroutineScope()
    val openRules = LocalPaneOpenRules.current
    val activityOpener = remember(scope, openRules, app) { ActivityOpener(scope, openRules) { app.active } }
    // State that names a tab or pane belongs to one host: a host switch starts it afresh. Only a switch
    // made on the overview's strip hands the next host's overview what it opens with (#236).
    val overviewCarry = remember { OverviewCarry() }
    // Every tab of every connected remote, for the overview's row to walk (#508). The order is the core's, of the
    // states without their titles: it is worked out again only when a remote, a session or a tab comes or goes, and
    // only while something reads it (the open row).
    val globalOrder = remember(app) {
        derivedStateOf {
            app.globalTabs.order(globalInput(app.rows, { app.ownConnection(it)?.steady }, app.activeRemote?.id, newTabs = s.overviewNewTabCard))
        }
    }
    // The rail's window wheel walks the same order, without New Tab cards (#510).
    val wheelOrder = remember(app) {
        derivedStateOf { wheelOrderOf(app) }
    }
    // The places the person visited (#634): the app's, whichever remote's workspace is drawn. A navigation of the
    // person's is told to the history where it is sent; what is shown is told here, and the navigation ends when its
    // place shows. What merely appears (the server's own step, a tab another client picked) writes nothing.
    val places = app.places
    LaunchedEffect(app, places) { snapshotFlow { shownPlace(app) }.collect { places.visits.shown(it) } }
    // A place gone to that is not shown within [PlaceWaitMillis] is given up: steps are offered again and the history
    // stays as it was. Given up, it still lands when its place shows, however late; one that asked nothing of a
    // remote is forgotten after [PlaceOwedMillis].
    val placeWait = places.waits.intValue
    LaunchedEffect(placeWait) {
        if (places.visits.waiting) {
            delay(PlaceWaitMillis)
            places.visits.giveUp()
        }
        if (places.visits.owed) {
            delay(PlaceOwedMillis - PlaceWaitMillis)
            places.visits.forget()
        }
    }
    // Whether Previous place and Next place can go now: no navigation is on its way, and an entry on that side is
    // still there. Derived: read again when the visits or a remote's state change, and composing the workspace again
    // only when an answer changes.
    val placeWays by remember(app, places) {
        derivedStateOf {
            places.changes.intValue
            val being = placeBeing(app)
            PlaceWays(places.visits.canStep(forward = false, being), places.visits.canStep(forward = true, being))
        }
    }
    // Read here, so that the chords set in the effect below are offered again when an answer changes.
    val canGoBack = placeWays.back
    val canGoForward = placeWays.forward
    // Set below, once the dialogs it reads are declared.
    val elsewhereNow = remember { object { var run: (GlobalSlot, Arrival?) -> Boolean = { _, _ -> false } } }
    val global = remember(app) {
        GlobalSource(
            rules = app.globalTabs, order = { globalOrder.value }, active = { app.activeRemote?.id },
            card = card@{ slot ->
                val remote = app.rows.firstOrNull { it.id == slot.remote } ?: return@card null
                val c = app.connectionOf(remote) ?: return@card null
                // With its titles: the card that reads this is composed again for each, and no other.
                val now = c.state
                val session = now.sessions.firstOrNull { it.id == slot.session } ?: return@card null
                val row = slot.tab?.let {
                    val tab = tabOf(now, slot.session, it) ?: return@card null
                    // A background remote's locally selected tab is not the one on screen.
                    if (tab.shown && app.activeRemote?.id != slot.remote) tab.copy(shown = false) else tab
                }
                // Its panes are streamed and drawn by its own remote's connection (#511).
                OtherCard(row, c.connected, c.activityReadState, remote.label.ifEmpty { "Remote" }, session.label.ifEmpty { "Session" }, conn = c)
            },
            elsewhere = { slot, arrival -> elsewhereNow.run(slot, arrival) },
            pageOrder = { wheelOrder.value },
        )
    }
    val overview = rememberOverviewState(conn, overviewCarry, global) { id -> if (id != conn.state.window) notification?.leave?.invoke() }
    val density = LocalDensity.current
    // An input method's inset that covers the whole window takes no room (#325); whether one is shown is read as it is.
    val imeInsets = WindowInsets.screenIme
    val keyboard = WindowInsets.isImeVisible
    var palette by retain(conn) { mutableStateOf(false) }
    // The search field owns a separate IME while the palette is open.
    var terminalImeOccupiedSpace by retain(conn) { mutableStateOf(false) }
    var terminalKeyboardBeforePalette by retain(conn) { mutableStateOf(false) }
    /** Open the palette, from the sidebar or the hardware shortcut: both remember whether the terminal's keyboard was up. */
    fun openPalette() {
        terminalKeyboardBeforePalette = keyboard && input.hasFocus()
        // A hardware keyboard may leave the IME visible with a zero-height frame.
        terminalImeOccupiedSpace = imeInsets.getBottom(density) > 0 && input.hasFocus()
        palette = true
    }
    var confirm by retain(conn) { mutableStateOf<Confirm?>(null) }
    // The pane Reset Terminal was chosen for in the palette; the question is asked while it is set.
    var resetting by retain(conn) { mutableStateOf<String?>(null) }
    // However a close dialog ends (Cancel, Back, another dialog, its target gone, another host), it
    // tells whoever asked. Watched here and not where it is drawn: a screen that covers the panes
    // (a notification) leaves the dialog out for a while, and it is still open.
    val openConfirm = confirm
    DisposableEffect(openConfirm) { onDispose { openConfirm?.end() } }
    // The whole message of an error notice that was cut, once it was tapped (#1304).
    var wholeError by retain(conn) { mutableStateOf<String?>(null) }
    // Upload to Shell Folder… of the palette (#1057): the focused pane it was chosen for, taken as Compose takes it.
    fun openShellUpload(session: String, block: String) {
        // A shell's folder alone takes an upload (#1220): a pane of another creator has none.
        if (notification?.canUsePane() == false || app.drafting || app.active !== conn || app.removed != null ||
            !conn.state.showsComposerPane(session, block) || !conn.state.shellBlock(block)) return
        val epoch = conn.composerTarget(session, block)
        if (epoch == 0L) conn.error = "The pane is no longer available. Reopen the command here."
        else {
            // A notification opened meanwhile would make the workspace again and end the run (#1311): it waits, as behind a draft.
            launches.draftOpened()
            app.openShellUpload(ShellUploadTarget(conn, session, block, epoch, composerTargetLabel(app.activeRemote?.label, conn.state, block)))
        }
    }
    fun openComposer(session: String, block: String) {
        // Compose types into a shell and sends its files to the shell's host (#1220): a pane of another creator takes neither.
        if (notification?.canUsePane() != false && !app.drafting && app.active === conn && app.removed == null &&
            conn.state.showsComposerPane(session, block) && conn.state.shellBlock(block)) {
            val epoch = conn.composerTarget(session, block)
            if (epoch != 0L) {
                launches.draftOpened()
                app.openComposer(ComposerTarget(conn, session, block, epoch, composerTargetLabel(app.activeRemote?.label, conn.state, block)))
            } else conn.error = "The pane is no longer available. Reopen its menu."
        }
    }
    // Insert Photo… and Insert File… of the palette (#656): the pane they were chosen for, taken as Compose takes it,
    // until the document picker answers. What it picks goes there as a draft of that one file, with no draft opened.
    // Retained: the picker answers to the activity that is there then, which can be one made again meanwhile (#1359).
    var inserting by retain(conn) { mutableStateOf<ComposerTarget?>(null) }
    val insertContext = LocalContext.current.applicationContext
    val insertPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = inserting
        inserting = null
        if (uri != null && target != null) insertDocument(insertContext.contentResolver, target, uri)
    }
    fun insert(mime: String?, session: String?, block: String?) {
        if (mime == null) return
        if (session == null || block == null) return
        // Before the picker opens (#1220): what it picks would go to a shell's host and be typed there.
        if (!conn.state.shellBlock(block)) return
        val epoch = conn.composerTarget(session, block)
        if (epoch == 0L) {
            conn.error = "The pane is no longer available."
            return
        }
        inserting = ComposerTarget(conn, session, block, epoch, composerTargetLabel(app.activeRemote?.label, conn.state, block))
        try { insertPicker.launch(arrayOf(mime)) } catch (_: ActivityNotFoundException) {
            inserting = null
            conn.error = "No document picker is available."
        }
    }
    var renaming by retain { mutableStateOf<Renaming?>(null) }
    var transferring by retain { mutableStateOf<TabTransfer?>(null) }
    // A paste from the keyboard that waits for its question ([TerminalInputView.onPasteQuestion]).
    var keyboardPaste by retain(conn) { mutableStateOf<KeyboardPaste?>(null) }
    // A link a pane printed that launches another app ([LinkTap.Ask]), one a program set under
    // other text ([LinkTap.Hidden]) or one that needs a new forward ([LinkTap.Forward]), waiting for its question.
    var linkQuestion by remember(conn) { mutableStateOf<LinkQuestion?>(null) }
    // The Forward Port picker (#633) and its question act on the connection, the link, the session and the pane they
    // opened on, and end when any of those goes. A port chosen there goes on to the forward question, as a tapped link does.
    var forwardPort by retain(conn) { mutableStateOf<ForwardTarget?>(null) }
    // Retained: an activity made again, as for a new system font size, shows the page that was open (#1359).
    var blocks by retain(conn, state.session, conn.linkGeneration) { mutableStateOf<RexPanel?>(null) }
    // The Rex audio streams outlive the Rex Blocks dialog that starts them: they belong to this remote's
    // workspace, so switching session or closing the dialog keeps a speaker playing while Velo stays on screen.
    val rexAudioContext = LocalContext.current.applicationContext
    val rexAudio = remember(conn, rexAudioContext) {
        RexAudioRuns(
            conn, rexAudioContext,
            speakerDeclined = app.settings.speakerDeclined, microphoneDeclined = app.settings.microphoneDeclined,
        )
    }
    val rexAudioOwner = LocalLifecycleOwner.current
    DisposableEffect(rexAudio, rexAudioOwner) {
        val observer = rexAudioLifetime(rexAudio::stopAll)
        rexAudioOwner.lifecycle.addObserver(observer)
        onDispose {
            rexAudioOwner.lifecycle.removeObserver(observer)
            rexAudio.stopAll()
        }
    }
    var workspaceLive by remember(conn) { mutableStateOf(true) }
    DisposableEffect(conn) { onDispose { workspaceLive = false } }
    // A forward is made through a shell's programs (#1220): a pane of another creator ends the picker and its question.
    fun current(target: ForwardTarget) = workspaceLive && app.active === conn && app.removed == null &&
        target.isCurrent(conn.linkGeneration, conn.steady) && conn.steady.shellBlock(target.block)
    fun forwardPortFor(block: String) {
        if (linkQuestion != null || forwardPort != null) return
        conn.steady.session?.let { ForwardTarget(conn.linkGeneration, it, block) }?.takeIf(::current)?.let { forwardPort = it }
    }
    val fileContext = LocalContext.current
    val files = remember { RemoteFileOpener.of(fileContext) }
    // The links Rex users ask this phone to open (`rex open`, #546), while this workspace is on screen: a web link
    // opens at once, one to the remote's loopback asks with the forward question, as a tap on one does, and a file
    // of the remote or a mail link asks first too (#791). The file dialogs are questions as well: a request that comes
    // while the question before an app package or a download's dialog waits is answered `busy` (#791).
    val callbackScreen by rememberUpdatedState(!settingsOpen && !palette && confirm == null && !app.drafting && !overview.isOpen)
    val blocksOpen by rememberUpdatedState(blocks != null)
    val urlOpens = remember(conn) {
        UrlOpens(question = { linkQuestionOnScreen(linkQuestion, forwardPort) }, ask = { linkQuestion = it },
            files = RexFileOpener { block, path, why, done -> files.open(conn, block, path, why = why, done = done) },
            fileDialog = { files.question != null || files.download?.shown == true },
            callbackOnScreen = { workspaceLive && callbackScreen && app.resumedActivities > 0 &&
                app.active === conn && app.removed == null && conn.connected && conn.openLinks })
    }
    val urlContext = LocalContext.current
    // A port chosen in Forward Port… goes to its page as a tapped loopback link does, through the link question above.
    val forwardPortContext by rememberUpdatedState(urlContext)
    val forwardPortFlow = remember(conn) {
        ForwardPortFlow(link = conn.urlOpenLink, remote = { app.activeRemote?.label?.ifEmpty { null } ?: "the remote" },
            question = { linkQuestion }, ask = { linkQuestion = it }, launch = { openTerminalLink(forwardPortContext, conn, it) })
    }
    DisposableEffect(app, conn, urlOpens, urlContext) {
        val taker: (HostConnection, UrlOpenRequest) -> Unit = { c, request ->
            val remote = app.activeRemote?.label?.ifEmpty { null } ?: "the remote"
            urlOpens.take(c.urlOpenLink, request, shown = c === conn, remote) { uri ->
                launchTerminalLink(urlContext, c, uri, privateLink = request.callback != null)
            }
        }
        app.urlOpenTaker = taker
        onDispose { if (app.urlOpenTaker === taker) app.urlOpenTaker = null }
    }
    // Another remote took the screen, or the workspace left it, under a request's question: the request is answered.
    DisposableEffect(urlOpens) { onDispose { urlOpens.left() } }
    LifecycleResumeEffect(urlOpens) { onPauseOrDispose { urlOpens.expireCallback() } }
    LaunchedEffect(callbackScreen, urlOpens) { if (!callbackScreen) urlOpens.expireCallback() }
    // The remote went away under a request's question: the server answered for it, and nothing can be forwarded.
    val urlLinked = conn.connected
    LaunchedEffect(urlLinked) { if (!urlLinked) urlOpens.linkLost(conn.urlOpenLink) }
    // Rex audio without Rex Blocks (#1276): while this workspace is on screen, this phone serves the remote's Rex
    // Microphone and Rex Speaker, each only with its own switch on (#1289). A program that plays or records is asked
    // about at the moment it asks, through the link question above and only while no dialog covers the workspace. A
    // yes ends when that program stops; a no holds for the session.
    val rexAudioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        rexAudio.auto.onRecordPermission(granted)
    }
    val rexAudioHandler = remember(rexAudio) { Handler(Looper.getMainLooper()) }
    // Whether there is anything to serve: a switch is on, or a stream is open, such as one started by hand on the Rex
    // Audio page. The timer rests and wakes by [rexAudioServing], the value last composed: read live, it could turn
    // false and true again between two frames, and the timer would rest with no change left to wake it.
    val rexAudioWanted by remember(app, rexAudio) {
        derivedStateOf { app.settings.offerSpeaker || app.settings.offerMicrophone || rexAudio.running }
    }
    val rexAudioServing by rememberUpdatedState(rexAudioWanted)
    val rexAudioTick = remember(rexAudio, rexAudioHandler) {
        object : Runnable {
            override fun run() {
                rexAudio.auto.sync(
                    makePanel = {
                        val id = conn.steady.session
                        if (id == null || !conn.connected) null
                        else RexPanel(conn, id, app.activeRemote?.label?.ifEmpty { null } ?: "Remote") {
                            workspaceLive && app.active === conn && app.removed == null
                        }.takeIf { it.usable() }
                    },
                    session = conn.steady.session,
                    shown = workspaceLive && app.active === conn && app.removed == null,
                    active = workspaceLive && app.active === conn && app.removed == null && app.resumedActivities > 0 &&
                        (conn.steady.controlApiRevision ?: 0L) >= AUDIO_API_REVISION,
                    canAsk = callbackScreen && !blocksOpen && forwardPort == null && files.question == null && files.download?.shown != true,
                    speakerOn = app.settings.offerSpeaker,
                    microphoneOn = app.settings.offerMicrophone,
                    question = linkQuestion,
                    ask = { linkQuestion = it },
                    remote = app.activeRemote?.label?.ifEmpty { null } ?: "the remote",
                    canRecord = rexAudioContext.canRecord(),
                    requestRecord = { rexAudioPermission.launch(android.Manifest.permission.RECORD_AUDIO) },
                    notice = { conn.error = it },
                )
                // The timer rests off screen: Velo leaving the screen ended the streams, and its return starts this
                // again. It rests with nothing to serve too, as with both switches off. A run is always waiting while a
                // stream is open, so the run that rests has read the end of the last stream in the step above.
                if (app.resumedActivities > 0 && rexAudioServing) rexAudioHandler.postDelayed(this, 150)
            }
        }
    }
    // The timer starts again whenever the activity resumes: the streams ended with ON_STOP, so without that start the
    // remote's devices would stay unserved until the workspace was left.
    fun startRexAudioTick() {
        rexAudioHandler.removeCallbacks(rexAudioTick)
        rexAudioHandler.post(rexAudioTick)
    }
    // A switch turned on, or a stream started by hand, wakes the resting timer. It is no key of the effect below: adding
    // that observer again replays ON_RESUME, which would swallow the notice that another client took a stream.
    LaunchedEffect(rexAudioTick, rexAudioWanted) { if (rexAudioWanted) startRexAudioTick() }
    DisposableEffect(rexAudioTick, rexAudioOwner, state.session) {
        val resume = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // A device another client held is asked for again, now that the person is back.
                rexAudio.auto.resumed()
                startRexAudioTick()
            }
        }
        rexAudioOwner.lifecycle.addObserver(resume)
        startRexAudioTick()
        onDispose {
            rexAudioOwner.lifecycle.removeObserver(resume)
            rexAudioHandler.removeCallbacks(rexAudioTick)
        }
    }
    // Whether the home screen app pins shortcuts (#545). The default home screen app changes only while Velo is in the
    // background, so it is asked again each time Velo comes back: the menus never offer what the new one refuses.
    var homeScreen by remember(fileContext) { mutableStateOf(HomeShortcuts.supported(fileContext)) }
    LifecycleResumeEffect(fileContext) {
        homeScreen = HomeShortcuts.supported(fileContext)
        onPauseOrDispose { }
    }
    DisposableEffect(fileContext) {
        val activity = fileContext as? android.app.Activity
        files.activity = activity
        onDispose { if (files.activity === activity) files.activity = null }
    }
    // The key bar's modifiers (Ctrl, Alt, Shift), armed for the next key or locked by a double tap (#654), as the core
    // keeps them. They are for keys of this remote: they are let go when another remote is drawn, and when this screen goes.
    val modifierRules = LocalModifierLockRules.current
    val uptimeMillis = LocalUptimeMillis.current
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    val modifiers = remember(conn, modifierRules, uptimeMillis, doubleTapMillis) { BarModifiers(modifierRules, uptimeMillis, doubleTapMillis) }
    val keyRules = LocalKeyLayoutRules.current
    DisposableEffect(input, conn) {
        onDispose {
            if (input.connection != null && input.connection !== conn) return@onDispose
            if (input.hasFocus()) input.hideTerminalKeyboard()
            input.disconnectInput()
            input.stickyMeta = 0
            input.onStickyConsumed = {}
        }
    }
    var adding by retain { mutableStateOf(false) }
    var removing by retain { mutableStateOf<Remote?>(null) }
    // The remote whose details are open ([RemoteDetailsPanel]).
    var remoteDetailsFor by retain { mutableStateOf<Remote?>(null) }
    // Opening the sidebar sweeps the tailnet for Rex servers (at most every few seconds).
    LaunchedEffect(sidebarShown) { if (sidebarShown) Tailnet.sweepSoon() }
    val config = LocalConfiguration.current
    val compact = isCompact(config.screenWidthDp.toFloat(), config.screenHeightDp.toFloat())
    // The margins really used around the row: the width left beside the sidebar depends on them.
    val sizes = VeloTheme.sizes
    val compactStyle = s.paneStyle == "compact"
    val (gap, outerY, outerX) = workspaceMargins(VeloTheme.uiSize, compactStyle, compact, density.density)
    // Where the open sidebar covers the panes: on a small window, and where it would leave them too narrow,
    // unless the user docked it beside them where there is room for both (the unfolded screen upright).
    val fit = sidebarFit(s.sidebarDocked, gap, outerX)
    val dockable = fit.dockable
    val covers = fit.place == SidebarPlace.Covers
    val panesHidden = covers && sidebarShown
    // The rail's side, as the core reads the Rail position setting: Left and Right are the screen's own edges.
    val railOnLeft = app.railRules.effectiveOnLeft(s.railPosition, s.railOnLeft)
    // What a screen reader hears after the user moved the rail (#338): set only in [onFlipRail], never on first
    // composition or a settings change made elsewhere, and read inside [RailMoveAnnouncement] so clearing it composes no workspace.
    var railMoved by remember(conn) { mutableStateOf<RailMoved?>(null) }
    val railMovedSeq = remember { LongArray(1) }
    LaunchedEffect(settingsOpen) { if (settingsOpen) railMoved = null }
    /**
     * Moves the rail to the other side, the one way it moves: it saves the settings the core's [RailRules.flip] gives
     * for the saved ones (Dynamic keeps Dynamic and changes its side, Left and Right become each other). The rail and
     * the panes swap places at once, with no slide; the pane area keeps its width, so no pane is resized.
     *
     * The palette's Move Rail command calls it, and so do the switch actions: the double tap on the rail and the long
     * press on its sidebar button (#300), and the shake (#301), each only while [RailRules.activeAction] says it is
     * the action now. It feels nothing itself: the caller does (`haptic(Feel.Confirm)` after a gesture, nothing
     * from the palette). A screen reader hears the new side, as the core gives it for the flipped settings (#338).
     */
    fun onFlipRail() {
        val flipped = app.railRules.flip(s.railPosition, s.railOnLeft)
        s.saveRailPosition(flipped.position)
        s.saveRailOnLeft(flipped.onLeft)
        railMoved = RailMoved(++railMovedSeq[0], app.railRules.effectiveOnLeft(flipped.position, flipped.onLeft))
    }
    // The switch action that moves the rail now, as the core reads the settings (null: none, a fixed position).
    // The touch ones get their callbacks only while they are this one (#300), and the shake is felt only then (#301).
    val railAction = app.railRules.activeAction(s.railPosition, s.railSwitchAction, app.shakeSensor)
    // Whether the sidebar that covers the panes holds notices ([Sidebar]'s notices), with the keyboard up or not (#195).
    // Read as whether some notice shows, so that a new upload or error text composes the notices and not the workspace (#335).
    val anyNotice by remember(conn) { derivedStateOf { conn.uploading != null || conn.error != null || conn.balanceNotice != null } }
    // What a screen reader has heard of the notices that move between the pane column and that sidebar (#195).
    val heard = remember(conn) { HeardNotices() }
    /** The palette's docking command and the sidebar's pin (sidebar-dock): [toggleSidebarDock]. */
    fun toggleDock() { sidebar = toggleSidebarDock(s.sidebarDocked, s::saveSidebarDocked) }
    /**
     * The one rule for the sidebar that covers the panes ([covers]): an action that changes
     * what the panes show runs, then the sidebar closes so its result is seen. Toggling the sidebar and opening a
     * dialog are not such actions; a dialog's confirming action may be.
     */
    fun showing(action: () -> Unit): () -> Unit = { action(); if (covers) sidebar = false }
    /**
     * Previous place ([forward] false) and Next place (#634), for the palette, the two chords and a Rex action's
     * request (#804): the history names the nearest entry on that side whose place the remotes still have, and moves to
     * it once it is shown; [goToPlace] shows it as the sidebar shows a remote's session and tab. At an end of the
     * history, or while an earlier navigation is on its way, nothing happens, and the caller hears it ([RemoteActions]).
     */
    fun stepPlace(forward: Boolean): Boolean {
        var stepped = false
        showing {
            // Read before the step's own intent is: a navigation given up, or a cancelled request's echo, may still move
            // the screen, so the place is asked for although it looks shown.
            val inFlight = places.visits.inFlight
            val target = places.visits.step(forward, placeBeing(app)) ?: return@showing
            places.visits.own { goToPlace(app, notification, target, inFlight) }
            stepped = true
        }()
        return stepped
    }

    val activeRemote = app.activeRemote
    // The active remote the user removed: its row and this empty workspace stay until they leave it.
    val removedActive = app.removed != null
    // SSH logins that wait for the user's answer, or for Reconnect after none came: they say so, not "canceled".
    val needsAnswer by app.sshQuestions.needsAnswer.collectAsState()
    val remoteName = activeRemote?.label?.ifEmpty { null } ?: "Remote"
    // A connected remote keeps no failure notice, whatever asks meanwhile.
    val waitsForAnswer = !removedActive && state.status != "connected" && conn.url in needsAnswer
    // Why the remote is down, and the one-line command that fixes it ("Copy command", convenience C).
    val notice = failureNotice(conn.failure, waitsForAnswer, remoteName)
    fun copyFix() { notice?.fix?.let { copyPlainText(fileContext, it) } }
    fun noticeText(error: String) = errorNotice(error, conn.failure, waitsForAnswer, remoteName)
    val connected = !removedActive && state.status == "connected"
    // One mark for the connection: the rail and the cover over paused panes both show it.
    val noNetwork = app.defaultNetwork.noNetwork
    val mark = connectionMark(state.status, removedActive, noNetwork)
    // While the connection is down, nothing typed reaches a pane ([paneInputPaused]).
    val paused = paneInputPaused(state.status)
    // Paused panes lie under InputPausedCover and draw no controls: each control is a command to
    // a core that is down. The cover is not drawn for a removed remote, because its empty pane
    // area already says what happened.
    val covered = paused && !removedActive
    /** Save a remote, with what its Advanced rows hold for an ssh login ([route], #886); when that changes the remote drawn here (the removed one saved again), the rule of [showing] applies. */
    fun addRemote(label: String, url: String, route: SshRouteDraft = SshRouteDraft(), pairing: Boolean = false): String? {
        val taken = if (pairing) app.pairRemote(label, url, route) else app.addRemote(label, url, route)
        if (app.active !== conn) showing {}()
        return taken
    }

    val closeOffers = app.closeOffers
    var closeNotice by retain { mutableStateOf<ClosedNotice<HostConnection>?>(null) }

    /**
     * Close [target] on [c] now. The server keeps what was closed for Undo Close, which [closeOffers] offers while
     * it can be asked for (#631); after Close Other Tabs or Panes only when it closed one tab or pane, since an undo
     * would bring back only the last of several ([closedNoticeText], #663). With Undo Close lasts at Off the core asks
     * for no hold, so no notice shows (#793). When that changes what the panes show
     * ([closeChangesThePanes]: the shown tab, the shown session, a pane) the rule of [showing] applies; closing
     * anything else edits the sidebar's list, which stays open.
     */
    fun close(c: HostConnection, target: CloseTarget) {
        val batch = target is CloseTarget.OtherTabs || target is CloseTarget.OtherPanes
        if ((batch || target is CloseTarget.Pane || target is CloseTarget.LastPane) && closeQuestion(c.state, target) == null) return
        // Named while the state still holds what closes; null for a close of several, which offers no undo.
        val noticeText = if (s.undoCloseLasts == UndoCloseLasts.Off) null else closedNoticeText(c.state, target)
        val seen = closeChangesThePanes(c.state, active = c === conn, target)
        val receipt = when (target) {
            is CloseTarget.Pane -> c.op("close", "block" to target.block)
            is CloseTarget.LastPane -> c.op("closeLastPane", "session" to target.session, "window" to target.tab, "block" to target.block)
            is CloseTarget.Tab -> c.op("closeWindow", "session" to target.session, "window" to target.tab)
            is CloseTarget.Session -> c.op("closeSession", "session" to target.session)
            is CloseTarget.OtherTabs -> c.op("closeOtherTabs", "session" to target.session, "window" to target.tab)
            is CloseTarget.OtherPanes -> c.op("closeOtherPanes", "session" to target.session, "window" to target.tab, "block" to target.block)
        }
        noticeText?.let { closeOffers.closed(c, receipt, it, SystemClock.elapsedRealtime()) }?.let { closeNotice = it }
        if (seen) showing {}()
    }

    // Read the owner and capability at dispatch, not at the last composition.
    fun activeCloseId() = if (app.active === conn && app.removed == null && conn.connected) conn.state.undoCloseId else 0L
    fun activeUndo() = closeOffers.offered(conn, activeCloseId())
    fun undoClose(offer: ClosedNotice<HostConnection>) {
        if (offer.conn === conn) closeOffers.undo(offer, activeCloseId()) { c, id -> c.op("undoClose", "request" to id) }
    }
    /** Hides a close's notice, by its close button or once the state stops offering the close; the offer itself stays (#845). */
    fun dismissCloseNotice(it: ClosedNotice<HostConnection>) {
        if (closeNotice === it) closeNotice = null
    }
    /**
     * Close [target] on [c] as Confirm before closing says ([closeAsks], #1333): at once, or once its question is
     * answered. Every control that closes a pane, a tab or a session comes through here, and a card lifted away in the
     * overview through [closeFlownTab]. What cannot be closed now ([closeQuestion]) is neither asked about nor sent.
     */
    fun closeOrAsk(c: HostConnection, target: CloseTarget) {
        if (closeQuestion(c.state, target) == null) return
        if (closeAsks(s.confirmClose, c.state, target, c.activityReadState)) confirm = Confirm(c, target) else close(c, target)
    }
    fun closePane(block: String) = closeOrAsk(conn, CloseTarget.Pane(block))
    fun closeFromPaneMenu(block: String) {
        val current = conn.state
        val session = current.session
        val tab = current.windows.firstOrNull { tabBlocks(it).singleOrNull() == block }
        // The only pane of a session's only tab may close the session ([tabCloseTarget], Session on last tab closed).
        if (session != null && tab != null) closeOrAsk(conn, tabCloseTarget(current, session, tab.id, s.lastTabClose).takeIf { it is CloseTarget.Session }
            ?: CloseTarget.LastPane(session, tab.id, block))
        else closePane(block)
    }
    /** Close Other Panes of [block]'s tab [tab] in the shown session ([closeOtherPanesQuestion]). */
    fun closeOtherPanes(tab: String, block: String) {
        conn.state.session?.let { closeOrAsk(conn, CloseTarget.OtherPanes(it, tab, block)) }
    }

    /**
     * Move a tab one place on in its session. The step is taken from the connection's state as it is
     * now, so a menu that was opened before the order changed cannot send a stale place.
     */
    fun moveTabOnePlace(c: HostConnection, session: String, tab: String, forward: Boolean) {
        tabStep(sessionTabOrder(c.state, session), tab, forward)?.let { c.moveTab(session, it) }
    }

    /** Close a tab, or its session when it is that session's last tab and Session on last tab closed says so ([tabCloseTarget]). */
    fun closeTab(c: HostConnection, row: TabRow) = closeOrAsk(c, tabCloseTarget(c.state, row.session, row.tab, s.lastTabClose))
    /**
     * A card of the overview was lifted away and is out of sight (#216): its tab closes as by every
     * other close control ([closeTab]), asked about where they ask ([closeAsks]). When nothing
     * closes, the card comes back.
     */
    fun closeFlownTab(id: String) {
        val session = conn.state.session
        val row = session?.let { tabOf(conn.state, it, id) }
        if (row == null || !conn.connected) return overview.flownAway(id, closed = false)
        val target = tabCloseTarget(conn.state, row.session, row.tab, s.lastTabClose)
        fun asks() = closeAsks(s.confirmClose, conn.state, target, conn.activityReadState)
        if (!asks()) {
            // Nobody is asked: the close goes once the card is out of sight.
            overview.closeLater(id, row.name) {
                // Asked again when it is sent: meanwhile a program may have started in the tab, or it became the last one.
                if (!conn.connected || tabOf(conn.state, row.session, id) == null ||
                    tabCloseTarget(conn.state, row.session, id, s.lastTabClose) != target || asks()) false
                else {
                    close(conn, target)
                    true
                }
            }
        } else {
            confirm = Confirm(conn, target) { closed -> overview.flownAway(id, closed, row.name) }
        }
    }
    /** Open the rename dialog of [target]: every control that renames it starts from the same text ([renameText]). */
    fun rename(c: HostConnection, target: RenameTarget) { renaming = Renaming(c, target, renameText(target, app.saved, c.state)) }
    /** Open the rename dialog of the pane [block] of the shown session (#665). */
    fun renamePane(block: String) { conn.state.session?.let { rename(conn, RenameTarget.OfPane(it, block)) } }

    /**
     * The overview's session strip (#236): the sessions of every remote it shows ([stripRemotes]). A
     * chip of another remote makes that remote the active one with that session, as the sidebar does,
     * and the overview stays open there ([Arrival]). Rename and Close act on the chip's own remote.
     */
    fun stripRemote(remote: StripRemote): Remote? = app.rows.firstOrNull { it.id == remote.id }
    val stripRemotesNow by rememberUpdatedState({
        stripRemotes(chosen = overview.chosen, remotes = app.rows.mapNotNull { r ->
            app.ownConnection(r)?.let { c ->
                val online = c.connected
                StripRemote(r.id, r.label.ifEmpty { "Remote" }, active = c === conn, connected = online, icon = r.icon,
                    chips = sessionChips(c.state) { row -> wantsAttention(c.activityReadState.activity(row, online)) },
                    instance = c.state.serverInstanceId)
            }
        })
    })
    val showElsewhereNow by rememberUpdatedState(showElsewhere@{ remote: StripRemote, chip: SessionChip ->
        val r = stripRemote(remote)
        val c = r?.let(app::connectionOf)
        if (r != null && c != null && c !== conn && c.connected && overview.isOpen) {
            val arrival = overview.leaveForRemote(chip.id)
            // A card that landed may ask before its tab closes (a program runs in it): that question is
            // this remote's, so the remote stays, and the chip can be tapped again once it is answered.
            if (confirm?.conn === conn) return@showElsewhere
            overviewCarry.next = arrival
            notification?.leave?.invoke()
            app.activate(r.url)
            // A remote that did not become the active one gets nothing handed on.
            if (app.active !== c) overviewCarry.next = null
            else if (c.state.session != chip.id) c.selectSession(chip.id)
        }
    })
    // A card of another remote (#508): that remote becomes the active one, as for a chip of its strip, and is told
    // to show the card's tab with its session, or to make a tab in that session for its New Tab card. With an
    // [Arrival] the overview is open there; without, the panes show the tab.
    elsewhereNow.run = elsewhere@{ slot, arrival ->
        val r = app.rows.firstOrNull { it.id == slot.remote }
        val c = r?.let(app::connectionOf)
        if (r == null || c == null || c === conn || !c.connected) return@elsewhere false
        // As for a chip: a question about a tab of this remote keeps the remote.
        if (confirm?.conn === conn) return@elsewhere false
        overviewCarry.next = arrival
        notification?.leave?.invoke()
        app.activate(r.url)
        if (app.active !== c) {
            overviewCarry.next = null
            return@elsewhere false
        }
        val tab = slot.tab
        if (tab != null) c.op("selectWindow", "session" to slot.session, "window" to tab)
        else c.op("newWindow", "session" to slot.session)
        true
    }
    val renameChipNow by rememberUpdatedState({ remote: StripRemote, chip: SessionChip ->
        stripRemote(remote)?.let(app::connectionOf)?.let { rename(it, RenameTarget.OfSession(chip.id)) }
    })
    val closeChipNow by rememberUpdatedState({ remote: StripRemote, chip: SessionChip ->
        stripRemote(remote)?.let(app::connectionOf)?.let { closeOrAsk(it, CloseTarget.Session(chip.id)) }
    })
    // Remembered, with the actions read through their current state as [paneHandles] are: the stage and the
    // strip see the same object whenever the workspace runs again, and can skip (#335).
    val strip = remember {
        StripSource(
            remotes = { stripRemotesNow() },
            showElsewhere = { remote, chip -> showElsewhereNow(remote, chip) },
            rename = { remote, chip -> renameChipNow(remote, chip) },
            close = { remote, chip -> closeChipNow(remote, chip) },
        )
    }

    val window = shownWindow(state)
    // The session shown is one whose tabs are known and empty (#520): the overview's row of every tab draws without a
    // window there, the session's New Tab card at the front and the other sessions' cards beside it (D5).
    val emptyRow = window == null && sessionWithoutTabs(state, state.session)
    // The sidebar that covers the panes removes their views, and that closes no pane: back from
    // under it they are shown as they were and take no terminal ([PaneCover]). Told while
    // composing, because the views ask as this composition removes them or makes them.
    if (panesHidden) conn.cover.begin() else conn.cover.draws(window?.let(::tabBlocks).orEmpty().toSet())
    // Another remote is drawn from now on: this one's panes were left, not covered, and selecting
    // it again shows them by the usual rules. A screen that covers the workspace (Settings)
    // leaves the remote active, and its cover stays.
    DisposableEffect(conn) { onDispose { if (app.active !== conn) conn.cover.forget() } }
    var alertTarget by retain(conn) { mutableStateOf<PaneAddress?>(null) }
    fun editAlerts(block: String) {
        val session = state.session ?: return
        // A pane's notifications follow what Rex's terminal reports of its programs (#1220).
        if (window != null && block in tabBlocks(window) && conn.state.shellBlock(block)) alertTarget = PaneAddress(session, window.id, block)
    }
    var menuFor by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    var copyModeFor by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    // The last pane move, kept until its notice is done; not keyed by the tab, because a move changes the active tab.
    var moveNotice by remember(conn, state.session) { mutableStateOf<MoveNotice?>(null) }
    // A pane move was sent while the tabs were [before]: from the overview or from the pane menu, it is told alike.
    fun noteMove(block: String, place: MovePlace, before: List<WindowInfo>) {
        val live = conn.state
        moveNotice = moveNoticeAfter(moveNotice, block, place, before) { it.row(live, live.session.orEmpty(), false).ownLabel }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // The geometry of a pane's move (`native/src/rex/PaneMove.zig`): read in composition, used in these actions.
    val paneMoveRules = LocalPaneMoveRules.current
    // The pane menu's Move Pane to New Tab: the move the overview's New Tab card sends, with the same notice and Undo.
    fun moveToNewTab(block: String) {
        val before = conn.state.windows
        conn.sendMove(block, MovePlace.NewTab, rtl = false, rules = paneMoveRules)
        noteMove(block, MovePlace.NewTab, before)
    }
    // Move Pane Left/Right/Up/Down: the swap the overview sends for a drop on a pane's middle, with the same notice and Undo.
    // Nothing is sent, and false comes back, when the pane has no neighbour on that side.
    // A move sent from here that has not shown in the state yet: the layout is still the old one, so no other move goes
    // out until it lands, fails to land within the wait, or the tab, the session or the connection changes.
    var pendingMove by remember(conn, state.session, window?.id) { mutableStateOf<PendingMove?>(null) }
    fun moveBusy(windows: List<WindowInfo>) = moveBusy(pendingMove, SystemClock.uptimeMillis(), windows)
    // The shown tab as the state has it now. The composition's [window] can be a frame behind a layout that just landed,
    // and a move computed from it, next to a busy check that read the new state, would swap the wrong panes.
    fun liveWindow(windows: List<WindowInfo>) = window?.id?.let { id -> windows.firstOrNull { it.id == id } }
    pendingMove?.let { sent ->
        LaunchedEffect(sent) {
            withTimeoutOrNull(LandWaitMillis) {
                snapshotFlow { moveLanded(sent.before, conn.state.windows, sent.block, sent.place) }.first { it }
            }
            if (pendingMove === sent) pendingMove = null
        }
    }
    fun movePaneToward(block: String, direction: PaneDirection): Boolean {
        val before = conn.state.windows
        if (moveBusy(before)) return false
        val shown = liveWindow(before) ?: return false
        val rect = paneToward(shown, block, direction, rtl, paneMoveRules) ?: return false
        val place = MovePlace.Swap(shown.id, rect.block, rect)
        conn.sendMove(block, place, rtl, paneMoveRules)
        noteMove(block, place, before)
        pendingMove = PendingMove(block, place, before, SystemClock.uptimeMillis())
        return true
    }
    var localView by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    val minimizedTerminals = if (window == null || window.minimizedBlocks.isEmpty()) emptyList() else {
        val terminals = state.sessions.firstOrNull { it.id == state.session }?.tabs?.firstOrNull { it.id == window.id }?.terminalBlocks.orEmpty()
        window.minimizedBlocks.filter { it in terminals }
    }
    val openLocalView = localView?.takeIf { connected && it in minimizedTerminals }
    LaunchedEffect(openLocalView) { if (openLocalView == null) localView = null }
    var pickingPane by retain(conn, state.session, window?.id) { mutableStateOf(false) }
    val visiblePanes = window?.let(::keyboardPaneBlocks).orEmpty()
    val focused = state.focused?.takeIf { it in visiblePanes } ?: visiblePanes.firstOrNull()
    var autoSplitTarget by remember(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    var autoSplitIme by remember(conn) { mutableStateOf<Boolean?>(null) }
    fun autoSplit(block: String) {
        autoSplitIme = null
        autoSplitTarget = block
    }
    val targetInsets = WindowInsets.imeAnimationTarget.unlessWholeWindow()
    val workspaceFocus = LocalWindowInfo.current
    /**
     * Where Split Auto puts a pane beside [block], from the size the pane settles in once [ready] takes the bottom inset
     * of the input method: a keyboard that opens or closes squeezes the panes on its way. The tab overview, which draws
     * cards in the panes' place, closes for it: the new pane is one of the tab's (#1343).
     */
    suspend fun splitRoom(block: String, ready: (ime: Int) -> Boolean): SplitRoom {
        if (overview.isOpen) overview.close()
        val size = withTimeoutOrNull(3000) {
            snapshotFlow { if (ready(imeInsets.getBottom(density))) conn.shownPaneSize(block) else null }.debounce(200).filterNotNull().first()
        } ?: return SplitRoom(null, "The pane is not visible yet. Try again.")
        val side = automaticSplit(size.width / density.density, size.height / density.density, gap.value)
        return SplitRoom(side, if (side == null) "This pane is too small to split automatically." else null)
    }
    // A compact sidebar removes the target surface. Wait for its real size after the
    // palette closes. Leaving this tab or losing the target cancels the pending action.
    LaunchedEffect(autoSplitTarget, panesHidden, palette, visiblePanes, connected) {
        val block = autoSplitTarget ?: return@LaunchedEffect
        if (!connected || block !in visiblePanes) {
            autoSplitTarget = null
            return@LaunchedEffect
        }
        if (panesHidden || palette) return@LaunchedEffect
        // The palette owns its IME. Its closing animation can briefly give a restored
        // portrait pane a landscape-shaped surface. Read the settled terminal layout.
        val room = splitRoom(block) { ime ->
            autoSplitIme == null || (workspaceFocus.isWindowFocused && (ime > 0) == autoSplitIme && ime == targetInsets.getBottom(density))
        }
        autoSplitTarget = null
        if (room.side != null) conn.op("split", "block" to block, "dir" to room.side.wireName) else conn.error = room.refusal
    }
    var searchFor by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    var pendingSearch by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    val paneSearch = rememberPaneSearchHost(conn)
    var copyModeSearching by retain(conn, copyModeFor) { mutableStateOf(false) }
    var restoreSearchKeyboard by retain { mutableStateOf(false) }
    fun openSearch(block: String) {
        restoreSearchKeyboard = keyboard && input.hasFocus()
        if (block == focused) searchFor = block
        else {
            notification?.leave?.invoke()
            conn.op("focus", "block" to block)
            pendingSearch = block
        }
    }
    LaunchedEffect(pendingSearch) {
        val target = pendingSearch ?: return@LaunchedEffect
        val focusedTarget = withTimeoutOrNull(3000) {
            snapshotFlow { conn.state.focused }.first { it == target }
        }
        if (focusedTarget != null) searchFor = target
        pendingSearch = null
    }
    // A focus update while the menu is open must not retarget its commands.
    var railMenuFor by retain(conn, state.session, window?.id) { mutableStateOf<String?>(null) }
    val tabPanes = window?.let(::tabBlocks).orEmpty()
    // A tap opens the pane's menu as the rail's `…` does, for that pane and without focusing it: the menu's
    // commands carry the block. The long press drags the pane across the overview (#217); Move Pane to Tab…, from
    // the menu or the handle's screen reader action, picks its place there without a drag ([startPaneMove]).
    // Remembered, with the actions read through their current state, so that the panes see the same object on
    // every recomposition and can skip.
    val openPaneMenuOf by rememberUpdatedState({ block: String -> railMenuFor = block })
    val movePaneOf by rememberUpdatedState({ block: String, root: Offset? -> overview.startPaneMove(conn.state.windows, conn.connected, block, root) })
    fun pickPlaceFor(block: String) = showing { movePaneOf(block, null) }()
    val paneHandles = remember {
        PaneHandles(onTap = { openPaneMenuOf(it) }, onLongPress = { block, root -> movePaneOf(block, root) }, onMoveToTab = { movePaneOf(it, null) })
    }
    val paneCount = tabPanes.size
    val backdrop = VeloTheme.colors.backdrop
    val radius = if (compactStyle) VeloTheme.radii.paneCompact else VeloTheme.radii.pane
    // Whether the overview shows, which its motion writes only when it comes or goes (#335, #347).
    val overviewVisible = overview.showing
    var fullScreenMenu by remember(conn, state.session, window?.id) { mutableStateOf(false) }
    var revealControls by remember(conn, state.session, window?.id) { mutableStateOf(false) }
    val selectingText = remember(conn, state.session, window?.id) { mutableStateMapOf<String, Unit>() }
    var controlsPulse by remember { mutableIntStateOf(0) }
    var controlsFocused by remember { mutableStateOf(false) }
    val exploringTouch = rememberTouchExploration()
    fun revealFullScreenControls() { revealControls = true; controlsPulse++ }
    // The tab controls hide a while after they were last shown, and not while their menu is open (#1250).
    LaunchedEffect(fullScreen, controlsPulse, controlsFocused, exploringTouch, fullScreenMenu) {
        if (fullScreen && !controlsFocused && !exploringTouch && !fullScreenMenu) {
            delay(FullScreenControlsDelayMs.toLong())
            revealControls = false
        }
    }
    val canEnterFullScreen = connected && window != null && !overview.wheel && !overview.pinching && overview.paneMove == null && overview.tabDrag == null
    fun imeTarget(block: String?): FullScreenImeTarget? {
        val live = conn.state
        return block?.takeIf { app.active === conn && conn.connected && live.session == state.session && live.window == window?.id && live.focused == state.focused }
            ?.let { FullScreenImeTarget(conn, live.session, live.window, it, conn.linkGeneration, conn.focusMoves) }
    }
    fun setFullScreen(enter: Boolean, keyboardWasShown: Boolean = keyboard && input.hasFocus()) {
        if (enter == fullScreen) return
        if (enter) {
            if (!canEnterFullScreen || !conn.connected || app.active !== conn) return
            if (!s.fullScreenKeyboard && input.acceptsFocusedInput && input.finishBarComposition()) return
            keyboardBeforeFullScreen = if (!s.fullScreenKeyboard && keyboardWasShown) imeTarget(input.target()) else null
            revealFullScreenControls()
        } else {
            if (covers && (overview.isOpen || overviewVisible)) sidebar = false
            revealControls = false
            controlsFocused = false
        }
        overview.keepPositionAfterFullScreen()
        fullScreenMenu = false
        fullScreen = enter
    }
    LaunchedEffect(fullScreen, mark.level) {
        if (fullScreen && mark.level == ConnectionLevel.Down) {
            keyboardBeforeFullScreen = null
            setFullScreen(false)
        }
    }

    fun haptic(feel: Feel = Feel.Key) { if (s.haptics) view.feel(feel) }
    // A key's group, asked of the core once per key: each tap tells it three times.
    val keyGroup = remember(keyRules) { HashMap<String, KeyCapGroup>().let { known -> { k: String -> known.getOrPut(k) { keyRules.group(k) } } } }
    // A key is felt and heard at the same moments: each sense takes the strokes (#384, #385), the feel first, so that
    // a key's sound never comes before its vibration starts. The sound comes from where the key stands on the bar.
    val keyPlaces = remember { KeyPlaces() }
    val keySounds = app.keySounds
    val keySound = remember(keySounds, keyPlaces) { { stroke: KeyStroke -> keySounds.stroke(stroke, keyPlaces.of(stroke.key)) } }
    // The key bar on a surface of its own (#809): the debugging flag wins while it is set, else the Keyboard
    // settings' switch, else the phone's own default — the LG Velvet on, every other device off. A lift is planned
    // by the bar that drew it: on the surface every key's lift frame is on time at the press's display time (#837
    // made a modifier's as light as the others'); in the window (covered, hosting failed, or the setting off) the
    // measured late frame stands for every key. The slot says which bar draws, right below, at each composition.
    val surfaceBarFlag = rememberSurfaceKeyBarFlag()
    val surfaceBarNow = { surfaceKeyBarOn(surfaceBarFlag.value, s.keyBarSurface, Build.DEVICE) }
    val surfaceDrewBar = remember { mutableStateOf(false) }
    val keyStrokes = rememberKeyStrokes(rememberKeyFeel(s.haptics, s.keyFeelPreset), keySound,
        barSurface = { k -> surfaceLiftOnTime(k, surfaceDrewBar.value) })

    app.composing?.let { open ->
        val target = open.target
        key(open) {
            val activity = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(open) {
                // An activity made again finds the draft open: what is launched waits behind it there too.
                launches.draftOpened()
                onDispose {
                    launches.draftClosed()
                    // The workspace went and the activity stays: the draft goes with it. When the activity goes, the
                    // next one shows it (#1312).
                    if (activity.currentState != Lifecycle.State.DESTROYED) app.closeComposer(open)
                }
            }
            ComposerDialog(target, notificationPending = launches.pending != null, isCurrent = {
                notification?.canUsePane() != false && app.active === target.conn && app.removed == null &&
                    target.conn.state.showsComposerPane(target.session, target.block)
            }, onClose = { app.closeComposer(open) }, draft = open.draft, reads = open.reads)
        }
    }
    app.shellUploading?.let { open ->
        val target = open.target
        key(open) {
            // As for an open draft, above.
            val activity = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(open) {
                launches.draftOpened()
                onDispose {
                    launches.draftClosed()
                    if (activity.currentState != Lifecycle.State.DESTROYED) app.closeShellUpload(open)
                }
            }
            ShellUploadDialog(target, waiting = launches.pending?.let { launches.pendingKind.said }, isCurrent = {
                notification?.canUsePane() != false && app.active === target.conn && app.removed == null &&
                    target.conn.state.showsComposerPane(target.session, target.block)
            }, onClose = { app.closeShellUpload(open) }, queue = open.queue)
        }
    }

    if (notification?.showWorkspaceNotice == true) {
        SideEffect {
            input.disconnectInput()
            // The pane the paste was typed into is left: its question ends unsent and does not come back.
            if (keyboardPaste != null) {
                keyboardPaste = null
                input.pasteAnswered()
            }
        }
        PaneNotificationNotice(notification)
        return
    }

    alertTarget?.let { target ->
        if (activeRemote != null) PaneNotificationSettings(app, activeRemote, target) { alertTarget = null }
    }

    // A tab that stays on screen during a reconnect is still the same manual unread visit.
    val viewingTerminals = !overview.isOpen && !overviewVisible && !overview.pinching && !overview.awaitingPage
    val terminalPanes = if (connected && viewingTerminals) visiblePanes else emptyList()
    val keyboardPanes = if (panesHidden) emptyList() else terminalPanes
    val owner = remember(conn) { Any() }
    val session = state.session
    // A menu takes window focus, but dismissing it isn't a new visit. Only the automatic
    // report receipts below depend on that focus or on changes to the report snapshots.
    if (viewingTerminals && !panesHidden && app.composing == null && !settingsOpen && session != null && window != null) {
        ManualUnreadVisits(conn.activityReadState.manual, session, window.id, visiblePanes)
    }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val paneReports = if (session == null || window == null || !windowFocused || app.composing != null || settingsOpen) emptyMap() else keyboardPanes.associate { block ->
        PaneAddress(session, window.id, block) to state.blocks[block]
    }
    LifecycleResumeEffect(conn, paneReports) {
        conn.visibleActivityPanes = conn.activityReadState.show(owner, paneReports)
        onPauseOrDispose { conn.visibleActivityPanes = conn.activityReadState.hide(owner) }
    }
    // What is on screen is read: its notifications leave the shade and the icon's badge. Keyed
    // by the panes alone: their reports change with every title the terminal sets.
    LifecycleResumeEffect(activeRemote, paneReports.keys) {
        activeRemote?.let { app.clearSeenNotifications(it, paneReports.keys) }
        onPauseOrDispose { }
    }
    val activeSearch = searchFor?.takeIf { it == focused && it in keyboardPanes }
    if (searchFor != null && activeSearch == null) LaunchedEffect(searchFor) { searchFor = null }
    copyModeFor?.let { block ->
        if (block in keyboardPanes && !settingsOpen) key(conn, block) {
            PaneCopyMode(
                conn, block, paneLabel(tabPanes, block) ?: "Pane",
                searching = copyModeSearching,
                onSearchingChange = { copyModeSearching = it },
            ) { copyModeFor = null }
        } else LaunchedEffect(block) { copyModeFor = null }
    }
    val copySearchBlock = copyModeFor?.takeIf { copyModeSearching && it in keyboardPanes && !settingsOpen }
    val searchedBlock = activeSearch ?: copySearchBlock
    val requestedMenu = menuFor
    val openPaneMenu = requestedMenu?.takeIf { it in keyboardPanes }
    val railTarget = railMenuFor?.takeIf { it in visiblePanes }
    if (railMenuFor != null && railTarget == null) {
        LaunchedEffect(railMenuFor) { railMenuFor = null }
    }
    if (requestedMenu != null && openPaneMenu == null) {
        LaunchedEffect(requestedMenu) { if (menuFor == requestedMenu) menuFor = null }
    }
    // An overlay of the workspace is open: the palette, a dialog, a menu of a pane (its own or
    // the rail's) or the pane picker. Each is a window of its own over the panes, which takes the
    // keys and the soft keyboard. A pane being moved across the overview holds them back as well.
    val overlayOpen = openLocalView != null || pendingSearch != null || activeSearch != null || pickingPane || openPaneMenu != null || railTarget != null || palette || alertTarget != null ||
        copyModeFor != null || blocks != null ||
        confirm != null || app.composing != null || renaming != null || transferring != null || adding || removing != null || keyboardPaste != null ||
        resetting != null ||
        linkQuestion != null || forwardPort != null || files.download?.shown == true || files.question != null || overview.paneMove != null
    val canAcceptInput = keyboardPanes.isNotEmpty() && !overlayOpen
    // Also without a pane, while what is typed is held for the first one of a session the person asked for (#1362), but
    // not behind the overview, which shows nothing of it (#1372). Read again at each key, by the input's target below.
    val takesTyping = canAcceptInput || !overlayOpen && viewingTerminals && !panesHidden && terminalPanes.isEmpty() && conn.heldPane() != null
    // Whether a finger is down anywhere in the workspace's window: every pointer of the workspace passes the
    // root's view, so pressedNow follows them all (#384). It also sees the system bars, the cut-out and the
    // outer margin, where a thumb rests as a hand holds the phone. Nothing in composition reads pressedNow,
    // so keeping it costs no recomposition.
    var pressedNow by remember { mutableStateOf(false) }
    // The shake that moves the rail (#301). The core feels it on a sensor thread of its own while the core's rules say it
    // is the switch action now, the workspace is resumed and the settings are closed (a notification's screen leaves this
    // composition above). The sensor stays on under everything else, so the core's quiet after a shake goes on and no
    // binder call is made as an overlay opens or closes. Each shake moves the rail once, unless something holds the
    // workspace then: an overlay of it, a window over it that took the focus (an app dialog, a popup, the pulled-down
    // notification shade; the soft keyboard takes none), a finger on the window wheel or pinching the overview, or any
    // finger down on the workspace's window, its edges too (a thumb on a pane as the hand shakes the phone: [pressedNow];
    // a finger on the soft keyboard is in the keyboard's window, which this one cannot see). That shake is
    // dropped, with no feel, and not kept for later: the rail would move under the finger, or long after.
    val feelShakes = !fullScreen && !settingsOpen && railAction == RailSwitchAction.Shake
    val windowInfo = LocalWindowInfo.current
    val onShake by rememberUpdatedState {
        val held = overlayOpen || !windowInfo.isWindowFocused || overview.wheel || overview.pinching || pressedNow
        if (!held) {
            onFlipRail()
            haptic(Feel.Confirm)
        }
    }
    LifecycleResumeEffect(feelShakes, app.railShake, view) {
        val stopShakes = if (feelShakes) feelRailShakes(view, app.railShake) { onShake() } else null
        onPauseOrDispose { stopShakes?.invoke() }
    }
    SideEffect {
        // Bind input only once the workspace that displays this connection is committed.
        input.connection = conn
        input.terminalKeyboardAllowed = terminalKeyboardAllowed
        if (!terminalKeyboardAllowed && modifiers.latched.isNotEmpty()) {
            modifiers.only(emptySet())
            input.stickyMeta = 0
        }
        input.target = {
            // The state now, not the one drawn: a new tab is in it a frame or more before the workspace has drawn it, and
            // a key that comes between the two is for that tab, as it is once drawn (#1351).
            val live = conn.state
            val pane = (keyedPane(live) ?: conn.heldPane())?.takeIf {
                (!fullScreen || !overview.isOpen && !overview.showing && !overview.pinching) &&
                    !overview.awaitingPage && notification?.canUsePane() != false && app.active === conn
            }
            // No key goes to a pane the sidebar covers, nor to one whose connection is down, nor to one that takes no
            // input (a plugin the server says cannot run now, #1220). The status is read when a key comes, so the keys
            // reach the pane again as soon as it is connected, without another tap.
            inputTarget(panesHidden, paneInputPaused(live.status), pane?.takeIf { live.takesInput(it) })
        }
        // Panes on screen whose connection is down: a hardware key then goes nowhere
        // (`hardwareKeyRoute`). [shownFirstPane] reads the tab drawn here ([shownWindow]).
        input.panesPaused = {
            val live = conn.state
            panesPaused(panesHidden, paneInputPaused(live.status), shownFirstPane(live))
        }
        // Each key sent lets the armed modifiers go; the locked ones stay for the keys after it, and the next tap is a
        // first tap again (#654).
        input.onStickyConsumed = {
            modifiers.used()
            input.stickyMeta = stickyMeta(modifiers.latched)
        }
        input.workspaceAcceptsInput = takesTyping
        input.refreshEditorTarget()
        input.onPaneMenuShortcut = if (canAcceptInput) ({ pickingPane = true }) else null
        // The palette also has commands for a workspace without panes or a connection, so it needs neither.
        input.onPaletteShortcut = if (!overlayOpen) ({ openPalette() }) else null
        // Ctrl+Shift+comma and Ctrl+Shift+period go to the previous and the next place visited (#634), as the palette's
        // commands do. Offered only while that way is open now, as the move chord is only while the move is possible.
        input.onPreviousPlaceShortcut = if (!overlayOpen && canGoBack) ({ stepPlace(forward = false) }) else null
        input.onNextPlaceShortcut = if (!overlayOpen && canGoForward) ({ stepPlace(forward = true) }) else null
        // Ctrl+Alt+Shift+arrow swaps the focused pane with its neighbour. Without one, or with the connection down,
        // no action is offered, and the key follows its usual route. While the previous move is not on screen yet the
        // chord is taken and does nothing ([moveBusy]).
        input.onMovePaneShortcut = { direction ->
            val live = conn.state.windows
            if (movePaneChord(canAcceptInput, overlayOpen, conn.connected, liveWindow(live), focused, direction, rtl, moveBusy(live), paneMoveRules)) {
                { focused?.let { movePaneToward(it, direction) } }
            } else null
        }
        // Ctrl+Shift+Z asks for what was closed last back (#631). Only while an undo can be asked for: else the key is
        // not claimed, and Z follows its usual route.
        input.onUndoCloseShortcut = {
            val offer = activeUndo()
            if (undoCloseChord(overlayOpen || settingsOpen || panesHidden, conn.connected, offer != null) && offer != null)
                offer to { undoClose(offer) } else null
        }
        input.onPasteQuestion = { keyboardPaste = it }
        // A key a tap gesture sends is felt as a key bar key is (#309).
        input.onTapKey = { haptic() }
        // Tap gestures follow the setting at each tap. A screen reader that explores by touch
        // takes the taps: no gesture makes a key then.
        input.taps.keys = {
            val exploring = input.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                ?.isTouchExplorationEnabled == true
            if (s.tapGestures && !exploring) s.doubleTapKey to s.tripleTapKey else null
        }
    }
    if (openLocalView != null && window != null) MinimizedTerminalView(
        conn, openLocalView, zoomPaneName(conn.state, window, openLocalView), onClose = { localView = null },
        onRestore = {
            localView = null
            conn.state.session?.let { conn.showMinimized(it, window.id, openLocalView) }
        },
    )
    if (pickingPane) {
        KeyboardPanePicker(keyboardPanes, tabPanes, focused, conn.state.blocks, minimized = minimizedTerminals, onDismiss = { pickingPane = false }) { block ->
            pickingPane = false
            if (block in minimizedTerminals) localView = block else menuFor = block
        }
    }

    // BACK dismisses what is open; with nothing open it backgrounds the app (the default
    // would finish the activity and drop the connection).
    val activity = LocalContext.current as? android.app.Activity
    val imeRestore = remember(activity) { activity?.window?.let(::TerminalImeRestoreGuard) }
    DisposableEffect(imeRestore) { onDispose { imeRestore?.release() } }
    // Keep this across target changes: losing the searched pane removes the find field
    // just like Close, and the newly shown terminal needs its own input connection.
    var searchHadFocus by remember { mutableStateOf(false) }
    fun closeSearch() { searchFor = null }
    SideEffect {
        paneSearch.targetBlock = searchedBlock
        paneSearch.onClose = {
            if (copyModeSearching) copyModeSearching = false else closeSearch()
        }
    }
    LaunchedEffect(activeSearch, canAcceptInput) {
        if (activeSearch != null) searchHadFocus = true
        else if (searchHadFocus && canAcceptInput) {
            if (restoreSearchKeyboard && terminalKeyboardAllowed) input.showTerminalKeyboard()
            else {
                input.requestFocus()
                input.hideTerminalKeyboard()
            }
            searchHadFocus = false
        }
    }
    androidx.activity.compose.BackHandler {
        when {
            activeSearch != null -> closeSearch()
            copyModeSearching -> copyModeSearching = false
            palette -> palette = false
            adding -> adding = false
            removing != null -> removing = null
            renaming != null -> renaming = null
            transferring != null -> transferring = null
            confirm != null -> confirm = null
            resetting != null -> resetting = null
            fullScreenMenu -> fullScreenMenu = false
            // A sidebar that covers the panes goes before what is open behind it.
            panesHidden -> sidebar = false
            overview.isOpen -> overview.close()
            sidebarShown -> sidebar = false
            keyboard -> input.hideTerminalKeyboard()
            fullScreen && !overview.showing -> setFullScreen(false)
            fullScreen -> Unit
            else -> activity?.moveTaskToBack(true)
        }
    }

    // A focused pane that takes no input (#1220) has no keyboard to open.
    val focusedTakesInput = focused != null && state.takesInput(focused)
    val canType = keyboardPanes.isNotEmpty() && focusedTakesInput
    val canAutoOpen = canAcceptInput && !sidebarShown && focusedTakesInput
    var initialKeyboardHandled by remember(conn) { mutableStateOf(false) }
    LaunchedEffect(canAutoOpen) {
        if (canAutoOpen && !initialKeyboardHandled) {
            initialKeyboardHandled = true
            if (s.keepKeyboard && terminalKeyboardAllowed) input.showTerminalKeyboard()
        }
    }
    var paletteImeRequest by remember(conn, state.session, window?.id, focused, terminalKeyboardAllowed) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(paletteImeRequest, windowFocused, canAcceptInput, terminalKeyboardAllowed) {
        val show = paletteImeRequest ?: return@LaunchedEffect
        if (!windowFocused || !canAcceptInput) return@LaunchedEffect
        // The palette or tab controls release their window before the terminal takes the keyboard again.
        withFrameNanos { }
        if (show && terminalKeyboardAllowed) input.showTerminalKeyboard() else input.hideTerminalKeyboard()
        paletteImeRequest = null
    }
    /**
     * A character to type into a pane from its menu (#1388): it opens a text field in the pane's block, and what is
     * typed next goes to the focused pane, so the pane has the focus first and the keyboard comes up after. Going
     * elsewhere meanwhile ([HostConnection.navigations], the third) drops it.
     */
    var typingInto by remember(conn, state.session, window?.id) { mutableStateOf<Triple<String, String, Long>?>(null) }
    fun typeInto(block: String, text: String) {
        if (block != focused) {
            notification?.leave?.invoke()
            conn.op("focus", "block" to block)
        }
        typingInto = Triple(block, text, conn.navigations)
    }
    LaunchedEffect(typingInto, focused) {
        val (block, text, navigations) = typingInto ?: return@LaunchedEffect
        if (conn.navigations == navigations) {
            if (block != focused) delay(3000) // A focus that comes starts this again; one that does not leaves the text untyped.
            else if (conn.sendText(block, text)) paletteImeRequest = true
        }
        typingInto = null
    }
    val currentImeTarget = if (keyboardBeforeFullScreen == null) null else imeTarget(focused)
    LaunchedEffect(keyboardBeforeFullScreen, currentImeTarget, fullScreen, canAcceptInput, settingsOpen, windowFocused) {
        val before = keyboardBeforeFullScreen ?: return@LaunchedEffect
        if (before != currentImeTarget) keyboardBeforeFullScreen = null
        else if (!fullScreen && canAcceptInput && !settingsOpen && windowFocused) {
            withFrameNanos { }
            if (!fullScreen && before == imeTarget(input.target())) input.showTerminalKeyboard()
            keyboardBeforeFullScreen = null
        }
    }
    LaunchedEffect(terminalKeyboardAllowed, windowFocused, keyboard, overlayOpen, settingsOpen) {
        if (!terminalKeyboardAllowed && windowFocused && !overlayOpen && !settingsOpen && input.hasFocus())
            input.hideTerminalKeyboard()
    }
    val fullScreenGesture: ((Boolean) -> Unit)? = if (s.fourFingerFullScreen && (fullScreen || canEnterFullScreen) &&
        !panesHidden && !settingsOpen && !overlayOpen && !fullScreenMenu && windowFocused && !exploringTouch && selectingText.isEmpty()) ({ enter ->
        setFullScreen(enter)
        if (fullScreen == enter) haptic(Feel.Confirm)
    }) else null
    val fullScreenTap: (() -> Unit)? = if (fullScreen && viewingTerminals && !overlayOpen && !fullScreenMenu && !settingsOpen && windowFocused) ::revealFullScreenControls else null
    // Another tab, or the tab again after Tab Overview, shows the tab controls for a while too (#1250).
    LaunchedEffect(window?.id, viewingTerminals) { if (fullScreen && viewingTerminals) revealFullScreenControls() }
    fun toggleKeyboard() {
        if (keyboard) input.hideTerminalKeyboard() else if (canType && terminalKeyboardAllowed) input.showTerminalKeyboard()
    }
    // What Rex users ask of this phone other than a link (#803, #804), while this workspace is on screen: a session of any
    // remote is shown as a tap on it in the sidebar does, the keyboard of this remote's terminal opens and closes, a tab is
    // marked or muted as the tab menu's items do, the places history steps as the palette's commands do, the pane on screen
    // scrolls, a tab is started with a saved shell, and a saved host is disconnected. What the workspace shows now is read
    // when a request comes, not when this was drawn.
    val takeAction by rememberUpdatedState<(HostConnection, ActionRequest) -> Unit> { c, request ->
        RemoteActions(app, notification, keyboard = { show -> if (show) input.showTerminalKeyboard() else input.hideTerminalKeyboard() },
            sessionShown = { if (covers) sidebar = false },
            stepPlace = { forward -> stepPlace(forward) },
            // Whether a pane of this remote is there to scroll, not whether the jump moved it (#804): a pane already at the
            // end the request asks for stays where it is, and is answered performed as the keyboard's is (#833).
            scroll = { top -> focused?.also { c.jump(it, if (top) PaneJump.Top else PaneJump.Bottom) } != null },
        ).take(c, request, shown = c === conn, terminal = {
            canAcceptInput && windowFocused && (terminalKeyboardAllowed || request.action != ActionRequest.SHOW_KEYBOARD)
        })
    }
    DisposableEffect(app, conn) {
        val taker: (HostConnection, ActionRequest) -> Unit = { c, request -> takeAction(c, request) }
        app.actionTaker = taker
        onDispose { if (app.actionTaker === taker) app.actionTaker = null }
    }

    // Edge to edge: keep panes, key bar and rail clear of the soft keyboard and system bars.
    WorkspaceRow(railOnLeft, if (fullScreen) 0.dp else gap,
        Modifier.testTag("screen-workspace").fillMaxSize()
            // The Initial pass sees every event before a child consumes it. Outside the insets and the outer margin,
            // pressedNow says whether any finger is down now on the whole window, the system bars and the margin too.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) pressedNow = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                }
            }
            .background(backdrop.surface).windowInsetsPadding(WindowInsets.screenSafeDrawing)
            .padding(horizontal = outerX, vertical = outerY),
        content = {
        // A new tab needs a session to live in; without one, make the session.
        // From the overview left open on an empty session (#247), the overview goes: the new tab is what to see.
        val newTab = {
            if (overview.isOpen) overview.close()
            conn.op(if (state.session == null) "newSession" else "newWindow")
        }
        // Where the sidebar covers the panes, the two take turns: the sidebar fills the width.
        if (sidebarShown) {
            // Selecting a row, or making a session on it, makes it the active row first.
            fun on(remote: Remote, f: (HostConnection) -> Unit) {
                if (remote != activeRemote) notification?.leave?.invoke()
                app.activate(remote.url)
                app.connectionOf(remote)?.let(f)
            }
            val hosts = app.rows.map { remote ->
                app.ownConnection(remote)?.let {
                    SidebarHost(remote, it, active = remote == activeRemote, removed = remote == app.removed, needsAnswer = remote.url in needsAnswer, noNetwork = noNetwork)
                // An extra address of a server another row connects (#855) lists nothing of its own, and says so.
                } ?: app.sameServerAs(remote)?.let { other -> SidebarHost(remote, app.ownConnection(other), active = false) }
                    ?: SidebarHost(remote, active = remote == activeRemote)
            }
            val device = deviceRow(Tailnet.state, Tailnet.paused, s.tailnetName, s.deviceIcon)
            Sidebar(device, hosts, sidebarSlot(fit.place), SidebarActions(
                toggleSidebar = { sidebar = false },
                openSettings = { onSettings(null) },
                // The update button goes straight to the Updates page (the gear opens Settings at its start).
                openUpdates = { onSettings(RexLink.Settings(listOf("software-update"))) },
                openPalette = ::openPalette,
                openDevice = onTailscale,
                selectRemote = { remote -> showing { on(remote) {} }() },
                newSession = { remote -> showing { on(remote) { it.op("newSession") } }() },
                renameRemote = { rename(conn, RenameTarget.OfRemote(it.id)) },
                removeRemote = { removing = it },
                remoteDetails = { remoteDetailsFor = it },
                addRemote = { adding = true },
                found = notYetRows(Tailnet.discovered, app.saved),
                // One tap saves it on the phone and connects; its row appears above.
                addFound = { addRemote(it.name, it.url) },
                selectSession = { remote, session -> showing { on(remote) { if (it.state.session != session) notification?.leave?.invoke(); it.selectSession(session) } }() },
                // The core shows the new tab (it selects the tab's session when another was shown), so this is a row action like New Session.
                newTab = { remote, session -> showing { on(remote) { it.op("newWindow", "session" to session) } }() },
                // The same session's New Tab, running a shell or command saved for the remote (#672).
                tabStarts = { remote -> app.store.tabStarts(remote.id) },
                newTabWith = { remote, session, start -> showing { on(remote) { it.op("newWindow", *newTabWithArgs(session, start)) } }() },
                renameSession = { remote, group -> app.connectionOf(remote)?.let { rename(it, RenameTarget.OfSession(group.id)) } },
                closeSession = { remote, group -> app.connectionOf(remote)?.let { closeOrAsk(it, CloseTarget.Session(group.id)) } },
                // The row's remote becomes the active one; while it is down its tab cannot be selected,
                // so nothing is asked and the sidebar that covers the panes stays: nothing changed under it.
                selectTab = { remote, row ->
                    on(remote) {
                        if (it.connected) showing {
                            if (it.state.session != row.session || it.state.window != row.tab) notification?.leave?.invoke()
                            it.op("selectWindow", "session" to row.session, "window" to row.tab)
                        }()
                    }
                },
                enterFullScreen = if (canEnterFullScreen) ({ remote, row ->
                    val live = conn.state
                    if (remote == app.activeRemote && live.session == row.session && live.window == row.tab) setFullScreen(true)
                }) else null,
                selectActivity = { remote, row, drawn ->
                    on(remote) {
                        if (it.connected) showing {
                            if (activityOpener.open(it, row.session, row.tab, drawn)) notification?.leave?.invoke()
                        }()
                    }
                },
                renameTab = { remote, row -> app.connectionOf(remote)?.let { rename(it, RenameTarget.OfTab(row.session, row.tab)) } },
                moveTab = { remote, row, forward -> app.connectionOf(remote)?.let { moveTabOnePlace(it, row.session, row.tab, forward) } },
                transferTab = { remote, row -> app.connectionOf(remote)?.let { transferring = TabTransfer(remote, it, row) } },
                closeTab = { remote, row -> app.connectionOf(remote)?.let { closeTab(it, row) } },
                closeOtherTabs = { remote, row -> app.connectionOf(remote)?.let { closeOrAsk(it, CloseTarget.OtherTabs(row.session, row.tab)) } },
                toggleDock = ::toggleDock,
                changeRemoteIcon = { remote, icon -> app.setRemoteIcon(remote.id, icon) },
                disconnectRemote = { remote -> app.disconnectRemote(remote.id) },
                connectRemote = { remote -> app.connectRemote(remote.id) },
                // Any session of the remote, selected or not: the server's order changes for every client (#316).
                moveSession = { remote, move -> app.connectionOf(remote)?.moveSession(move) },
                moveRemote = { remote, move -> app.moveRemote(remote.id, move.before) },
                // The launcher's own dialog pins it, or not (#545); the shortcut names the target by ids alone.
                homeScreen = homeScreen,
                addToHomeScreen = { remote, session, row -> pinHomeShortcut(fileContext, app, remote, session, row) },
                addNewTabToHomeScreen = { remote, session -> pinNewTabShortcut(fileContext, app, remote, session) },
            ), settingsBadge = updateDot(), updateAvailable = updateVersion(), docked = dockSwitch(dockable, s.sidebarDocked),
                // Without the panes there is no pane area to hold the notices: the sidebar that covers them does, under
                // its Filter field, so that they lie over neither the field nor the rail (#165). With the keyboard
                // up too: they stay where they are, so the keyboard neither covers the Filter field with them nor makes
                // a screen reader read them again (#195). A sidebar too short for its head beside them folds the head into
                // its list (#209), so they stay off the Filter field and the toolbar's buttons. A close made from it shows its
                // Undo Close there at once (#662).
                notices = if (panesHidden && (anyNotice || closeNotice != null)) {
                    {
                        UndoCloseNotice(closeOffers, closeNotice, heard, onDismiss = ::dismissCloseNotice, holdSecs = s.undoCloseLasts.secs)
                        BalanceNotice(conn, heard, waits = true)
                        UploadToast(conn, heard, waits = true)
                        ErrorNotice(conn, text = ::noticeText, heard = heard, waits = true, onShowAll = { wholeError = it })
                    }
                } else null,
                // The folds are the app's: they outlive the sidebar's closing, and a restart (#668).
                state = retain(s) { SidebarState(s.sidebarFolds) }, made = app.madeSession)
            if (!covers) Spacer(Modifier.width(gap))
        }
        if (!panesHidden) Box(paneColumnSlot()) {
            // The pane area's box in the column, which places the notices ([PaneNotices]). Read only to place them.
            val paneBox = remember { mutableStateOf<Rect?>(null) }
            // And the key bar's, which two or more notices over a short pane area stay above (#169).
            val keyBarBox = remember { mutableStateOf<Rect?>(null) }
            val keyBarShown = terminalKeyboardAllowed && (keyboard || s.keyBar.isNotEmpty() && focused != null)
            if (!keyBarShown) SideEffect { surfaceDrewBar.value = false }
            // With the keyboard up on a short window the caption gives way to the panes, and the key bar stays (#232):
            // [captionGivesWay], from the pane area's height and the room the caption took with its gap. A shown
            // input method that takes no room (a hardware keyboard's) squeezes nothing: read where the panes are placed.
            val squeezed = keyboard && !fold.tabletop
            val squeezedNow by rememberUpdatedState(squeezed)
            var captionGaveWay by remember { mutableStateOf(false) }
            val captionRoom = remember(fullScreen) { mutableIntStateOf(0) }
            // On a half-folded screen the panes keep the upper half however the caption goes, and the caption and the
            // key bar share what the keyboard leaves under them. Where that is too little for both, the caption gives
            // way there too, so that the key bar stays whole (#261): [captionGivesWayUnderHinge], from what is left over.
            // Hiding it gives the panes nothing: their height is the hinge's.
            val hingeSqueezed = keyboard && fold.tabletop && fold.hingeTopPx > 0
            val hingeSqueezedNow by rememberUpdatedState(hingeSqueezed)
            var captionGaveWayUnderHinge by remember { mutableStateOf(false) }
            // Which machine the keys go to, then the tab (pane-caption), a gap under the panes.
            val hostLabel = activeRemote?.label?.ifEmpty { null } ?: hostName(state)
            val hostLabelNow by rememberUpdatedState(hostLabel)
            // While the caption gives way, the pane that takes the keys says what it said (#260): the tab and its program.
            // Read by that pane's view alone, so a new title composes neither the workspace nor the panes.
            val captionSaid = remember(conn) {
                derivedStateOf {
                    if (squeezedNow && captionGaveWay || hingeSqueezedNow && captionGaveWayUnderHinge)
                        conn.state.let { s -> captionWords(shownWindow(s), s, conn.activityReadState, conn.connected, hostLabelNow) }
                    else null
                }
            }
            val captionSaidNow = remember(captionSaid) { { captionSaid.value } }
            // The minimized floating windows, at the chosen corner. Not in the overview, which has no panes to bring one back to.
            // Only whether capsules show is read from the steady state here; [ShownMinimizedPanes] reads titles and reports.
            val hasMinimized = hasShownCapsules(window, overviewVisible, overview.paneMove != null)
            val corner = shownCorner(s.capsuleCorner)
            Column(Modifier.fillMaxSize()) {
                // The leave for the phone's local network (#716), asked for from the empty pane area of a remote that waits for it.
                val localNetworkAsk = rememberLocalNetworkAsk(app)
                val paneMod = if (fold.tabletop && fold.hingeTopPx > 0)
                    Modifier.fillMaxWidth().height(with(density) { fold.hingeTopPx.toDp() } - outerY * 2)
                else Modifier.weight(1f).fillMaxWidth()
                Box(paneMod.onPlaced {
                    paneBox.value = it.boundsInParent()
                    captionGaveWay = captionGivesWay(squeezedNow && imeInsets.getBottom(density) > 0, captionGaveWay, it.size.height / density.density,
                        captionRoom.intValue / density.density)
                }) {
                    when {
                        // Every pane minimized: nothing to say, the capsules bring one back.
                        blankStage(window) -> Unit
                        window == null || !drawsPanes(window) -> Column(
                            // The row of every tab draws over these words where the session shown has no tab (#520): they
                            // give way while the overview is out, and a screen reader reads the row's cards instead.
                            Modifier.fillMaxSize()
                                .then(if (emptyRow) Modifier.graphicsLayer { alpha = 1f - overview.progress } else Modifier)
                                .then(if (emptyRow && overviewVisible) Modifier.clearAndSetSemantics {} else Modifier),
                            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (removedActive) "${activeRemote?.label ?: "This remote"} was removed from this phone" else emptyText(state, activeRemote?.label.orEmpty(), noNetwork),
                                color = backdrop.secondary, style = VeloTheme.type.body)
                            // Why the remote is down, after the notice that said it has gone. A connected
                            // remote, and the removed one (its connection is destroyed), keep none.
                            notice?.let {
                                Text(it.text, Modifier.padding(horizontal = sizes.overlayPadding), color = backdrop.secondary,
                                    style = VeloTheme.type.caption, textAlign = TextAlign.Center)
                            }
                            // The remote is on the local network and waits for Android's leave (#716): the reason, then the way to ask.
                            if (connectionPhase(state.status, removedActive, noNetwork) == ConnectionPhase.LocalNetwork) {
                                Text(LOCAL_NETWORK_MESSAGE, Modifier.padding(horizontal = sizes.overlayPadding), color = backdrop.secondary,
                                    style = VeloTheme.type.caption, textAlign = TextAlign.Center)
                            }
                            // Nothing to show: the way out is on the screen, not in a menu.
                            val actions = emptyActions(state, removedActive, sidebar = sidebarShown, copyCommand = notice?.fix != null, noNetwork = noNetwork,
                                localNetworkAsked = localNetworkAsk.asked())
                            if (actions.isNotEmpty()) {
                                Spacer(Modifier.height(sizes.rowGap))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(sizes.gap, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(sizes.gap)) {
                                    for ((i, action) in actions.withIndex()) VeloButton(action.label, {
                                        when (action) {
                                            EmptyAction.NewSession, EmptyAction.NewTab -> newTab()
                                            // What the rail's popover does.
                                            EmptyAction.Reconnect -> app.reconnect(conn)
                                            EmptyAction.CopyCommand -> copyFix()
                                            EmptyAction.ShowRemotes -> { setFullScreen(false); sidebar = true }
                                            EmptyAction.AllowLocalNetwork -> localNetworkAsk.allow()
                                            EmptyAction.OpenSettings -> localNetworkAsk.settings()
                                        }
                                    }, kind = if (i == 0) ButtonKind.Primary else ButtonKind.Secondary)
                                }
                            }
                        }
                        // A pane view belongs to one core: another host's panes are new views.
                        else -> key(conn) {
                            val linkContext = LocalContext.current
                            // One handler for the panes' whole life: a new one would redraw every pane.
                            val linkTaps = remember(linkContext, files) {
                                LinkTaps { c, block, tapped, notAFile ->
                                    fun remote() = app.activeRemote?.label?.ifEmpty { null } ?: "the remote"
                                    // A file is downloaded, and a loopback link forwarded, through a shell of Rex's terminal
                                    // (#1220): on a pane of another creator either tap is the pane's, as one on no link is.
                                    val shell = c.state.shellBlock(block)
                                    // The remote's loopback: forwarded to the phone first, then opened there. A new forward
                                    // lets every app on this phone reach that port of the remote, so it asks first (#28).
                                    fun forward(link: LoopbackLink, hidden: Boolean) {
                                        forwardTap(link, hidden, c.state.forwards, remote(), rexHost = c.state.blocks[block]?.rexHost) {
                                            c.openForward(block, link) { answer ->
                                                val failure = forwardFailure(answer, link)
                                                if (failure != null) c.error = failure else openTerminalLink(linkContext, c, link.onPhone(answer.port))
                                            }
                                        }?.let { linkQuestion = it }
                                    }
                                    fun open(tap: LinkTap) {
                                        when (tap) {
                                            is LinkTap.Open -> openTerminalLink(linkContext, c, tap.uri)
                                            is LinkTap.Ask -> linkQuestion = LinkQuestion(linkQuestionTitle(tap), linkQuestionText(tap)) {
                                                openTerminalLink(linkContext, c, tap.uri)
                                            }
                                            is LinkTap.File -> if (shell) files.open(c, block, tap.target, notAFile) else notAFile()
                                            // A `rex://` link: Velo opens it, or says that it does not; no other app is asked for it (#860).
                                            is RexTap -> openRexTap(c, tap, settings = { onSettings(it) },
                                                session = { launches.open(it.url(), LaunchKind.RexSession) }) { launches.open(it, LaunchKind.RexTab) }
                                            is LinkTap.Forward -> if (shell) forward(tap.link, hidden = false) else notAFile()
                                            // The terminal did not show where it goes: the question does, and Open goes on as for a shown link.
                                            is LinkTap.Hidden -> when (val then = tap.then) {
                                                is LinkTap.Open -> linkQuestion = LinkQuestion(hiddenLinkTitle(then), hiddenLinkText(then)) { open(then) }
                                                is LinkTap.File -> {
                                                    if (!shell) return notAFile()
                                                    // A link to another machine's file is no file here, as for a shown one.
                                                    val path = remoteFilePath(then.target, remoteNames(c.url)) ?: return notAFile()
                                                    linkQuestion = LinkQuestion(HIDDEN_FILE_TITLE, hiddenFileText(path, remote(), c.state.blocks[block]?.rexHost)) { open(then) }
                                                }
                                                is LinkTap.Forward -> if (shell) forward(then.link, hidden = true) else notAFile()
                                                else -> open(then)
                                            }
                                        }
                                    }
                                    open(tapped)
                                }
                            }
                            CompositionLocalProvider(LocalLinkTaps provides linkTaps, LocalCaptionSaid provides captionSaidNow,
                                LocalPaneTapOpensKeyboard provides (!s.keyboardButtonOnly && terminalKeyboardAllowed), LocalPaneSearch provides paneSearch,
                                LocalFullScreenPaneTap provides fullScreenTap,
                                LocalCapsuleLift provides noticeLift(hasMinimized, corner, MinimizedCapsuleHeight, sizes.gap),
                                LocalPaneSelectionChanged provides { block, active ->
                                    if (active) selectingText[block] = Unit else selectingText.remove(block)
                                }) {
                                TabStage(conn, state, window, overview, focused, gap, radius, input, controls = !covered, haptics = s.haptics,
                                    grid = s.overviewLayout == OverviewLayout.Grid, fontSize = s.fontSize, railOnLeft = railOnLeft,
                                    showNewTabCard = s.overviewNewTabCard, showNewSessionChip = s.overviewNewSessionChip,
                                    fullScreen = fullScreen, onFullScreenGesture = fullScreenGesture,
                                    handles = paneHandles.takeIf { showsMoveHandle(state.windows) && conn.connected }, strip = strip,
                                    // A card flown away replaces the move's notice: what comes next is its close's.
                                    onDismiss = { id ->
                                        moveNotice = null
                                        closeFlownTab(id)
                                    },
                                    onMoved = ::noteMove,
                                    onFocus = { block ->
                                        // Without the connection the focus stays: the pane takes no keys then ([paneInputPaused]).
                                        if (block != state.focused && conn.connected) {
                                            notification?.leave?.invoke()
                                            conn.op("focus", "block" to block)
                                        }
                                    })
                            }
                        }
                    }
                    // The row of every tab in a session whose tabs are known and empty (#520): the stage draws without a
                    // window, the session's New Tab card the place shown (D5) and the other sessions' cards beside it.
                    // The strip and the note are its own. No card of the row's own can be lifted away, and it has no
                    // pane to focus or move: those it cannot ask for here.
                    if (emptyRow && !overview.forMove) key(conn) {
                        TabStage(conn, state, null, overview, focused, gap, radius, input, controls = !covered, haptics = s.haptics,
                            grid = s.overviewLayout == OverviewLayout.Grid, fontSize = s.fontSize, railOnLeft = railOnLeft,
                            showNewTabCard = s.overviewNewTabCard, showNewSessionChip = s.overviewNewSessionChip,
                            fullScreen = fullScreen, onFullScreenGesture = fullScreenGesture,
                            handles = null, strip = strip, onDismiss = {}, onMoved = { _, _, _ -> }, onFocus = {})
                    }
                    // Another session chosen in the overview (#229): the server drops the shown session's view
                    // before the new one's comes, and the stage goes for that while. The strip stays in sight
                    // for that while, and for a shown tab that draws no pane; a session without tabs has the
                    // row's own strip (#520). Not in a pane move's overview, which a switch of session ends
                    // ([OverviewState.forMove]).
                    // Read as [overviewVisible], which changes when the overview comes or goes, not with each frame of its motion (#335).
                    if ((window == null || !drawsPanes(window)) && overviewVisible && !overview.forMove) {
                        // The row of every tab draws its own strip where the session shown has none (#520): what is left
                        // here is for the while the view of a session asked for is on its way, and for a shown tab that
                        // draws no pane.
                        if (window != null || !emptyRow) {
                            val top = if (fullScreen) fullScreenOverviewRoom else 0.dp
                            SessionStrip(strip, overview, Modifier.align(Alignment.TopCenter).padding(top = top), showNewSession = s.overviewNewSessionChip)
                            // The view asked for is still on its way (#247): the tab this overview closed is said to be
                            // closed here, not later under another session's row.
                            if (state.windows.isEmpty()) {
                                LaunchedEffect(overview, state.session) { overview.tabsGone() }
                                RowNote(overview, Modifier.align(Alignment.BottomCenter))
                            }
                        }
                    }
                    // The panes stay to be read; the cover says that nothing typed reaches them.
                    if (covered && window != null && drawsPanes(window)) InputPausedCover(
                        mark, radius, activeRemote?.icon.orEmpty(), notice?.text,
                        onReconnect = { app.reconnect(conn) },
                    )
                    if (fullScreen && overviewVisible && !overview.forMove && !overview.wheel)
                        FullScreenOverviewHeader(overview, { setFullScreen(false) })
                    // The row of capsules is a child of this box: a drag drops it at the nearest of its four places in this box.
                    // At a top corner the row starts below the panes' move handles and the input-paused capsule (top centre).
                    val topClearance = maxOf(PaneHandleStrip, sizes.overlayMargin + sizes.capsule)
                    val lineInsets = CapsuleInsets(side = sizes.overlayPadding, top = topClearance + sizes.gapCompact)
                    // In full screen the tab controls end the capsules' line, shown or not (#1250).
                    val capsuleInsets = if (fullScreen) fullScreenCapsuleInsets(lineInsets) else lineInsets
                    // One row per tab: another tab shown during a drag ends it, and the row goes back with nothing saved.
                    if (window != null && hasMinimized) key(window.id) {
                        ShownMinimizedPanes(
                            viewLocal = { localView = it }, terminals = minimizedTerminals,
                            conn = conn,
                            connected = connected,
                            windowId = window.id,
                            corner = corner,
                            onMoveTo = s::saveCapsuleCorner,
                            haptics = s.haptics,
                            insets = capsuleInsets,
                            modifier = Modifier.align(corner.alignment()),
                        )
                    }
                    if (fullScreen) {
                        // The tab controls stay while their menu is open; else they give way to what covers or speaks over the panes.
                        val controlsShown = connected && viewingTerminals && !settingsOpen && (fullScreenMenu || !overlayOpen && windowFocused &&
                            selectingText.isEmpty() && !anyNotice && moveNotice == null && closeNotice == null) &&
                            (revealControls || exploringTouch || controlsFocused || fullScreenMenu || window == null)
                        FullScreenTabControls(controlsShown, fullScreenMenu, { fullScreenMenu = it }, onFocus = { controlsFocused = it },
                            onExit = { setFullScreen(false) }, onOverview = if (window != null || emptyRow) overview::open else null,
                            onPalette = ::openPalette, onSidebar = { setFullScreen(false); sidebar = true }, keyboard = keyboard,
                            onKeyboard = if (terminalKeyboardAllowed && canType) ({
                                if (keyboard) imeRestore?.suppressRestore()
                                paletteImeRequest = !keyboard
                            }) else null,
                            modifier = fullScreenControlsPlace(lineInsets))
                    }
                    if (window != null) openPaneMenu?.let { b ->
                        PaneMenu(window, b, onDismiss = { menuFor = null }, conn = conn,
                            onCopyMode = { copyModeFor = it },
                            onAutoSplit = ::autoSplit, onFind = ::openSearch, onNotifications = ::editAlerts, onCompose = ::openComposer,
                            onClose = ::closeFromPaneMenu, onCloseOthers = ::closeOtherPanes, showing = ::showing, keyboard = true, onMoveToTab = ::pickPlaceFor, onMoveToNewTab = ::moveToNewTab,
                            beforePaste = input::finishCompositionBeforePaste, onForwardPort = ::forwardPortFor, onRename = ::renamePane, onTypeInto = ::typeInto)
                    }
                }
                // What the hinge-high panes leave over under them, once the caption and the key bar took theirs (#261).
                if (fold.tabletop) Spacer(Modifier.weight(1f).onPlaced {
                    captionGaveWayUnderHinge = captionGivesWayUnderHinge(hingeSqueezedNow && imeInsets.getBottom(density) > 0,
                        captionGaveWayUnderHinge, it.size.height / density.density, captionRoom.intValue / density.density)
                })
                CaptionPlace({ !fullScreen && (squeezed && captionGaveWay || hingeSqueezed && captionGaveWayUnderHinge) }) {
                    if (overviewVisible) {
                        if (captionRoom.intValue == 0) {
                            // First composition while the overview is open: measure the hidden caption so the stage keeps its height.
                            ShownCaption(conn, connected, host = hostLabel, hidden = true,
                                modifier = Modifier.onSizeChanged { captionRoom.intValue = it.height }.then(captionSlot(gap)),
                                compact = compactStyle, notification = notification,
                                minimized = if (compact) minimizedTerminals else emptyList(), local = openLocalView,
                                viewLocal = { localView = it })
                        } else {
                            // Keep the caption's room without composing it: no text or activity reaches the screen reader.
                            Spacer(Modifier.height(with(density) { captionRoom.intValue.toDp() }))
                        }
                    } else {
                        ShownCaption(conn, connected, host = hostLabel,
                            modifier = Modifier.onSizeChanged { captionRoom.intValue = it.height }.then(captionSlot(gap)),
                            compact = compactStyle, notification = notification,
                            // On a narrow screen (a folded phone, a split-screen half) the minimap lists the minimized panes too, opened on this device alone (#667).
                            minimized = if (compact) minimizedTerminals else emptyList(), local = openLocalView,
                            viewLocal = { localView = it })
                    }
                }
                if (keyBarShown) {
                    // The Arrows key's hold is the settings' (#792); the choice that keeps the phone's own long-press
                    // timeout takes the one the view is configured with, as Android's accessibility can lengthen it.
                    val holdMillis = LocalViewConfiguration.current.longPressTimeoutMillis
                    val chosenTiming = remember(s.joystickDelay, s.joystickVerticalInterval, s.joystickHorizontalInterval, holdMillis) {
                        s.joystickTiming(holdMillis)
                    }
                    // The key sounds' stream is open only while a key bar is on screen (#385).
                    DisposableEffect(keySounds, keyPlaces) {
                        keySounds.barShown(keyPlaces, true)
                        onDispose { keySounds.barShown(keyPlaces, false) }
                    }
                    // The key bar on a surface of its own (#809), drawn here only when nothing covers
                    // the bar: the overview over it, the covering sidebar, another window with the focus
                    // (a dialog, a menu). Covered, the in-window bar draws exactly as the product always
                    // drew it — the overview and the dialogs dim and cover it the same.
                    val surfaceBarOn = surfaceBarNow()
                    val barCovered = overviewVisible || overview.wheel || overview.paneMove != null || panesHidden || !app.windowFocused
                    val barEnabled = !paused && activeSearch == null && !copyModeSearching && pendingSearch == null && (!fullScreen || viewingTerminals)
                    val barGrid = rememberKeyBarGrid(s)
                    val barSlot = keyBarSlot(gap, keyBarClearance(compactStyle, outerY, sizes.gapCompact)).onPlaced { keyBarBox.value = it.boundsInParent() }
                    // Where the one row breaks into two on an upright window, the bar shows the two-row grid, and tells its width to the
                    // Keyboard settings' two-row preview (#380).
                    // A modifier armed on one layout and missing from the one now shown lets go, so that it does not
                    // reach the next key unseen (#380).
                    val barOnShown: (List<String>) -> Unit = { shown ->
                        val armed = modifiers.latched
                        if (armed.isNotEmpty()) keyRules.keepArmed(armed, shown)?.let { kept ->
                            modifiers.only(kept)
                            input.stickyMeta = stickyMeta(modifiers.latched)
                        }
                    }
                    // A key is felt and heard as the finger lands and as it leaves; a modifier's catch as it latches or
                    // locks, its release as it lets go (#384, #385, #654).
                    val barOnTouch: (String, KeyTouch) -> Unit = { k, touch -> keyStrokes.touch(k, keyGroup(k), touch, k in REPEAT_KEYS, modifiers.touched(k, touch)) }
                    val barOnKey: (String, Boolean) -> Unit = { k, repeated ->
                        // A modifier's tap as the core answers it, at the time its finger left.
                        val tap = if (k in StickyKeys) modifiers.tapped(k) else null
                        keyStrokes.sent(k, keyGroup(k), repeated, k in REPEAT_KEYS, tap != null && k !in tap.latched)
                        if (k.startsWith("Macro.")) {
                            // Reserve the namespace even when a stale layout still contains a deleted macro.
                            if (!repeated) s.macros.firstOrNull { it.id == k }?.let { macro ->
                                io.github.yhzion.velo.parseMacro(macro.source)?.let { steps ->
                                    if (input.sendMacro(conn, steps)) modifiers.state = modifierRules.intervened(modifiers.state)
                                }
                            }
                        } else if (tap != null) {
                            modifiers.applyTap(tap, input)
                        } else if (k == PasteKey) {
                            // The clipboard into the pane that takes the keys, as the pane menu's Paste puts it (#219):
                            // a file as its upload, text through the paste question. An armed modifier waits for a key.
                            val block = input.target()
                            if (block != null && input.connection === conn && input.workspaceAcceptsInput && conn.connected)
                                pasteIntoPane(fileContext, input, conn, block)
                        } else if (!input.finishBarComposition()) {
                            // A composition that was a paste waits for its question; the key waits with it, unsent.
                            val code = KEY_CODES[k]
                            // Shift+Tab is Tab with Shift; an armed Ctrl or Alt joins it ([TerminalInputView.sendKey]).
                            if (code != null) input.sendKey(code, keyMeta(k), barKeyChar(code)) else input.sendText(k)
                        }
                    }
                    // The Arrows key's hold is the settings' (#792): a change reaches the next hold, and one
                    // already on the key keeps its timing.
                    CompositionLocalProvider(LocalJoystickTiming provides chosenTiming) {
                    if (!surfaceBarOn) {
                        // The in-window bar draws here: its lifts are the window's, planned at its measured late
                        // frame (#419). Told at each composition, before a touch on the bar is planned.
                        SideEffect { surfaceDrewBar.value = false }
                        KeyBar(s.keyBar, modifiers.latched, barSlot,
                            enabled = barEnabled, locked = modifiers.locked, radius = radius,
                            grid = barGrid, onTwoRows = s::saveTwoRowWidth, onShown = barOnShown,
                            onTouch = barOnTouch, places = keyPlaces, onKey = barOnKey)
                    } else {
                        // The host stays composed while something covers the bar: the in-window bar
                        // draws over it — opaque window content covers the surface's rect (the
                        // z-order evidence of the stage's design) — so every covering state looks as
                        // it always did, and no cover flip rebuilds the host, loses the slot's
                        // height or takes the bar's nodes away (#809). When hosting fails, the host
                        // is not composed at all and the slot is the in-window bar, exactly as with
                        // the setting off. Before the hosted bar has reported its size, the in-window
                        // bar sets the slot's height and the host is laid over it at that size, so
                        // the slot never takes the column's height and the pane area below keeps
                        // its place, at a mount or at an uncover (#809, P1-2 and P2-1).
                        var hostedBarSize by remember { mutableStateOf(IntSize.Zero) }
                        var hostingFailed by remember { mutableStateOf(false) }
                        // An appearance switch covers the bar too while it lasts (#1116): no window's picture of the old
                        // look holds the hosted bar's own surface, so the in-window bar draws the bar through the fade.
                        val switching = appearanceSwitching()
                        val barCoveredNow = surfaceBarCovered(barCovered, hostingFailed, hostedBarSize.height, switching)
                        // Which bar a lift's frame is drawn by (#809): the surface's while it shows, the
                        // in-window bar's while the in-window bar is over it (covered, not yet reporting,
                        // hosting failed). The strokes plan a lift by it — every key's at the press's
                        // display time on the surface (#837), and all of them at the window's measured
                        // late frame here — so a covered lift keeps the window's number and its sound
                        // never comes before its face (#419).
                        SideEffect { surfaceDrewBar.value = !barCoveredNow }
                        // The surface bar's shadow nodes carry a shown press for a click that was no
                        // finger: the screen reader's and the hardware keyboard's, drawn by the
                        // surface with the cap's own release (#402's way).
                        val barTaps = remember(s.keyBar, barGrid) { (s.keyBar + barGrid.cells.filterNotNull()).distinct().associateWith { ShownTap() } }
                        val barWatcher = LocalKeyOnsetProbe.current as? KeyBarSurfaceWatcher
                        // The window's own copy of the latch, one frame behind (#837): the shadow's nodes and
                        // this branch's recomposition read it, so a tap on a modifier recomposes the window in
                        // the frame after the lift's — the lift's frame carries the cap's look alone, which the
                        // caps draw from the latch's state. It reaches speech alone; the covered bar below
                        // draws its face from the state itself, and the sounds are planned from neither.
                        val windowLatch = remember(modifiers) { WindowLatch({ modifiers.latched }, { modifiers.locked }) }
                        LaunchedEffect(windowLatch) { windowLatch.follow() }
                        Box(barSlot) {
                            // A hosting failure composes no host: the in-window bar below is the
                            // slot, exactly as with the setting off (#809). Until the hosted bar
                            // reports, the in-window bar sets the slot's height and the host fills
                            // it, so no frame is taller than the bar.
                            if (!hostingFailed) {
                                KeyBarSurfaceHost(s.keyBar, windowLatch.armed,
                                    if (hostedBarSize.height <= 0) Modifier.matchParentSize() else Modifier,
                                    enabled = barEnabled, locked = windowLatch.locked,
                                    radius = radius, upright = LocalConfiguration.current.let { it.screenHeightDp > it.screenWidthDp },
                                    grid = barGrid, uiSize = s.uiSize, hapticsOn = s.haptics, taps = barTaps,
                                    onTouch = barOnTouch, onKey = barOnKey, places = keyPlaces,
                                    barSize = hostedBarSize,
                                    onBarSize = { if (it != hostedBarSize) hostedBarSize = it },
                                    onShown = barOnShown, onTwoRows = s::saveTwoRowWidth, covered = barCoveredNow,
                                    // The hosted caps read the latch where they draw (#837): a tap on a modifier
                                    // recomposes that cap alone, not this bar into the lift's frame. The one
                                    // instance, so handing it over the bridge recomposes nothing.
                                    latched = modifiers.latchedOf,
                                    timing = chosenTiming,
                                    onHostedView = { view -> barWatcher?.hostedBarView(view) },
                                    onHostingFailed = { hostingFailed = true })
                            }
                            if (barCoveredNow) {
                                SurfaceBarSwitchFill(switching)
                                KeyBar(s.keyBar, modifiers.latched, Modifier,
                                    enabled = barEnabled, locked = modifiers.locked, radius = radius,
                                    grid = barGrid, onTwoRows = s::saveTwoRowWidth, onShown = barOnShown,
                                    onTouch = barOnTouch, places = keyPlaces, onKey = barOnKey)
                            }
                        }
                    }
                    }
                }
            }
            // Over the whole column, so that a pane area too short for them (landscape with the keyboard up) does not
            // cut them: they go over its caption then ([noticeTop]). The column is inside the safe-drawing insets, so
            // they stay clear of the soft keyboard. Two or more go side by side there, above the key bar. Last, so
            // they cover the pause layer.
            PaneNotices({ paneBox.value }, { if (keyBarShown) keyBarBox.value else null }, sizes.overlayPadding, sizes.gap,
                lift = noticeLift(hasMinimized, corner, MinimizedCapsuleHeight, sizes.gap), modifier = Modifier.matchParentSize()) {
                UndoNotice(conn, moveNotice, onDone = { moveNotice = null })
                UndoCloseNotice(closeOffers, closeNotice, heard, onDismiss = ::dismissCloseNotice, holdSecs = s.undoCloseLasts.secs)
                // The balance notice, the toast and the error wait behind newer notices where the row has no room (#192); the Undos never do.
                BalanceNotice(conn, heard, waits = true)
                UploadToast(conn, heard, waits = true)
                ErrorNotice(conn, text = ::noticeText, heard = heard, waits = true, onShowAll = { wholeError = it })
            }
        }
        },
    ) {
        if (!fullScreen) {
        // The rail's window wheel turns through every tab of every session of every connected remote (#510). While the
        // wheel is closed its windows name only the shown session's tabs (#525): a tab of another session stands as its
        // place alone, its name and tile built when the wheel opens ([namedWheelWindows], in onOpen below). Nothing
        // while it is closed reads a state of another remote, so a title an agent changes there builds no window again
        // and composes the rail no more. Each own tab's tile has the brand its sidebar row's has: of the agent its
        // report names, else of its program.
        val wheelWindows = remember(app, conn, connected) {
            derivedStateOf { closedWheelWindows(app, conn, connected, wheelOrder.value) }
        }
        // The places the rail counts and the shown one among them (#525): from the order and the states without their
        // titles, no name in them. The rail counts places: a title an agent changes reaches neither.
        val wheelSlots = remember(app, conn) {
            derivedStateOf { globalWheelSlots(wheelOrder.value, app.activeRemote?.id, conn.steady) }
        }
        // The shown tab among them, by its remote, session and tab: the workspace's ([shownWindow]), its first without one.
        val wheelShown = remember(app, conn, wheelSlots) {
            derivedStateOf { wheelShownOf(wheelSlots.value, app.activeRemote?.id, conn.steady) }
        }
        // The rail counts the shown tab's place in that order, and while the wheel turns, its front window's.
        val wheelPage by remember(overview, wheelSlots, wheelShown) {
            derivedStateOf {
                val all = wheelSlots.value
                railPage(all.map { it.key }, all.getOrNull(wheelShown.value)?.key, front = if (overview.wheel) overview.wheelIndex else -1)
            }
        }
        WorkspaceRail(mark, remoteName, notice?.text, keyboard, icon = activeRemote?.icon.orEmpty(), route = app.defaultNetwork.route,
            onReconnect = { app.reconnect(conn) },
            fix = notice?.fix, onCopyCommand = ::copyFix,
            // The rail's `…` is the focused pane's menu: without a pane there is nothing for it to act on.
            menuEnabled = focused != null,
            // The rail's window wheel opens the overview as its drum: that is no overview the button shows.
            overviewOpen = overviewVisible && !panesHidden && !overview.wheel, sidebarOpen = sidebar,
            keepScreenOn = s.keepScreenOn, onKeepScreenOn = { s.saveKeepScreenOn(!s.keepScreenOn); haptic() },
            onMenu = { railMenuFor = focused },
            keyboardAvailable = activeSearch == null && !copyModeSearching && (canType || keyboard),
            onKeyboard = { toggleKeyboard(); haptic() },
            onFullScreen = if (canEnterFullScreen) ({ setFullScreen(true); haptic() }) else null,
            onSidebar = { sidebar = !sidebar; haptic() },
            page = wheelPage,
            // The long press on the sidebar button moves the rail while it is the switch action; a tap is still the sidebar's.
            // As with the shake, a long press while another finger holds the window wheel or pinches the overview is
            // dropped, with no feel: the rail would slip from under that finger.
            onLongPressSidebar = if (railAction == RailSwitchAction.LongPressSidebar) {
                { if (!overview.wheel && !overview.pinching) { onFlipRail(); haptic(Feel.Confirm) } }
            } else null,
            railOnLeft = railOnLeft,
            // Behind the sidebar that covers the panes the overview is not seen: the button shows it.
            onOverview = showing {
                if (panesHidden) overview.open() else overview.toggle()
                haptic()
            },
            menu = {
                if (window != null && focused != null) {
                    PaneMenu(window, railTarget ?: focused, onDismiss = { railMenuFor = null }, conn = conn,
                        onCopyMode = { copyModeFor = it },
                        onAutoSplit = ::autoSplit, onFind = ::openSearch, onNotifications = ::editAlerts, onCompose = ::openComposer,
                        onClose = ::closeFromPaneMenu, onCloseOthers = ::closeOtherPanes, showing = ::showing, expanded = railTarget != null, onMoveToTab = ::pickPlaceFor,
                        onMoveToNewTab = ::moveToNewTab, beforePaste = input::finishCompositionBeforePaste, onForwardPort = ::forwardPortFor, onRename = ::renamePane, onTypeInto = ::typeInto)
                }
            },
            strip = {
                // The free strip (#304): a drag turns a wheel of every tab over the overview's drum (#510), and the
                // tab in front when the finger lifts is shown, with its session and its remote. The workspace's
                // [state] is without the titles: the wheel reads [HostConnection.state].
                val windows by wheelWindows
                val shownAt by wheelShown
                RailScrubber(windows, shown = shownAt,
                    turns = connected && window != null && !panesHidden && !overviewVisible && overview.paneMove == null && !overview.pinching,
                    haptics = s.haptics,
                    onOpen = {
                        // The wheel opens on the names and tiles as they are now (#525): the only place that reads them
                        // of other sessions' tabs, read once while the finger holds the wheel.
                        val named = namedWheelWindows(app, conn, connected, wheelOrder.value)
                        overview.openWheel(named.map { it.slot })?.let { drumWindows(it, named) }
                    },
                    onTurn = overview::turnWheel,
                    onPick = { w -> overview.pickWheel(w.slot, select = true) },
                    // A screen reader's step shows the window at once: a tab of the shown session as before, another one
                    // with its session and its remote ([OverviewState.land]).
                    onSelect = { w ->
                        val session = state.session
                        if (w.remote == app.activeRemote?.id.orEmpty() && w.session == session) {
                            notification?.leave?.invoke()
                            conn.op("selectWindow", "session" to session, "window" to w.id)
                        } else overview.land(w.slot, close = true)
                    },
                    feel = { from, to -> app.globalTabs.feel(from, to) },
                    modifier = Modifier.weight(1f).testTag("rail-strip"),
                    // The double tap on the strip moves the rail while it is the switch action; the core judges it.
                    onDoubleTap = if (railAction == RailSwitchAction.DoubleTapRail) {
                        { onFlipRail(); haptic(Feel.Confirm) }
                    } else null,
                    tapJudge = app.railTaps)
            })
        RailMoveAnnouncement({ railMoved }) { railMoved = null }
        }
    }

    if (palette) {
        var paletteQuery by retain { mutableStateOf("") }
        val connectedPaletteRemotes = app.saved.mapNotNull { remote ->
            val c = app.ownConnection(remote)?.takeIf { it.connected } ?: return@mapNotNull null
            PaletteRemote(remote, UiState(status = "connected"), active = c === conn, connected = true)
        }
        val paletteSnapshot = app.saved.mapNotNull { remote ->
            val c = app.ownConnection(remote)?.takeIf { it.connected } ?: return@mapNotNull null
            PaletteRemote(remote, c.state, active = c === conn, connected = c.connected)
        }
        val acrossRemotes = if (paletteQuery.isNotBlank()) acrossRemoteCommands(paletteSnapshot, paletteQuery) else emptyList()
        // Close Port Forward (#909): one row per running forward of every connected remote, with an all
        // row, listed with a blank query too so a forward of an unfocused remote can be closed from here.
        val closeForwardRows = closeForwardCommands(paletteSnapshot, paletteQuery)
        // The commands name panes and tabs by their titles. The workspace reads them while the palette is open.
        val live = conn.state
        val pane = focused
        val floating = pane != null && window?.floating?.any { it.block == pane } == true
        val zoomed = pane != null && window?.zoomed == pane
        val tab = shownTab(state)
        val session = state.session
        val undo = activeUndo()
        val units = PaletteUnits(
            saved = app.saved, removable = activeRemote != null && !removedActive, connected = connected, tunnels = state.canForwardPorts(),
            canUndoClose = undo != null,
            // With Undo Close lasts at Off no close is held, so the command is not listed at all (#793).
            undoCloseOffered = s.undoCloseLasts != UndoCloseLasts.Off,
            session = state.session != null, tab = tab != null, pane = pane != null, paneCount = paneCount, floating = floating, zoomed = zoomed,
            hasTiledPane = window?.layout != null, canReconnect = mark.canReconnect, capsuleCorner = shownCorner(s.capsuleCorner),
            tabForward = tab?.let { tabStep(sessionTabOrder(state, it.session), it.tab, true) } != null,
            tabBackward = tab?.let { tabStep(sessionTabOrder(state, it.session), it.tab, false) } != null,
            canStash = pane != null && window != null && canStash(window, pane),
            floatingToggle = window?.let(::floatingToggle),
            moves = if (pane != null && window != null) {
                PaneDirection.entries.filter { paneToward(window, pane, it, rtl, paneMoveRules) != null }.toSet()
            } else emptySet(),
            tiledPanes = window?.layout?.blocks()?.size ?: 0, tabZoomed = window?.zoomed != null,
            previousPlace = canGoBack, nextPlace = canGoForward,
            acrossRemotes = acrossRemotes, canNewFloating = state.canNewFloating,
            tabStarts = activeRemote?.let { app.store.tabStarts(it.id) }.orEmpty(),
            canClearTerminal = live.canClearTerminal,
            canResetTerminal = live.canResetTerminal,
            canUploadToShellFolder = connected && state.canUploadToShellFolder,
            shellPane = pane == null || live.shellBlock(pane),
        )
        fun textSize(scale: (Float) -> Float) { pane?.let { conn.textSize(it, scale) } }
        fun runAcrossRemote(action: PaletteAction) = runAcrossRemoteAction(
            action,
            activate = { remote ->
                val target = app.connectionOf(remote)?.takeIf { it.connected }
                if (target == null) false else {
                    if (remote != activeRemote) notification?.leave?.invoke()
                    app.activate(remote.url)
                    app.active === target && target.connected
                }
            },
            selectSession = { remote, targetSession ->
                app.connectionOf(remote)?.let { c ->
                    if (c.state.session != targetSession) notification?.leave?.invoke()
                    c.selectSession(targetSession)
                }
            },
            selectTab = { remote, targetSession, targetTab ->
                app.connectionOf(remote)?.let { c ->
                    if (c.state.session != targetSession || c.state.window != targetTab) notification?.leave?.invoke()
                    c.op("selectWindow", "session" to targetSession, "window" to targetTab)
                }
            },
            newSession = { remote -> app.connectionOf(remote)?.op("newSession") },
        )
        fun run(action: PaletteAction) {
            // Read at the run (#1220): a command that works through Rex's terminal alone does not reach a pane of
            // another creator, though the list was drawn before the focus moved to one.
            if (action.needsShell && pane?.let { conn.state.shellBlock(it) } != true) return
            when (action) {
                is PaletteAction.GoToRemote -> {
                    if (action.remote != activeRemote) notification?.leave?.invoke()
                    app.activate(action.remote.url)
                }
                PaletteAction.AddRemote -> adding = true
                PaletteAction.Reconnect -> app.reconnect(conn)
                PaletteAction.RemoveRemote -> removing = activeRemote
                PaletteAction.NewSession -> conn.op("newSession")
                PaletteAction.NewTab -> conn.op("newWindow")
                // The shell starts where the focused pane is; without one the core takes the tab's focused pane.
                PaletteAction.NewFloatingPane -> conn.op("newFloating", "block" to pane)
                is PaletteAction.NewTabWith -> conn.op("newWindow", *newTabWithArgs(null, action.start))
                PaletteAction.RenameSession -> session?.let { rename(conn, RenameTarget.OfSession(it)) }
                PaletteAction.RenameTab -> tab?.let { rename(conn, RenameTarget.OfTab(it.session, it.tab)) }
                PaletteAction.RenamePane -> pane?.let(::renamePane)
                PaletteAction.CopyPaneId -> pane?.let { copyToClipboard(fileContext, it) }
                PaletteAction.MoveTabForward -> tab?.let { moveTabOnePlace(conn, it.session, it.tab, true) }
                PaletteAction.MoveTabBackward -> tab?.let { moveTabOnePlace(conn, it.session, it.tab, false) }
                PaletteAction.CloseTab -> tab?.let { closeTab(conn, it) }
                PaletteAction.CloseSession -> session?.let { closeOrAsk(conn, CloseTarget.Session(it)) }
                is PaneSplit -> pane?.let { target ->
                    runPaneLayoutAction(action, target, conn::op, ::closePane) {
                        autoSplitIme = terminalImeOccupiedSpace
                        autoSplitTarget = it
                    }
                }
                PaletteAction.Zoom -> conn.op(if (zoomed) "unzoom" else "zoom", "block" to pane)
                PaletteAction.BalanceSplits -> window?.let { conn.op("balanceSplits", "window" to it.id) }
                PaletteAction.Float -> pane?.let {
                    val paneAction = when {
                        !floating -> PaneAction.Float
                        units.hasTiledPane -> PaneAction.Dock
                        else -> PaneAction.RestoreInNewTab
                    }
                    runPaneLayoutAction(paneAction, it, conn::op, ::closePane, ::autoSplit)
                }
                PaletteAction.Minimize -> pane?.let {
                    runPaneLayoutAction(PaneAction.Minimize, it, conn::op, ::closePane, ::autoSplit)
                }
                PaletteAction.MinimizeAll -> window?.let { w ->
                    floatingToggle(w)?.let { minimize -> conn.op("minimizeFloating", "window" to w.id, "minimize" to minimize) }
                }
                is PaletteAction.MoveCapsules -> s.saveCapsuleCorner(action.corner)
                is PaletteAction.MovePane -> pane?.let { movePaneToward(it, action.direction) }
                PaletteAction.ClosePane -> pane?.let(::closePane)
                PaletteAction.UndoClose -> undo?.let(::undoClose)
                PaletteAction.InsertPhoto, PaletteAction.InsertFile -> insert(insertMime(action), session, pane)
                PaletteAction.UploadToShellFolder -> session?.let { s -> pane?.let { openShellUpload(s, it) } }
                is PaletteAction.Jump -> pane?.let { conn.jump(it, action.to) }
                PaletteAction.CopyMode -> pane?.let { copyModeFor = it }
                PaletteAction.TextLarger -> textSize { it * HostConnection.TEXT_SIZE_STEP }
                PaletteAction.TextSmaller -> textSize { it / HostConnection.TEXT_SIZE_STEP }
                PaletteAction.TextReset -> textSize { 1f }
                PaletteAction.ClearTerminal -> pane?.let { conn.op("clearTerminal", "block" to it) }
                PaletteAction.ResetTerminal -> pane?.let { resetting = it }
                PaletteAction.ForwardPort -> pane?.let(::forwardPortFor)
                PaletteAction.Settings -> {
                    // The palette's window has the focus here, so the input method ignores the hide
                    // the workspace asks for as it goes. Without the view's focus the terminal input
                    // is no editor the keyboard comes back to when the main window has the focus
                    // again, on a screen that draws no pane.
                    input.clearFocus()
                    onSettings(null)
                }
                PaletteAction.PreviousPlace -> stepPlace(forward = false)
                PaletteAction.NextPlace -> stepPlace(forward = true)
                is PaletteAction.GoToSession -> runAcrossRemote(action)
                is PaletteAction.GoToTab -> runAcrossRemote(action)
                is PaletteAction.NewSessionOn -> runAcrossRemote(action)
                is PaletteAction.CloseForward, is PaletteAction.CloseAllForwards ->
                    runCloseForwardAction(action) { remote, block -> app.connectionOf(remote)?.closeForward(block) }
            }
        }
        val (unitItems, acrossItems) = paletteItems(units).partition { !it.action.isAcrossRemotes() }
        val commands = unitItems.map { item -> PaletteCommand(item.label, item.enabled, item.note) { run(item.action) } } + listOfNotNull(
            if (connected && session != null) PaletteCommand("Rex Blocks…", description = "Shell, file browser and viewer, transfers, ports, audio and setup") {
                if (app.active === conn && !removedActive && conn.steady.session == session) {
                    // Nothing of this workspace is asked for: the panel can go on in the one of an activity made again,
                    // and is closed when it leaves the screen for any other reason.
                    blocks = RexPanel(conn, session, remoteName) { app.active === conn && app.removed == null }
                }
            } else null,
            if (fullScreen) PaletteCommand(ExitTabFullScreen) { setFullScreen(false) }
            else if (canEnterFullScreen) PaletteCommand(EnterTabFullScreen, description = "Fill the screen with this tab") {
                setFullScreen(true, keyboardWasShown = terminalKeyboardBeforePalette)
            } else null,
            PaletteCommand(ToggleSidebarCommand) { if (fullScreen) { setFullScreen(false); sidebar = true } else sidebar = !sidebar },
            dockCommand(dockable, s.sidebarDocked)?.let { title -> PaletteCommand(title) { setFullScreen(false); toggleDock() } },
        ) + listOf(
            // Only the move to the other side: the side the rail is on now is no command.
            PaletteCommand(moveRailCommand(railOnLeft), run = ::onFlipRail),
            PaletteCommand(ShowTabOverview, state.windows.isNotEmpty()) { overview.open() },
        ) + listOfNotNull(if (terminalKeyboardAllowed && focused != null && focused in terminalPanes && focusedTakesInput) {
            PaletteCommand(if (terminalKeyboardBeforePalette) "Hide Keyboard" else "Show Keyboard") {
                if (terminalKeyboardBeforePalette) imeRestore?.suppressRestore()
                paletteImeRequest = !terminalKeyboardBeforePalette
            }
        } else null) + window?.let { focusPaneCommands(it, live, focused) }.orEmpty().map { c ->
            // What a tap on that pane does: it leaves the pane a notification opened, then moves the focus.
            PaletteCommand(c.label, connected, description = c.description) { notification?.leave?.invoke(); conn.op("focus", "block" to c.block) }
        } + minimizedTerminals.map { block ->
            PaletteCommand("View on This Device: ${paneName(live.blocks[block])}", connected, description = live.blocks[block].resumeLine()) {
                localView = block
            }
        } + window?.let { fullScreenPaneCommands(it, live) }.orEmpty().map { c ->
            // What the minimap's picker does with that pane (#157): it leaves the pane a notification opened, too.
            PaletteCommand(c.label, connected, description = c.description) { notification?.leave?.invoke(); conn.op("zoom", "block" to c.block) }
        } + state.sessions.filter { it.id != state.session }.map { s ->
            PaletteCommand("Switch to Session: ${s.label.ifEmpty { "Session" }}") { notification?.leave?.invoke(); conn.selectSession(s.id) }
        } + state.windows.filter { it.id != state.window }.map { w ->
            PaletteCommand("Go to Tab: ${tabTitle(live, w)}", connected) { notification?.leave?.invoke(); conn.op("selectWindow", "window" to w.id) }
        } + acrossItems.map { item -> PaletteCommand(item.label, item.enabled, item.note) { run(item.action) } } +
            closeForwardRows.map { item -> PaletteCommand(item.label, item.enabled, item.note) { run(item.action) } } +
            rexAudioCommands(rexAudio, connected)
        CommandPalette(
            query = paletteQuery,
            onQueryChange = { paletteQuery = it },
            // A sidebar that covers the panes hides what commands change: they close it.
            commands = if (covers && !fullScreen) closingSidebarAfter(commands) { if (!fullScreen) sidebar = false } else commands,
            connectedRemotes = connectedPaletteRemotes,
            onNewSessionOn = { remote ->
                run(PaletteAction.NewSessionOn(remote))
                if (covers) sidebar = false
            },
            onDismiss = { palette = false },
        )
    }
    blocks?.let { panel ->
        if (!connected || settingsOpen || !panel.current()) LaunchedEffect(panel) { if (blocks === panel) blocks = null }
        else RexBlocks(panel, rexAudio, beside = focused,
            // The page's own keyboard, which it closes for this, must be gone: this window has no focus while the page is up.
            splitRoom = { block -> splitRoom(block) { ime -> ime == 0 && targetInsets.getBottom(density) == 0 } },
            onClose = { if (blocks === panel) blocks = null }, onForward = ::forwardPortFor)
    }
    // A question a Rex action asks the person (#657), over the command palette when that is open.
    ScriptPromptHost(app)

    confirm?.let { c ->
        // The question is what closing would end now, not at the tap; an unavailable target ends the dialog.
        val question = closeQuestion(c.conn.state, c.target) { unreadOutput(it, c.conn.activityReadState) }
        if (question == null) LaunchedEffect(c) { if (confirm === c) confirm = null }
        else ConfirmDialog(question, when (c.target) {
            is CloseTarget.Pane -> "Close Pane"
            is CloseTarget.LastPane, is CloseTarget.Tab -> "Close Tab"
            is CloseTarget.Session -> "Close Session"
            is CloseTarget.OtherTabs -> CloseOtherTabsCommand
            is CloseTarget.OtherPanes -> CloseOtherPanesCommand
        }, onConfirm = {
            c.closed()
            close(c.conn, c.target)
        }, onDismiss = { confirm = null })
    }
    resetting?.let { block ->
        // Asked about the pane chosen in the palette. Once that pane is gone from the shown tab, the
        // remote is down or its server cannot reset after all, the question ends unsent; so for a pane
        // that is no shell of Rex's terminal (#1220).
        if (block !in visiblePanes || !connected || !conn.state.canResetTerminal || !conn.state.shellBlock(block)) {
            LaunchedEffect(block) { if (resetting == block) resetting = null }
        } else {
            ResetTerminalDialog(onDismiss = { resetting = null }) { conn.op("resetTerminal", "block" to block) }
        }
    }
    files.download?.takeIf { it.shown }?.let { d ->
        val got = Formatter.formatShortFileSize(fileContext, d.received)
        val of = d.size?.let { " of " + Formatter.formatShortFileSize(fileContext, it) }.orEmpty()
        // Hidden, the download goes on and the file opens when it is here.
        VeloDialog("Downloading ${d.name}", files::hide, confirmText = "Stop", onConfirm = files::stop, cancelText = "Hide",
            destructive = true, text = "$got$of")
    }
    files.question?.let { q ->
        VeloDialog("Install ${q.file.name}?", { files.dismiss(q) }, confirmText = "Open", focusCancel = true,
            text = "${q.why} Opening an app package starts installing it.", onConfirm = { files.answer(q) })
    }
    linkQuestion?.let { q ->
        LaunchedEffect(q, urlOpens) {
            while (urlOpens.expireStaleCallback(q)) delay(200)
        }
        VeloDialog(q.title, { if (linkQuestion === q) { linkQuestion = null; q.dismissed() } }, confirmText = q.confirm, focusCancel = true,
            text = q.text, onConfirm = {
                if (linkQuestion === q) {
                    linkQuestion = null
                    q.open()
                }
            })
    }
    // A picker, or its question, whose pane, session or link went ends there: nothing retargets it to what is shown since.
    val forwardPortGone = forwardPort?.let { !current(it) } == true
    val forwardPortQuestionGone = forwardPortFlow.asked?.let { linkQuestion === it.question && !current(it.target) } == true
    LaunchedEffect(forwardPortGone) { if (forwardPortGone) forwardPort = null }
    LaunchedEffect(forwardPortQuestionGone) { if (forwardPortQuestionGone) forwardPortFlow.abandon() }
    forwardPort?.let { target ->
        // The endpoint chosen there goes the way of a tapped loopback link: the forward question, which shows the target,
        // then the forward on that pane, then the page. A forward of that endpoint that exists already opens the page at once.
        ForwardPortDialog(target, ports = conn::panePorts, current = { forwardPort === target && current(target) },
            onDismiss = { if (forwardPort === target) forwardPort = null },
            // The picker goes: the core reads the pane's ports no more on its changes (#799).
            unfollow = conn::unfollowPorts, onForward = { port, typed ->
                if (forwardPort === target && linkQuestion == null) {
                    forwardPortFlow.choose(target, port, typed) { current(target) }
                    forwardPort = null
                }
            })
    }
    keyboardPaste?.let { asked ->
        fun end(): Boolean {
            if (keyboardPaste !== asked) return false
            keyboardPaste = null
            input.pasteAnswered()
            return true
        }
        // Asked about the pane it was typed into: once that pane takes no keys, the question ends unsent; so once its
        // plugin cannot run (#1220).
        if (asked.conn !== conn || asked.block !in keyboardPanes || !asked.conn.steady.takesInput(asked.block)) LaunchedEffect(asked) { end() }
        else VeloDialog(asked.title, { end() }, confirmText = "Paste", focusCancel = true, text = PasteRunsLinesText, onConfirm = {
            // Read again at the tap: the pane may have gone from the shown tab since the dialog was drawn.
            val live = asked.conn.state
            val shown = !paneInputPaused(live.status) && shownWindow(live)?.let { asked.block in keyboardPaneBlocks(it) } == true &&
                live.takesInput(asked.block)
            // A pane a notification opened takes keys only while that notification allows it, as typed keys do.
            if (end() && shown && app.active === asked.conn && notification?.canUsePane() != false) {
                input.sendPanePaste(asked.conn, asked.block, asked.text, confirmed = true)
            }
        })
    }
    transferring?.let { move ->
        val available = app.connectionOf(move.remote) === move.conn && app.removed != move.remote
        val destinations = if (available) transferDestinations(move.conn.steady, move.row.session, move.row.tab) else emptyList()
        TransferTabDialog(move.row.name, destinations, onDismiss = { transferring = null }) { to ->
            // Keep any refusal visible on the host that issued the request. Never retarget a newer connection.
            if (app.connectionOf(move.remote) === move.conn && app.removed != move.remote) {
                if (move.remote != activeRemote) notification?.leave?.invoke()
                app.activate(move.remote.url)
                move.conn.op("transferWindow", "session" to move.row.session, "window" to move.row.tab, "to" to to)
            }
            transferring = null
        }
    }
    renaming?.let { r ->
        when (val t = r.target) {
            // A remote's name is the phone's own: a blank one changes nothing, so it cannot be sent.
            is RenameTarget.OfRemote -> RenameDialog("Rename remote", r.text, allowEmpty = false,
                onRename = { app.renameRemote(t.id, it) }, onDismiss = { renaming = null })
            is RenameTarget.OfSession -> RenameDialog("Rename session", r.text, allowEmpty = true,
                onRename = { r.conn.op("renameSession", "session" to t.session, "label" to it) }, onDismiss = { renaming = null })
            is RenameTarget.OfTab -> RenameDialog("Rename Tab", r.text, allowEmpty = true,
                onRename = { r.conn.op("renameWindow", "session" to t.session, "window" to t.tab, "label" to it) }, onDismiss = { renaming = null })
            // An empty name gives the pane's naming back to its terminal (#665).
            is RenameTarget.OfPane -> RenameDialog("Rename Pane", r.text, allowEmpty = true,
                onRename = { r.conn.op("renameBlock", "session" to t.session, "block" to t.block, "label" to it) }, onDismiss = { renaming = null })
        }
    }
    // Both dialogs act on the sidebar's rows: a sidebar that covers the panes stays open behind them.
    if (adding) AddRemoteDialog(add = { label, url, route -> addRemote(label, url, route, pairing = true) }, onDismiss = { adding = false }, saved = app.saved, tailnetState = Tailnet.state)
    removing?.let { remote ->
        // Removing the remote drawn here empties the panes: that follows the rule of showing().
        val remove = if (remote == activeRemote) showing { app.removeRemote(remote.id) } else ({ app.removeRemote(remote.id) })
        RemoveRemoteDialog(remote, remove = remove, onDismiss = { removing = null })
    }
    // Over the sidebar that opened it; a remote removed meanwhile takes its panel with it.
    remoteDetailsFor?.let { asked ->
        val remote = app.saved.firstOrNull { it.id == asked.id }
        if (remote != null) RemoteDetailsPanel(app, remote, onDismiss = { remoteDetailsFor = null })
        else LaunchedEffect(asked) { remoteDetailsFor = null }
    }
    ErrorNoticeTimer(conn, heard)
    // Here and not in the notice, which goes after its time: the message stays until it is closed (#1304).
    wholeError?.let { ErrorDetailDialog(it) { wholeError = null } }
    BalanceNoticeTimer(conn, heard)
    // Beside the notice, wherever that is drawn: a move between the pane column and the sidebar does not start its wait
    // for the state again (#662).
    UndoCloseNoticeTimer(closeOffers, closeNotice, dismiss = ::dismissCloseNotice)
}

/**
 * A clipboard file's toast, beside the error notice wherever that is drawn. No timer: it stays until the send ends (#109).
 * A toast that only moved there, which [heard] knows, is no live region: it was read where it first showed (#195).
 * Where it [waits] behind newer notices in the pane column or the sidebar ([NoticeWait], #192, #240), one that comes back is not read again.
 */
@Composable
internal fun UploadToast(conn: HostConnection, heard: HeardNotices? = null, waits: Boolean = false, modifier: Modifier = Modifier) {
    conn.uploading?.let {
        val key = UploadToastKey(it)
        val wait = if (waits) rememberNoticeWait(heard, key) else null
        ToastSurface(it, modifier.waitsIn(wait), icon = Icons.Default.Upload, live = liveNotice(heard, key, wait))
    }
}

/** Entering a tab and revealing one of its panes are independent visits: changing splits
 * doesn't revisit the tab or a sibling that stayed visible. Resuming the workspace does. */
@Composable
internal fun ManualUnreadVisits(manual: ManualUnread, session: String, tab: String, panes: List<String>) {
    LifecycleResumeEffect(manual, session, tab) {
        manual.visit(UnreadTarget(session, tab))
        onPauseOrDispose { }
    }
    for (block in panes) key(block) {
        LifecycleResumeEffect(manual, session, tab) {
            manual.visit(UnreadTarget(session, tab, block))
            onPauseOrDispose { }
        }
    }
}

/** One showing of the upload toast ([HeardNotices]): its words. */
private data class UploadToastKey(val said: String)

// Where each part of the workspace goes in its row (WsBar*, WsClosed*, WsOpen* boards): the open sidebar, the pane
// column, and under the panes the caption and the key bar, [gap] apart. The fidelity scenes place their parts with these too.

/** The open sidebar's place in the workspace's row: the whole width beside the rail where it covers the panes, else its own width. */
/**
 * The caption of the shown tab ([PaneCaption]), composed apart from the [Workspace]: it reads the state with the
 * titles, so that a new title composes the caption again and not the workspace.
 */
@Composable
private fun ShownCaption(
    conn: HostConnection, connected: Boolean, host: String, modifier: Modifier, compact: Boolean, notification: PaneNotificationGate?,
    minimized: List<String>, local: String?, viewLocal: (String?) -> Unit, hidden: Boolean = false,
) {
    // Derived: a title that leaves the tab's row as it was (a tab named by its label) composes nothing again.
    val row by remember(conn) {
        derivedStateOf { conn.state.let { shownWindow(it)?.row(it, it.session.orEmpty(), true) } }
    }
    // The zoomed tab's minimap (#141). One `zoom` switches: the server focuses the pane, which ends the old zoom,
    // and zooms it in the same call, so the split tab is never shown between them. It holds no pane's name, so a
    // hidden pane's new title composes nothing; the open picker reads the names. The [minimized] panes it lists open
    // as the [local] view instead, with nothing sent ([chooseZoomed]).
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val paneMoveRules = LocalPaneMoveRules.current
    val zoom by remember(conn, connected, rtl, minimized, local, paneMoveRules) {
        derivedStateOf {
            conn.state.let { s ->
                shownWindow(s)?.let { w ->
                    zoomMap(w, rtl, minimized, local, rules = paneMoveRules) { block ->
                        conn.activityReadState.activity(w.paneRow(s, s.session.orEmpty(), block), connected).badge
                    }
                }
            }
        }
    }
    PaneCaption(row, connected, conn.activityReadState, host = host, modifier = modifier, compact = compact, hidden = hidden,
        zoom = if (hidden) null else zoom, paneName = { block -> conn.state.let { s -> shownWindow(s)?.let { zoomPaneName(s, it, block) }.orEmpty() } },
        paneResumes = { block -> conn.state.let { s -> shownWindow(s)?.let { zoomPaneResumeLine(s, it, block) } } },
        // A zoom moves the focus, so it leaves the pane a notification opened, as a tap on another pane does.
        onZoom = { block ->
            zoom?.let { map -> chooseZoomed(map, block, viewLocal) { notification?.leave?.invoke(); conn.op("zoom", "block" to it) } }
        })
}

/**
 * The minimized floating windows of [windowId] ([MinimizedPanes]), composed apart from [Workspace]: it reads the
 * state with the titles and [HostConnection.activityReadState] inside a derived state, so new titles or sibling
 * pane reports compose neither the workspace nor the capsules when the shown capsules do not change.
 */
@Composable
private fun ShownMinimizedPanes(
    viewLocal: (String) -> Unit, terminals: List<String>,
    conn: HostConnection,
    connected: Boolean,
    windowId: String,
    corner: CapsuleCorner,
    onMoveTo: (CapsuleCorner) -> Unit,
    haptics: Boolean,
    insets: CapsuleInsets,
    modifier: Modifier = Modifier,
) {
    val shown by remember(conn, connected, windowId) {
        derivedStateOf {
            val live = conn.state
            val tab = live.windows.firstOrNull { it.id == windowId }
            if (tab == null) emptyList() else capsules(live, tab, conn.activityReadState, connected)
        }
    }
    if (shown.isEmpty()) return
    MinimizedPanes(
        capsules = shown,
        viewLocal = { c -> if (c.block in terminals) ({ viewLocal(c.block) }) else null },
        enabled = connected,
        onShow = { c -> conn.state.session?.let { conn.showMinimized(it, windowId, c.block) } },
        corner = corner,
        onMoveTo = onMoveTo,
        haptics = haptics,
        insets = insets,
        modifier = modifier,
    )
}

/**
 * The workspace's row: the rail at the left edge ([railOnLeft]) or the right one, [gap] from what [content] lays out
 * beside it (the open sidebar, then the pane column). On the left: rail, gap, sidebar, panes, so that the sidebar
 * opens next to the rail's sidebar button whether it covers the panes or sits beside them, and a screen reader goes
 * from the rail to the sidebar to the panes (each a traversal group; on the right: sidebar, panes, rail). Left and
 * right are the screen's: the row itself is laid out left to right in either layout direction, and what it holds in
 * the layout direction it is in.
 *
 * The rail is composed in one place whichever side it is on, and only placed at the other edge when it moves: the
 * same rail moves, with what it remembers (the battery and the network it registered, its scroll, an open popover)
 * and a gesture in progress on it (a finger holding the wheel), as the panes beside it keep theirs.
 */
@Composable
internal fun WorkspaceRow(
    railOnLeft: Boolean, gap: Dp, modifier: Modifier, content: @Composable RowScope.() -> Unit, rail: @Composable () -> Unit,
) {
    val direction = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Layout({
            Box { CompositionLocalProvider(LocalLayoutDirection provides direction) { rail() } }
            Row { CompositionLocalProvider(LocalLayoutDirection provides direction) { content() } }
        }, modifier) { (railPart, rowPart), constraints ->
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val railPlaced = railPart.measure(loose)
            val space = gap.roundToPx()
            // The row takes the width the rail and the gap leave, as the rail's siblings in a row did.
            val rowWidth = (constraints.maxWidth - railPlaced.width - space).coerceAtLeast(0)
            val rowPlaced = rowPart.measure(loose.copy(minWidth = rowWidth, maxWidth = rowWidth))
            val width = constraints.constrainWidth(railPlaced.width + space + rowPlaced.width)
            val height = constraints.constrainHeight(maxOf(railPlaced.height, rowPlaced.height))
            layout(width, height) {
                // Left and right are the screen's: place, not placeRelative.
                if (railOnLeft) {
                    railPlaced.place(0, 0)
                    rowPlaced.place(railPlaced.width + space, 0)
                } else {
                    rowPlaced.place(0, 0)
                    railPlaced.place(rowPlaced.width + space, 0)
                }
            }
        }
    }
}

// The rail, the sidebar and the pane column are each one traversal group: a screen reader reads each whole, in the
// row's order, and does not go from a sidebar row to the caption at the same height and back.
@Composable
internal fun RowScope.sidebarSlot(place: SidebarPlace): Modifier =
    (if (place == SidebarPlace.Covers) Modifier.weight(1f).fillMaxHeight() else Modifier.width(VeloTheme.sizes.sidebar).fillMaxHeight())
        .semantics { isTraversalGroup = true }

/** The pane column (pane-area): the panes, the caption and the key bar, in what the sidebar and the rail leave. */
internal fun RowScope.paneColumnSlot(): Modifier = Modifier.testTag("pane-area").weight(1f).fillMaxHeight().semantics { isTraversalGroup = true }

/**
 * The least height the panes keep under the caption with the keyboard up (#232): the shortest pane a board draws
 * with a caption, the bar phone's landscape board's 122 dp (WsBar, which takes the keyboard for 180 dp and the
 * screen's margins for 4). The app's margins are wider, so on that phone even a 180 dp keyboard hides the caption.
 * Gboard there is about 249 dp, which left the pane 16 dp (50 in the compact style) with the caption.
 */
internal const val CaptionGivesWayBelowDp = 120f

/** How much more than [CaptionGivesWayBelowDp] the panes keep with the caption for a hidden one to come back. */
internal const val CaptionComesBackMarginDp = 8f

/**
 * Whether the caption under the panes gives way to them (#232): while [squeezed] (the keyboard up), when the
 * panes would keep less than [CaptionGivesWayBelowDp] with it. [pane] is the pane area's height now, [caption] the
 * room the caption takes with its gap, both in dp. While it [gaveWay] the pane area holds that room too: the caption
 * comes back only where the panes keep the least height with it, so showing it does not hide it again, and a few dp
 * more ([CaptionComesBackMarginDp]), so that a keyboard a little taller or shorter (a row of suggestions) does not
 * show and hide it each time.
 */
internal fun captionGivesWay(squeezed: Boolean, gaveWay: Boolean, pane: Float, caption: Float): Boolean =
    squeezed && if (gaveWay) pane - caption < CaptionGivesWayBelowDp + CaptionComesBackMarginDp else pane < CaptionGivesWayBelowDp

/**
 * Whether the caption gives way on a half-folded screen (#261), where the panes keep the hinge's height and the
 * caption and the key bar share what is under them: while [squeezed] (the keyboard up), when nothing is [left] over
 * under the panes with it, so that the key bar, measured after it, may be cut. Hidden, it comes back where what is
 * left over holds the [caption]'s room with its gap and [CaptionComesBackMarginDp] more, so that showing it leaves
 * the key bar whole and a row of suggestions does not show and hide it each time. In dp.
 */
internal fun captionGivesWayUnderHinge(squeezed: Boolean, gaveWay: Boolean, left: Float, caption: Float): Boolean =
    squeezed && if (gaveWay) left < caption + CaptionComesBackMarginDp else left <= 0f

/**
 * What the caption under the panes says to a screen reader (#260): the tab's title, which machine the keys go to and
 * the tab's name ("velo · build"), then the program its tile names ("Terminal"), or null for nothing. The zoomed
 * tab's tile draws one pane, as the caption's does. [window] is the shown tab of [state].
 */
internal fun captionWords(window: WindowInfo?, state: UiState, readState: ActivityReadState, connected: Boolean, host: String): String? {
    val row = window?.row(state, state.session.orEmpty(), true)
    val title = listOf(host, row?.name.orEmpty()).filter(String::isNotEmpty).joinToString(" · ")
    val activity = row?.let { readState.activity(it, connected) }
    val tile = if (row != null && activity != null) tabTile(row, activity).let { if (window.zoomed != null) it.copy(panes = 1) else it } else null
    return listOfNotNull(title.ifEmpty { null }, tile?.let { tabTileDescription(it, activity?.icon) }).joinToString(", ").ifEmpty { null }
}

/** The caption, unless it [gaveWay] to the panes ([captionGivesWay]): read here, so that a change composes this, not the workspace. */
@Composable
private fun CaptionPlace(gaveWay: () -> Boolean, caption: @Composable () -> Unit) {
    if (!gaveWay()) caption()
}

/** The caption's place: [gap] under the panes. */
internal fun captionSlot(gap: Dp): Modifier = Modifier.padding(top = gap)

/** The key bar's place: [gap] under the caption and [below] over what lies under it, across the pane column's whole width (#218). */
internal fun keyBarSlot(gap: Dp, below: Dp = 0.dp): Modifier = Modifier.padding(top = gap, bottom = below)

/**
 * Whether the in-window bar draws over the surface bar in its slot (#809): something [covered] the bar, hosting failed,
 * or the hosted bar has not reported its height yet. An appearance switch counts as a cover while it is [switching]
 * (#1116): the windows' pictures of the old look cannot hold the hosted bar's surface.
 */
internal fun surfaceBarCovered(covered: Boolean, hostingFailed: Boolean, hostedHeight: Int, switching: Boolean): Boolean =
    covered || hostingFailed || hostedHeight <= 0 || switching

/**
 * The backdrop over the surface bar's whole slot while an appearance switch lasts (#1116), between the hosted bar and
 * the in-window bar drawn over it. The hosted bar's view clears its rectangle of the window for its surface, so a fill
 * under it would be cleared too; drawn here, no pixel of the hosted bar, which changes colour on a time of its own,
 * shows beside the in-window bar's rounded strip.
 */
@Composable
internal fun BoxScope.SurfaceBarSwitchFill(switching: Boolean) {
    if (switching) Box(Modifier.matchParentSize().background(VeloTheme.colors.backdrop.surface))
}

/**
 * The room under the key bar beyond the screen's [outer] margin: in Compact style, the margin is a few
 * pixels, and the bar would touch the keyboard under it; it keeps [gapCompact] to it, as the panes keep
 * to the bar (#218). In the other style the margin is a whole gap already.
 */
internal fun keyBarClearance(compact: Boolean, outer: Dp, gapCompact: Dp): Dp =
    if (compact) (gapCompact - outer).coerceAtLeast(0.dp) else 0.dp

/** The gap between the workspace's parts and its outer margins, top and bottom ([outerY]) and at the sides ([outerX]), in dp. */
internal data class WorkspaceMargins(val gap: Dp, val outerY: Dp, val outerX: Dp)

/**
 * The workspace's [WorkspaceMargins] at [uiSize] on a screen of [density] px per dp: the pane style's gap, and for the
 * [compactStyle] a few whole pixels round the row, fewer at the sides of a window that is not [compactWindow] ([isCompact]).
 * The Keyboard settings judge the workspace's key bar with the same ones ([workspaceKeyBarWidth], #382).
 */
internal fun workspaceMargins(uiSize: UiSize, compactStyle: Boolean, compactWindow: Boolean, density: Float): WorkspaceMargins {
    val sizes = veloSizes(uiSize)
    val gap = if (compactStyle) sizes.gapCompact else sizes.gap
    val outerY = if (compactStyle) (sizes.compactOuterPx / density).dp else gap
    val outerX = if (compactStyle && !compactWindow) (sizes.compactWideSidePx / density).dp else outerY
    return WorkspaceMargins(gap, outerY, outerX)
}

/** True on the folded (cover) screen and on split-screen halves: the short side of the window is under 600dp. */
fun isCompact(widthDp: Float, heightDp: Float): Boolean = minOf(widthDp, heightDp) < 600f

/**
 * The least width the panes keep beside the open sidebar. At the terminal's text size 480dp holds
 * about 56 columns; with less, the server's terminal is resized to a column count programs wrap badly at.
 */
const val MinPanesBesideSidebarDp = 480f

/**
 * True when the open sidebar covers the panes instead of sitting beside them: the window is
 * [isCompact], or the width left for the panes would be under [MinPanesBesideSidebarDp]. The caller
 * passes the sidebar and rail widths and the margins [Workspace] really lays out: [gapDp] between
 * the sidebar and the panes (and the rail), [outerDp] on each side of the row.
 */
fun sidebarCoversPanes(widthDp: Float, heightDp: Float, sidebarDp: Float, railDp: Float, gapDp: Float, outerDp: Float): Boolean =
    isCompact(widthDp, heightDp) || widthDp - sidebarDp - railDp - 2 * gapDp - 2 * outerDp < MinPanesBesideSidebarDp

/**
 * The least width the panes keep beside a docked sidebar: the bar phone's pane column (309 at
 * Medium) and a little less, which programs are written for. The unfolded screen upright leaves 409.
 */
const val MinPanesDockedDp = 300f

/** Where the open sidebar goes: over the panes, which it hides, or beside them. */
enum class SidebarPlace { Covers, Beside }

/** The width the panes keep beside the sidebar: the window less the sidebar, the rail, a gap beside each and the outer margins. */
fun dockedPanesWidth(widthDp: Float, sidebarDp: Float, railDp: Float, gapDp: Float, outerDp: Float): Float =
    widthDp - sidebarDp - railDp - 2 * gapDp - 2 * outerDp

/**
 * Whether the user may dock the sidebar beside the panes (WsOpenDocked): where it would cover them
 * ([sidebarCoversPanes]) on a window that is not [isCompact], and the panes keep [MinPanesDockedDp]
 * beside it. That is the unfolded screen upright; the bar phone and the folded screen never dock.
 */
fun sidebarDockable(widthDp: Float, heightDp: Float, sidebarDp: Float, railDp: Float, gapDp: Float, outerDp: Float): Boolean =
    !isCompact(widthDp, heightDp) && sidebarCoversPanes(widthDp, heightDp, sidebarDp, railDp, gapDp, outerDp) &&
        dockedPanesWidth(widthDp, sidebarDp, railDp, gapDp, outerDp) >= MinPanesDockedDp

/**
 * Where the open sidebar goes: beside the panes where they keep [MinPanesBesideSidebarDp], or where
 * the user [docked] it and it is [sidebarDockable]; over them anywhere else.
 */
fun sidebarPlace(widthDp: Float, heightDp: Float, sidebarDp: Float, railDp: Float, gapDp: Float, outerDp: Float, docked: Boolean): SidebarPlace = when {
    !sidebarCoversPanes(widthDp, heightDp, sidebarDp, railDp, gapDp, outerDp) -> SidebarPlace.Beside
    docked && sidebarDockable(widthDp, heightDp, sidebarDp, railDp, gapDp, outerDp) -> SidebarPlace.Beside
    else -> SidebarPlace.Covers
}

const val ToggleSidebarCommand = "Toggle Sidebar"
const val MoveRailLeftCommand = "Move Rail to Left"
const val MoveRailRightCommand = "Move Rail to Right"
const val DockSidebarCommand = "Dock Sidebar Beside Panes"
const val UndockSidebarCommand = "Undock Sidebar"
/** The name of the sidebar's pin, an on/off switch: the same whether it is on or off. */
const val DockSidebarSwitch = "Dock Sidebar"

/** The palette's command that moves the rail ([railOnLeft]: where it is now): the move to the other side. */
fun moveRailCommand(railOnLeft: Boolean): String = if (railOnLeft) MoveRailRightCommand else MoveRailLeftCommand

/** What a screen reader hears after the user moved the rail ([onLeft]: the side it moved to, #338). */
internal fun railMovedNote(onLeft: Boolean): String = if (onLeft) "Rail moved to the left" else "Rail moved to the right"

/** One user move of the rail for its screen-reader note (#338): each move gets its own [id] so a new node announces it. */
private data class RailMoved(val id: Long, val onLeft: Boolean)

/** How long a temporary polite live-region note stays after a move is said (#316, #338). */
internal const val MOVED_NOTE_MS = 2_000L

/**
 * Where a screen reader hears the rail's new side after the user moved it (#338): a polite live region that is there
 * only while it has words, since one that comes is read, words or none. Read here, so that clearing the note composes
 * this and not [Workspace].
 */
@Composable
private fun RailMoveAnnouncement(move: () -> RailMoved?, onClear: () -> Unit) {
    val moved = move() ?: return
    LaunchedEffect(moved) {
        delay(MOVED_NOTE_MS)
        onClear()
    }
    DisposableEffect(Unit) { onDispose(onClear) }
    key(moved.id) {
        Box(Modifier.testTag("rail-moved-note").size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = railMovedNote(moved.onLeft)
        })
    }
}

/** The palette's docking command: only where the window can dock ([sidebarDockable]), the one that changes what is [docked]. */
fun dockCommand(dockable: Boolean, docked: Boolean): String? = when {
    !dockable -> null
    docked -> UndockSidebarCommand
    else -> DockSidebarCommand
}

/** The sidebar's pin (sidebar-dock): null where the window cannot dock ([sidebarDockable]) and no pin is drawn, else whether it is [docked]. */
fun dockSwitch(dockable: Boolean, docked: Boolean): Boolean? = if (dockable) docked else null

/**
 * Docks the sidebar beside the panes or undocks it, for the palette's command ([dockCommand]) and the
 * sidebar's pin alike: [save]s the other choice than [docked] and says whether the sidebar is open after.
 * Docking shows it beside the panes at once; undocking closes it rather than leave it over them.
 */
fun toggleSidebarDock(docked: Boolean, save: (Boolean) -> Unit): Boolean = (!docked).also(save)

/** Whether the window can dock the sidebar ([sidebarDockable]) and where the open sidebar goes ([sidebarPlace]). */
internal data class SidebarFit(val dockable: Boolean, val place: SidebarPlace)

/** [SidebarFit] for this window at the current sizes, with [gap] beside the sidebar and [outerX] at the window's sides. */
@Composable
internal fun sidebarFit(docked: Boolean, gap: Dp, outerX: Dp): SidebarFit {
    val config = LocalConfiguration.current
    val sizes = VeloTheme.sizes
    val w = config.screenWidthDp.toFloat()
    val h = config.screenHeightDp.toFloat()
    return SidebarFit(
        dockable = sidebarDockable(w, h, sizes.sidebar.value, sizes.rail.value, gap.value, outerX.value),
        place = sidebarPlace(w, h, sizes.sidebar.value, sizes.rail.value, gap.value, outerX.value, docked),
    )
}

/**
 * Palette commands that leave the sidebar that covers the panes open: the toggle itself, docking
 * it (it moves beside the panes), moving the rail (the sidebar moves with it, in sight) and the
 * commands that open a dialog about one of the sidebar's rows (a remote, a session or a tab).
 */
val SidebarKeepingCommands = setOf(ToggleSidebarCommand, DockSidebarCommand, MoveRailLeftCommand, MoveRailRightCommand, AddRemoteCommand, RemoveRemoteCommand, RenameSessionCommand, RenameTabCommand)

/** [commands] with [close] run after each one not in [SidebarKeepingCommands]: what they change is behind the sidebar that covers the panes. */
fun closingSidebarAfter(commands: List<PaletteCommand>, close: () -> Unit): List<PaletteCommand> =
    commands.map { c -> if (c.title in SidebarKeepingCommands) c else c.copy(run = { c.run(); close() }) }

/**
 * Asks the home screen app to pin a shortcut to [session] of [remote], or to its tab [row] (#545), named as the
 * sidebar names them ([shortcutLabels]).
 */
private fun pinHomeShortcut(context: android.content.Context, app: AppController, remote: Remote, session: String, row: TabRow?) {
    val conn = app.connectionOf(remote)
    val sessionName = conn?.state?.sessions?.firstOrNull { it.id == session }?.label?.ifEmpty { null } ?: "Session"
    val labels = shortcutLabels(remote.label.ifEmpty { "Remote" }, sessionName, row?.name)
    pinShortcut(context, conn, ShortcutTarget(remote.id, session, row?.tab), labels)
}

/**
 * Asks the home screen app to pin a shortcut that opens a new tab on [remote] (#671), in [session] or, with none, where
 * New Tab would, named as the sidebar names them ([newTabShortcut]).
 */
private fun pinNewTabShortcut(context: android.content.Context, app: AppController, remote: Remote, session: String?) {
    val conn = app.connectionOf(remote)
    val (target, labels) = newTabShortcut(remote, session, conn?.state)
    pinShortcut(context, conn, target, labels)
}

/** Pins [target] with [labels]; when nothing was asked, says why on [conn]. */
private fun pinShortcut(context: android.content.Context, conn: HostConnection?, target: ShortcutTarget, labels: ShortcutLabels) {
    if (HomeShortcuts.pin(context, NativeShortcutRules, target, labels)) return
    // Nothing was asked: the home screen app that pins may have gone since the menu opened. Said as a menu's notice is.
    conn?.error = if (HomeShortcuts.supported(context)) "The home screen did not take the shortcut." else "$NoHomeShortcutNote."
}
