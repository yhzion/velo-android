package io.github.yhzion.velo.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import io.github.yhzion.velo.ComposerFailure
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.MenuItem as VeloMenuItem
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.saidBy
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Where a draft goes. [label] names that pane for the user ([composerTargetLabel]), as it was when Compose opened. */
internal class ComposerTarget(val conn: HostConnection, val session: String, val block: String, val epoch: Long, val label: String)

/**
 * Compose while it is open: where its draft goes, the draft, and the scope its picked files are read in. The controller
 * holds it ([io.github.yhzion.velo.AppController.composing]), not the screens: Android makes the activity again for a
 * change such as the system font size, and the new one shows the draft as it was (#1312). Nothing of it is saved, so
 * it goes with the process, as the connection it is for does.
 */
internal class OpenComposer(val target: ComposerTarget) {
    val draft = ComposerDraft()
    val reads: CoroutineScope = MainScope()
}

/** How long the dialog shows the check and "Sent" after a confirmed send, before it closes by itself. */
internal const val SENT_SHOWN_MS = 900L

/** The name and size [uri]'s provider announces, or an error saying which it did not give. */
private fun ContentResolver.documentName(uri: Uri): Pair<String, Long?> {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Choose a document from the file picker.")
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    val (name, size) = query(uri, columns, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE)
        val size = if (sizeColumn < 0 || cursor.isNull(sizeColumn)) null else cursor.getLong(sizeColumn)
        val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) ?: return@use null
        name to size
    } ?: throw IOException("The file provider did not return a name.")
    if (!usableAttachmentName(name)) throw IOException("Choose a file with a valid name (up to 255 bytes).")
    return name to size
}

private fun ContentResolver.readDocument(uri: Uri, size: Long?): ByteArray =
    openInputStream(uri)?.use { readComposerBytes(it, size) } ?: throw IOException("Could not open the selected file.")

/** The document [uri] as an attachment. [onName], on the reading thread, hears its name before its bytes are read. */
internal fun ContentResolver.loadDocument(uri: Uri, onName: (String) -> Unit = {}): ComposerAttachment {
    val (name, size) = documentName(uri)
    onName(name)
    return ComposerAttachment(name, readDocument(uri, size))
}

/**
 * The pane menu's Compose dialog: the draft, the attach control, and two sends — Send and, in the title's
 * row, Send and submit, which also presses Return. A confirmed send puts the check and "Sent" where Send
 * was for [SENT_SHOWN_MS], then the dialog closes; a failed one stays with its error. Closing a draft that
 * holds text or a file asks first. A window too short for the dialog scrolls the title and the draft; the
 * buttons' row is fixed under the scroll, so Cancel and Send stay on the screen in any window.
 */
