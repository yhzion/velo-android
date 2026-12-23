package io.github.yhzion.velo.ui

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.RetainedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.VeloTextField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

private const val limits = "One file or folder, up to 256 items and 8 MiB in all."

private val answerJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class RexSent(val path: String? = null)

/** The folder a sent item is reported in: the one the server's answer confirms, else the folder as typed. */
internal fun sentFolder(answer: String, typed: String): String {
    // The core confirms an absolute path. Anything else is no confirmation.
    val path = runCatching { answerJson.decodeFromString<RexSent>(answer).path }.getOrNull()
        ?.takeIf { it.startsWith('/') } ?: return typed
    return path.substringBeforeLast('/').ifEmpty { "/" }
}

/** Why a send folder is refused, as its field says it in place of its label; null when it may be used (an empty folder is not yet an error). */
internal fun sendFolderProblem(folder: String): String? {
    if (folder.isEmpty()) return null
    if (!folder.startsWith('/')) return "Enter an absolute folder path."
    if (folder.any { it.isISOControl() }) return "Remove control characters from the folder path."
    if (folder.toByteArray().size > 4096) return "The folder path is too long."
    if (folder != "/" && folder.endsWith('/')) return "Omit the trailing slash."
    return null
}

@Composable
internal fun SendPanel(panel: RexPanel, back: () -> Unit) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = retainedScope()
    val action = retainedRexAction(panel)
    var archive by retain { mutableStateOf<ShellArchive?>(null) }
    var reading by retain { mutableStateOf(false) }
    var folder by retain { mutableStateOf("") }
    var replace by retain { mutableStateOf(false) }
    val replaced = scopeReplaced(panel)
    val safe = panel.conn.steady.canUploadToShellFolder
    // A picker's answer belongs to the screen and the session it was opened for.
    val disposed = retain { java.util.concurrent.atomic.AtomicBoolean() }
    RetainedEffect(panel) { onRetire { disposed.set(true) } }
    // A scope replaced while this dialog is open ends its work: the item and any approval go, and the
    // page's first line says why. Nothing is left under it.
    fun scopeGone() {
        panel.replaced.value = true
        archive = null
        replace = false
        action.message = null
    }
    // Found on return from the background, not only by a tap: the same ends the work.
    LaunchedEffect(replaced) { if (replaced) scopeGone() }

    fun openPicker(launch: () -> Unit) {
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            action.message = "No document picker is available."
        }
    }

    fun pick(uri: Uri?, tree: Boolean) {
        if (uri == null || disposed.get()) return
        // The answer belongs to the scope its picker was opened on. A scope that was replaced, or a
        // session that went away meanwhile, is named and nothing of the item is read for it: a picker's
        // own pause changes no scope, so an answer that comes back to the same one is delivered.
        if (!panel.usable()) {
            scopeGone(); return
        }
        if (reading || action.running) return
        archive = null
        reading = true
        replace = false
        action.message = null
        scope.launch {
            try {
                val picked = withContext(Dispatchers.IO) {
                    val (name, root) = resolver.uploadRoot(uri, tree)
                    archiveUpload(name, root) { ensureActive() }
                }
                // A read can outlast the scope it was chosen in: that scope gets the failure, not the item.
                if (panel.usable()) archive = picked else scopeGone()
            } catch (e: CancellationException) {
                // The panel going away, not a failure to name.
                throw e
            } catch (_: IOException) {
                if (panel.usable()) action.message =
                    "Velo couldn't read that item. Check its name and size." else scopeGone()
            } catch (_: SecurityException) {
                if (panel.usable()) action.message = "Velo can't access that item. Choose it again." else scopeGone()
            } catch (_: RuntimeException) {
                // The item's provider stopped while it was asked for the item.
                if (panel.usable()) action.message =
                    "Velo couldn't read that item: its document provider stopped. Choose it again."
                else scopeGone()
            } finally {
                reading = false
            }
        }
    }

    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pick(it, false) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { pick(it, true) }
    val item = archive
    val folderProblem = sendFolderProblem(folder)
    val valid = folder.isNotEmpty() && folderProblem == null
    VeloDialog(
        "Send to Remote", back, if (action.running) "Stop" else if (replace) "Replace" else "Send", {
            if (action.running) action.stop("Stopped. Check the remote before trying again.")
            else if (!panel.usable()) scopeGone()
            else if (item != null && valid && (safe || replace)) {
                action.start("send", item.bytes, args = {
                    put("path", folder); put("name", item.name); put("entries", item.entries); put(
                    "size",
                    item.size
                ); put("replace", replace)
                }) { answer ->
                    if (answer != null) {
                        // The path as typed can be a link that points elsewhere by now: the answer names
                        // the folder the item was confirmed in.
                        action.message = "Sent ${item.name} to ${sentFolder(answer, folder)}."
                        archive = null
                        replace = false
                    } else if (!panel.usable()) scopeGone()
                }
            }
        }, text = panel.target, cancelText = "Back", focusCancel = true, destructive = replace || action.running,
        confirmEnabled = action.running || (!replaced && item != null && valid && !reading && (safe || replace))
    ) {
        if (replaced) BlockNote(rexFailure("TargetChanged"))
        if (!action.running) {
            // The two choices are buttons: they are the step a person takes first, and Send waits for it. Side by
            // side where both names keep one line, one under the other on a narrower dialog. Side by side, both
            // stay in view above the field while the keyboard is open on the cover display in landscape.
            SendChoices(
                enabled = !reading && !replaced,
                onFile = { openPicker { file.launch(arrayOf("*/*")) } },
                onFolder = { openPicker { tree.launch(null) } },
            )
            if (reading) BlockNote("Reading…")
            if (item != null) BlockNote("${item.name} · ${item.entries} items · ${item.size} bytes")
            // Send waits for an item, a folder and, on a server that cannot promise a new name, an approval. The
            // line names what is missing, above the field: with the keyboard open, that is the part of the
            // dialog that stays in view. A folder that is refused is named by the field, in place of its label.
            if (!reading && !replaced) when {
                item == null && folder.isEmpty() -> BlockNote("Choose a file or folder, then enter the remote folder.")
                item == null -> BlockNote("Choose a file or folder to send.")
                folder.isEmpty() -> BlockNote("Enter the remote folder to send to.")
                valid && !safe && !replace -> BlockNote("Allow replacement before you send.")
            }
            // The field shows no example path: on the phone it read as a value already typed, beside a disabled Send.
            VeloTextField(
                folder,
                {
                    folder = it
                    if (panel.usable() && !replaced) {
                        replace = false
                        action.message = null
                    } else scopeGone()
                },
                label = "Remote folder",
                // A folder that is refused is named by the field, in place of its label. A page whose scope was
                // replaced takes no fix: there the field keeps its name.
                error = if (replaced) null else folderProblem,
                errorAsLabel = true,
                // What is typed on a replaced page could not be sent: the field takes none.
                enabled = !replaced,
                tagPrefix = "send-folder"
            )
            if (item != null && valid) {
                BlockNote("Destination: ${folder.trimEnd('/')}/${item.name}")
                if (!safe) BlockNote("This server can't guarantee a new name. Only continue if it may replace existing files.")
                BlockItem(
                    if (replace) "Don't replace files" else "Allow replacement…",
                    { replace = !replace },
                    enabled = !replaced,
                    destructive = !replace,
                    note = if (replace) "Matching files will be replaced." else "Existing files are protected."
                )
            }
            BlockNote(limits)
        } else if (!replaced) BlockNote("Sending ${item?.name} to $folder…")
        action.message?.takeIf { !replaced }?.let { BlockNote(it) }
    }
}