@Composable
internal fun ComposerDialog(
    target: ComposerTarget, notificationPending: Boolean, isCurrent: () -> Boolean, onClose: () -> Unit,
    /** The photo library's picker. A test puts the document picker AndroidX uses where a device has no photo picker. */
    photoPicker: ActivityResultContract<PickVisualMediaRequest, Uri?> = ActivityResultContracts.PickVisualMedia(),
    /** The draft, and where its files are read: an [OpenComposer]'s, which outlive this dialog's activity. */
    draft: ComposerDraft = remember(target) { ComposerDraft() },
    reads: CoroutineScope = rememberCoroutineScope(),
) {
    val fieldFocus = remember { FocusRequester() }
    val context = LocalContext.current.applicationContext
    val current = isCurrent()
    if (!current) SideEffect { draft.invalidate() }
    val editable = draft.editable && current
    // The field keeps its cursor and what a keyboard is composing; the draft has the text, which it also clears.
    var field by remember(draft) { mutableStateOf(TextFieldValue(draft.text, draft.selection)) }
    val main = remember { Handler(Looper.getMainLooper()) }
    fun picked(uri: Uri?) {
        if (!isCurrent()) draft.invalidate()
        if (uri == null || !draft.editable) {
            draft.loading = false
        } else {
            // Read on selection, never as a side effect of Send. Cancel/disposal cannot dispatch a late result.
            draft.loading = true
            // Set on main only. A read that has not returned after READ_LIMIT_MS ends as unreadable whether or not
            // it ever returns, and its late result is dropped: the row would hold Send off for good.
            var settled = false
            fun settle(result: Result<ComposerAttachment>?) {
                if (settled) return
                settled = true
                draft.pendingName = null
                draft.loading = false
                if (!draft.editable) return
                val failure = result?.exceptionOrNull()
                if (result == null || failure != null) draft.loadError = failure?.localizedMessage ?: "Could not read the file."
                else {
                    if (!isCurrent()) draft.invalidate()
                    draft.removeLoadError()
                    draft.attach(result.getOrThrow())
                }
            }
            lateinit var reader: Job
            reader = reads.launch(start = CoroutineStart.LAZY) {
                val limit = Runnable {
                    settle(null)
                    reader.cancel()
                }
                main.postDelayed(limit, READ_LIMIT_MS)
                val result = try {
                    Result.success(withContext(Dispatchers.Main.immediate) { runInterruptible(Dispatchers.IO) {
                        context.contentResolver.loadDocument(uri) { name -> main.post { if (!settled) draft.pendingName = name } }
                    } })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    main.removeCallbacks(limit)
                }
                settle(result)
            }
            reader.start()
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::picked)
    // AndroidX falls back to Open Document on devices without a system photo picker.
    val photos = rememberLauncherForActivityResult(photoPicker, ::picked)
    fun attach(action: AttachAction) {
        if (!isCurrent()) return
        if (action == AttachAction.Remove) return draft.removeLoadError()
        if (draft.editable && !draft.loading) {
            draft.loading = true
            try {
                if (action == AttachAction.Image) photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                else files.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                draft.loading = false
                draft.loadError = "No document picker is available."
            }
        }
    }
    // The scrim, Back and Cancel: a draft that has something in it asks first (ComposerDraft.requestClose).
    fun dismiss() { if (draft.requestClose()) onClose() }
    fun discard() { if (draft.discard()) onClose() }
    fun copy() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Velo", draft.text))
    }
    fun send(submit: Boolean) {
        if (!draft.beginSend(isCurrent())) return
        target.conn.sendComposer(target.session, target.block, draft.text, draft.attachments, target.epoch, submit, draft::finish)
    }
    // Send leaves the text in the pane for the person to read before it runs. Send and submit
    // presses Return after it (#797), so a long prompt is not left half sent to submit by hand.
    fun sendOnly() = send(submit = false)
    fun sendAndSubmit() = send(submit = true)
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(draft.sent) {
        if (draft.sent) { delay(SENT_SHOWN_MS); close() }
    }
    val s = VeloTheme.sizes
    // A dialog as DialogSurface lays one out; its own, because the confirming button's place also holds the Sent mark.
    OverlayHost(::dismiss) {
        // Asked in the overlay's own window, once the field is there: an activity made again draws this window later
        // than the dialog's own effects run, and the field would be left without the keys (#1312).
        LaunchedEffect(Unit) { fieldFocus.requestFocus() }
        OverlaySurface(Modifier.align(Alignment.Center).padding(s.overlayMargin).width(s.dialogWidth)) {
            Column(Modifier.padding(s.overlayPadding), verticalArrangement = Arrangement.spacedBy(s.overlayPadding)) {
                // The title and the draft scroll when the window is short: they shrink to the space left above
                // the buttons' row instead of pushing it off the screen (#797's third review).
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(s.overlayPadding)) {
                    // The title's row holds the action that submits, a full button above Send: a tap where Send has
                    // always been must not run the draft (#797's reviews). The row keeps the action's place in every
                    // state, so neither the title nor the dialog moves when the action goes (#1378). Where both do not
                    // fit, as at a large font size, the action goes under the title, which would break inside its word
                    // else (#1371).
                    var place by remember { mutableStateOf(DpSize.Zero) }
                    val density = LocalDensity.current
                    FlowRow(Modifier.fillMaxWidth().heightIn(min = s.control), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(s.menuPadding, Alignment.CenterVertically), itemVerticalAlignment = Alignment.CenterVertically) {
                        Text("Compose", Modifier.padding(horizontal = s.menuPadding).semantics { heading() },
                            style = VeloTheme.type.overlayTitle, color = VeloTheme.surface.text)
                        if (!draft.discarding && !draft.sent && !draft.copyable) VeloButton(
                            if (draft.sending) "Sending…" else "Send and submit", ::sendAndSubmit,
                            Modifier.onSizeChanged { if (!draft.sending) place = with(density) { DpSize(it.width.toDp(), it.height.toDp()) } }
                                .then(if (draft.sending) Modifier.widthIn(min = place.width) else Modifier),
                            enabled = current && draft.ready)
                        else Spacer(Modifier.size(place))
                    }
                    // The scroll gives this area its content's height, or, in a short window, the space left.
                    Column(verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                        Text(target.label, style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
                        if (notificationPending) Text("The notification will open when you send or close this draft.",
                            style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
                        OutlinedTextField(if (field.text == draft.text) field else field.copy(text = draft.text), {
                            // A draft that cannot change can still be selected from.
                            if (it.text == draft.text || draft.editable && isCurrent()) {
                                field = it
                                draft.text = it.text
                                draft.selection = it.selection
                            }
                        }, readOnly = !editable,
                            // Named by its label: a description of the same word was said with it (#174).
                            modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                            minLines = 2, maxLines = 5, label = { Text("Draft") }, textStyle = VeloTheme.type.body)
                        draft.problem(current)?.let {
                            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = VeloTheme.surface.danger, style = VeloTheme.type.caption)
                        }
                        AttachControl(draft, enabled = editable && !draft.loading, ::attach)
                    }
                }
                // The buttons' row is outside the scroll, fixed under it: in the lowest window Cancel and Send
                // are on screen whole from the first frame, so Send alone stays reachable, not only the
                // submitting action in the title's row (#797's third review).
                if (draft.discarding) Column(verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                    Text("Discard this draft?", Modifier.padding(horizontal = s.menuPadding).semantics { liveRegion = LiveRegionMode.Polite },
                        style = VeloTheme.type.bodyStrong, color = VeloTheme.surface.text)
                    // One height for both buttons, as in DialogSurface: one wrapped label does not leave the other short.
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                        VeloButton("Keep", draft::keep, Modifier.weight(1f).fillMaxHeight())
                        VeloButton("Discard", ::discard, Modifier.weight(1f).fillMaxHeight(), ButtonKind.Destructive)
                    }
                } else Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                    // Close and Send share the row in halves, as they always have: a tap where Send has always
                    // been must not submit the draft (#797's reviews).
                    VeloButton(if (draft.sent || draft.mayHaveWritten || draft.stale) "Close" else "Cancel", ::dismiss,
                        Modifier.weight(1f).fillMaxHeight(), enabled = !draft.sending)
                    when {
                        draft.sent -> SentMark(Modifier.weight(1f).fillMaxHeight())
                        // A stale draft can never be sent: the way to keep it is to copy it.
                        draft.copyable -> VeloButton("Copy draft", ::copy, Modifier.weight(1f).fillMaxHeight(), ButtonKind.Primary)
                        // One primary button at most, and Send keeps it: Send and submit is glass in the header.
                        else -> VeloButton(if (draft.sending) "Sending…" else "Send", ::sendOnly,
                            Modifier.weight(1f).fillMaxHeight(), ButtonKind.Primary, current && draft.ready)
                    }
                }
            }
        }
    }
}