/** The two ways to choose a send item: side by side where both names keep one line, one under the other otherwise. */
@Composable
internal fun SendChoices(
    enabled: Boolean, onFile: () -> Unit, onFolder: () -> Unit, modifier: Modifier = Modifier,
) {
    val choices = listOf("Choose file…" to onFile, "Choose folder…" to onFolder)
    BoxWithConstraints(modifier) {
        // Both names are measured in the font the phone shows, as a button's words are drawn. Side by side takes
        // each button's side padding twice and the gap. Each edge rounds to pixels as the button and the row round
        // it: a width in dp alone read the Fold8 in landscape as too narrow, and a rounded sum in dp left a label
        // a pixel or two short of its box.
        val style = VeloTheme.type.body.copy(fontWeight = FontWeight.Medium)
        val measurer = rememberTextMeasurer()
        val widest = remember(measurer, style) { choices.maxOf { measurer.measure(it.first, style).size.width } }
        val pad = with(LocalDensity.current) { VeloTheme.space.s20.roundToPx() }
        val gap = with(LocalDensity.current) { VeloTheme.sizes.gap.roundToPx() }
        val needed = widest * 2 + pad * 4 + gap
        if (constraints.maxWidth >= needed) Row(horizontalArrangement = Arrangement.spacedBy(VeloTheme.sizes.gap)) {
            for ((label, open) in choices) VeloButton(label, open, Modifier.weight(1f), enabled = enabled)
        } else Column(verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.gap)) {
            for ((label, open) in choices) VeloButton(label, open, Modifier.fillMaxWidth(), enabled = enabled)
        }
    }
}

/** Why a receive path is refused, as its field says it in place of its label; null when it may be used (an empty path is not yet an error). */
internal fun receiveProblem(path: String): String? {
    if (path.isEmpty()) return null
    if (!(path.startsWith('/') || path == "~" || path.startsWith("~/"))) return "Start with / or ~/."
    if (path.any { it.isISOControl() }) return "Remove control characters from the path."
    if (path.toByteArray().size > 4096) return "The path is too long."
    if (path == "/") return "Add the name of a file or folder after the slash."
    if (path == "~" || path == "~/") return "Add the name of a file or folder in your home."
    if (path.endsWith('/')) return "Omit the trailing slash."
    if (path.any { it in "*?[\\" }) return "Remove * ? [ or \\ from the path."
    if (path.split('/').any { it == "." || it == ".." }) return "Remove the . or .. steps from the path."
    val name = path.substringAfterLast('/')
    if (name.isBlank()) return "Enter a file or folder name at the end of the path."
    if (name.length > 255 || name.encodeToByteArray().size > 255) return "The file or folder name is too long."
    return null
}

/** One remote path, as a receive names it: from the root or home, no pattern, no `.` or `..` step
 * the server would resolve somewhere else, and a usable name at its end. */
internal fun receivePath(path: String) = path.isNotEmpty() && receiveProblem(path) == null

/** What one pass of a save hands the provider at a time. */
private const val saveChunk = 32 * 1024

/**
 * Writes the archive [file] into the document at [uri], truncating what the document held, in
 * one pass. [interrupted] is asked between chunks: an interruption, and any provider failure,
 * takes the half-written document back when its provider allows it, then rethrows for the panel
 * to name — a partial save is a failed save, and the archive is kept for another try. A document
 * that was never opened keeps whatever it had.
 */
internal fun saveArchive(resolver: ContentResolver, uri: Uri, file: File, interrupted: () -> Unit) {
    var opened = false
    try {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException()
        opened = true
        output.use {
            file.inputStream().use { input ->
                val chunk = ByteArray(saveChunk)
                while (true) {
                    interrupted()
                    val read = input.read(chunk)
                    if (read < 0) break
                    output.write(chunk, 0, read)
                }
            }
        }
    } catch (e: Exception) {
        if (opened) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        throw e
    }
}

/**
 * Takes back a document that a save's picker made for a save that cannot happen, while it is empty. A
 * document that holds bytes, or whose size its provider does not say, is left as it is. A provider can be
 * slow to answer, so this waits off the main thread, and it ends although the page that asked goes meanwhile.
 */
internal suspend fun retractEmptyDocument(resolver: ContentResolver, uri: Uri) {
    withContext(NonCancellable + Dispatchers.IO) {
        val empty = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                // By its name: a provider may answer with its own columns, in its own order.
                val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                size >= 0 && cursor.moveToFirst() && !cursor.isNull(size) && cursor.getLong(size) == 0L
            }
        }.getOrNull() == true
        if (empty) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }
}

/** Save the archive as data, never extract a server-supplied entry on Android. The
 * provider sees no bytes until the stream ended normally and the user chose Save. */