/**
 * The draft's attachments, one row each with its name and its own Remove, then "Attach…".
 * A tap on "Attach…" offers the photo library or files. Each selection is added after the others.
 * A picked file has a row of its own while it is read (#1057), so what is still loading is seen, and Send stays off.
 */
@Composable
internal fun AttachControl(draft: ComposerDraft, enabled: Boolean, onAction: (AttachAction) -> Unit) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    var menu by remember { mutableStateOf(false) }
    val color = if (enabled) c.onGlass else c.disabled
    Column(verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
        for (file in draft.attachments) {
            val description = "Attachment ${file.name}"
            Row(
                Modifier.fillMaxWidth().glass().heightIn(min = s.control).padding(start = s.rowPadding)
                    .semantics(mergeDescendants = true) { contentDescription = description },
                horizontalArrangement = Arrangement.spacedBy(s.rowGap), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(s.iconSmall), tint = color)
                Text(file.name, Modifier.weight(1f).saidBy(description), style = VeloTheme.type.bodyStrong,
                    color = color, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                RowIconButton(Icons.Default.Close, "Remove ${file.name}", { draft.removeAttachment(file) }, enabled = enabled)
            }
        }
        if (draft.loading) {
            val description = draft.pendingName?.let { "Loading $it" } ?: "Loading…"
            Row(
                Modifier.fillMaxWidth().glass().heightIn(min = s.control).padding(horizontal = s.rowPadding)
                    .semantics(mergeDescendants = true) { contentDescription = description; liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(s.rowGap), verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(s.iconSmall), color = c.secondary, strokeWidth = s.edge)
                Text(draft.pendingName?.let { "Loading $it…" } ?: "Loading…", Modifier.weight(1f).saidBy(description),
                    style = VeloTheme.type.bodyStrong, color = c.onGlass, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box {
            Row(
                Modifier.fillMaxWidth().glass().clickable(enabled = enabled, role = Role.Button) { menu = true }
                    .heightIn(min = s.control).padding(horizontal = s.rowPadding),
                horizontalArrangement = Arrangement.spacedBy(s.rowGap), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.AttachFile, null, Modifier.size(s.iconSmall), tint = color)
                Text("Attach…", Modifier.weight(1f), style = VeloTheme.type.bodyStrong,
                    color = color, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            }
            VeloMenu(menu && enabled, onDismissRequest = { menu = false }) {
                for (item in attachMenu(draft.removable)) {
                    VeloMenuItem(item.label, { menu = false; onAction(item.action) }, icon = when (item.action) {
                        AttachAction.Image -> Icons.Default.Image
                        AttachAction.File -> Icons.AutoMirrored.Filled.InsertDriveFile
                        AttachAction.Remove -> Icons.Default.Close
                    })
                }
            }
        }
    }
}

/** The confirmation in the Send button's place: the check in the Ok colour and "Sent", announced once. */
@Composable
private fun SentMark(modifier: Modifier = Modifier) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    Row(
        modifier.heightIn(min = s.control).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(s.menuPadding, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Check, null, Modifier.size(s.iconSmall), tint = c.ok)
        Text("Sent", style = VeloTheme.type.bodyStrong, color = c.text, maxLines = 1, softWrap = false)
    }
}

/**
 * What a palette insert needs of its connection, on main: the upload notice it holds while it
 * runs ([HostConnection.uploading] and its owner), the error notice, and the send.
 */
internal interface InsertHost {
    /** Another send or upload holds the connection: an insert is refused. */
    val busy: Boolean
    var uploading: String?
    var uploadOwner: Any?
    var error: String?
    /** [HostConnection.sendComposer] to the insert's pane; [done] runs once on main. */
    fun send(text: String, files: List<ComposerAttachment>, done: (ComposerFailure?) -> Unit): Boolean
}

/** [target]'s connection as an [InsertHost], sending to [target]'s pane. */
private class TargetInsertHost(private val target: ComposerTarget) : InsertHost {
    private val conn = target.conn
    override val busy get() = conn.uploading != null || conn.composerRunning
    override var uploading by conn::uploading
    override var uploadOwner by conn::uploadOwner
    override var error by conn::error
    override fun send(text: String, files: List<ComposerAttachment>, done: (ComposerFailure?) -> Unit) =
        conn.sendComposer(target.session, target.block, text, files, target.epoch, submit = false, done)
}

/** Insert File… and Insert Photo… of the palette (#656): the document [uri] goes to [target]'s pane, read by [resolver]. */
internal fun insertDocument(resolver: ContentResolver, target: ComposerTarget, uri: Uri) =
    insertDocument(TargetInsertHost(target), { resolver.loadDocument(uri) })

/**
 * Sends what [read] returns to [host]'s pane as a draft of that one file and no text, so the
 * server types its path there; no draft opens. Main thread. The upload notice shows from the
 * read to the end of the send. [read] runs on a worker thread; when it has not returned after
 * [READ_LIMIT_MS], the notice ends on [main] with "Could not read the file." whether or not it
 * ever returns, and its late result is dropped. A failed read shows its own message in the error
 * notice; a failed send shows it with the file named. A notice taken away meanwhile (the
 * connection was destroyed) makes the remaining steps do nothing.
 */
internal fun insertDocument(host: InsertHost, read: () -> ComposerAttachment, main: Handler = Handler(Looper.getMainLooper())) {
    if (host.busy) {
        host.error = "Another send is still in progress."
        return
    }
    val owner = Any()
    host.uploadOwner = owner
    host.uploading = "Uploading file…"
    fun end(error: String?) {
        if (host.uploadOwner !== owner) return
        host.uploadOwner = null
        host.uploading = null
        if (error != null) host.error = error
    }
    // Set and read on main only.
    var delivered = false
    fun deliver(result: Result<ComposerAttachment>) {
        if (delivered) return
        delivered = true
        if (host.uploadOwner !== owner) return
        result.fold(
            onSuccess = { file ->
                host.uploading = "Uploading ${file.name}…"
                sendInsert(file, host::send, ::end)
            },
            onFailure = { e -> end(e.localizedMessage ?: INSERT_UNREADABLE) },
        )
    }
    // A read that never returns would hold the notice, and refuse every later paste and insert, for good.
    val limit = Runnable { deliver(Result.failure(IOException(INSERT_UNREADABLE))) }
    main.postDelayed(limit, READ_LIMIT_MS)
    Thread({
        // Only the read runs here; the result goes back to main, which owns the connection.
        val result = try {
            Result.success(read())
        } catch (e: Exception) {
            Result.failure(e)
        }
        main.post {
            main.removeCallbacks(limit)
            deliver(result)
        }
    }, "insert-file").start()
}

private const val INSERT_UNREADABLE = "Could not read the file."

/** What an insert sends through [send]: [file] alone and no text. [ended] gets the error to show, the file named, or null. */
internal fun sendInsert(file: ComposerAttachment, send: (String, List<ComposerAttachment>, (ComposerFailure?) -> Unit) -> Boolean, ended: (String?) -> Unit) {
    send("", listOf(file)) { failure -> ended(failure?.let { failureOf(file, it).message }) }
}