@Composable
internal fun ReceivePanel(panel: RexPanel, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = retainedScope()
    val action = retainedRexAction(panel)
    var path by retain { mutableStateOf("") }
    var pending by retain { mutableStateOf<File?>(null) }
    var saving by retain { mutableStateOf(false) }
    val replaced = scopeReplaced(panel)
    val disposed = retain { java.util.concurrent.atomic.AtomicBoolean() }
    RetainedEffect(panel) {
        onRetire {
            // A receive still in flight, or an archive still waiting to be saved, leaves nothing behind.
            disposed.set(true)
            pending?.delete()
        }
    }
    // A scope replaced while this dialog is open ends its work: nothing starts or opens, and the archive
    // stays until the panel goes. The page's first line says why.
    fun scopeGone() {
        panel.replaced.value = true
        action.message = null
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-tar")) { uri ->
        val file = pending
        val document = uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
        val gone = disposed.get()
        if (document != null && !gone && !panel.usable()) {
            // The answer belongs to the scope its picker was opened on: another one, or a session that
            // went away meanwhile, is told so and saves nothing; the archive stays until the panel does.
            scopeGone()
        }
        if (document == null || file == null || gone || !panel.usable()) {
            // No save comes of this answer. The picker made a document for it: while that is still empty it
            // is taken back, so no empty archive is left where the person chose to save. Its provider can be
            // slow to answer, so that runs off the main thread, as the save does.
            document?.let { scope.launch { retractEmptyDocument(context.contentResolver, it) } }
            return@rememberLauncherForActivityResult
        }
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { saveArchive(context.contentResolver, document, file) { ensureActive() } }
                action.message = "Saved the archive."
                pending = null
                file.delete()
            } catch (e: Exception) {
                // Cancellation is the panel going away, not a failure to name.
                if (e is CancellationException) throw e
                action.message = when (e) {
                    is SecurityException -> "Velo can't write to this destination."
                    else -> "Save failed. The destination may be incomplete."
                }
            } finally {
                saving = false
            }
        }
    }
    val valid = receivePath(path)
    val pathProblem = receiveProblem(path)
    val label = when {
        action.running -> "Stop"
        saving -> "Saving…"
        pending != null -> "Save as…"
        else -> "Receive"
    }
    VeloDialog(
        "Save to This Device",
        back,
        label,
        {
            if (action.running) action.stop() else if (replaced || !panel.usable()) {
                // A scope that was replaced, or a session that went away, starts no receive and opens no
                // picker: it is named, as its picker's answer is.
                scopeGone()
            } else if (pending != null) {
                action.message = null
                val name = path.substringAfterLast('/').takeIf { it.length <= 100 } ?: "download"
                try {
                    picker.launch("$name.tar")
                } catch (_: ActivityNotFoundException) {
                    action.message = "No document picker is available."
                }
            } else if (valid) {
                try {
                    val file = File.createTempFile("rex-", ".tar", context.cacheDir)
                    val descriptor = try {
                        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY)
                    } catch (e: IOException) {
                        file.delete(); throw e
                    }
                    // The archive is pending from the start: an answer that never comes, or a screen
                    // that goes away first, still has the dispose above take it back.
                    pending = file
                    action.start("receive", fd = descriptor.fd, args = { put("path", path) }) { result ->
                        runCatching { descriptor.close() }
                        if (result == null || disposed.get()) {
                            pending = null; file.delete()
                            if (result == null && !disposed.get() && !panel.usable()) scopeGone()
                        } else {
                            action.message = "Received ${file.length()} bytes. Choose where to save."
                        }
                    }
                } catch (_: IOException) {
                    action.message = "Velo couldn't create a temporary archive."
                }
            }
        },
        text = panel.target,
        // Stop stays on while a receive ends on a page whose scope was replaced, as the other pages' Stop
        // does. A receive needs the scope, so one never starts from such a page.
        confirmEnabled = action.running || (!saving && !replaced && valid),
        destructive = action.running,
        cancelText = "Back",
        cancelEnabled = !saving,
        closesOnBack = !saving,
        closesOnTapOutside = !saving,
        focusCancel = true
    ) {
        if (replaced) BlockNote(rexFailure("TargetChanged"))
        if (pending == null && !action.running) {
            // Receive waits for one remote path. The line names what is missing, above the field, as Send does.
            // A path that is refused is named by the field, in place of its label.
            if (!replaced && path.isEmpty()) BlockNote("Enter the remote file or folder to receive.")
            VeloTextField(
                path,
                {
                    path = it
                    if (panel.usable() && !replaced) action.message = null else scopeGone()
                },
                label = "Remote file or folder",
                // A refused path is named by the field, in place of its label. A page whose scope was replaced
                // takes no fix: there the field keeps its name.
                error = if (replaced) null else pathProblem,
                errorAsLabel = true,
                enabled = !replaced,
                tagPrefix = "receive-path"
            )
        } else BlockNote(path)
        BlockNote("Rex sends a .tar archive, even for a single file. Velo won't unpack it. $limits")
        action.message?.takeIf { !replaced }?.let { BlockNote(it) }
    }
}
