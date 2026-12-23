package io.github.yhzion.velo.ui

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.StatusMark
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.glass
import io.github.yhzion.velo.ui.theme.saidBy
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where an upload goes: the focused pane the palette's Upload to Shell Folder… was chosen in, as it was then ([ComposerTarget]). */
internal class ShellUploadTarget(val conn: HostConnection, val session: String, val block: String, val epoch: Long, val label: String)

/** The limits of one item: its archive as it is sent, and the entries in it. */
internal const val UPLOAD_LIMIT = 8 * 1024 * 1024
internal const val UPLOAD_MAX_ENTRIES = 256
/** Folder levels one archive holds at most, the root's own entry counted. */
internal const val UPLOAD_MAX_DEPTH = 64
/** Items in one list, at most: a picker can return more than any list should upload. */
internal const val UPLOAD_MAX_ITEMS = 100
internal const val UPLOAD_TOO_MANY_ITEMS = "Add up to 100 items at a time."

/** How often an item's row hears how many bytes of its archive the transport took. */
internal const val UPLOAD_POLL_MS = 200L

/** The words of an ended row, and of the line over the list. */
internal const val UPLOAD_CANCELED = "Canceled."
/** Not uploaded: the pane changed or disconnected before the item was published. */
internal const val UPLOAD_TARGET_CHANGED = "Not uploaded. The pane changed or disconnected."
/** The line over the list once the pane is no longer the one the command was chosen for. */
internal const val UPLOAD_STOPPED = "The pane changed or disconnected, so nothing more was uploaded. Open Upload to Shell Folder again in the pane you want."
internal const val UPLOAD_UNREADABLE = "Could not read the file."
internal const val UPLOAD_NO_NAME = "The file provider did not return a name."
internal const val UPLOAD_BAD_NAME = "Choose a file with a valid name (up to 255 bytes)."
internal const val UPLOAD_NOT_A_FILE = "Choose a file, not a folder."
internal const val UPLOAD_NOT_REGULAR = "A document in this folder is not a regular file, so the folder cannot be sent."
internal const val UPLOAD_UNOPENED = "Could not open the selected file."
internal const val UPLOAD_FOLDER_UNREADABLE = "Could not read the folder."
internal const val UPLOAD_CHILD_NAME = "A name inside this folder cannot be sent: it is empty, too long, or holds a slash or a control character."
internal const val UPLOAD_DUPLICATE = "Two things in this folder have the same name, so one would replace the other."
internal const val UPLOAD_NAME_TOO_LONG = "A name inside this folder is too long to send."
internal const val UPLOAD_TOO_MANY = "A folder can hold 256 entries at most in one upload."
internal const val UPLOAD_BAD_ARCHIVE = "The selected item could not be prepared for upload."
internal const val UPLOAD_TOO_DEEP = "A folder inside this one is nested too deeply to send."
internal const val UPLOAD_TOO_LARGE = "Choose a file or folder of 8 MiB or less, archive included."
internal const val UPLOAD_BUSY = "Another send is still in progress."
internal const val UPLOAD_NO_MEMORY = "Not uploaded. There was not enough memory to start it."
internal const val UPLOAD_EXISTS = "Not uploaded. A file or folder with this name is already there, and it was left as it is."
internal const val UPLOAD_UNSUPPORTED = "Not uploaded. This server cannot receive uploads to its shell folder."
/** Not uploaded: the pane runs on another machine of the remote, which could not be reached or cannot take an upload (#1330). */
internal const val UPLOAD_OTHER_HOST = "Not uploaded. This pane runs on another machine, and that machine could not take the upload."
internal const val UPLOAD_UNCONFIRMED = "Not confirmed. Look in the folder before trying again."
internal const val UPLOAD_NO_PICKER = "No document picker is available."
internal const val UPLOAD_HINT = "Each item is uploaded to this pane's current shell folder, and its path is typed into the pane. A name that is already there is left as it is."

/**
 * The core's answer to one archive (`VeloCore.shellUpload`, [HostConnection.shellUpload]), as its
 * JSON does: `ok` with the item's [path], typed into its pane; `saved` with a [path] that was
 * published but not typed; `error` with a [code]. No answer, or none of these, says nothing of
 * where the item is.
 */
@Serializable
internal data class ShellUploadAnswer(val status: String, val path: String? = null, val code: String? = null) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): ShellUploadAnswer? = text?.let { runCatching { json.decodeFromString<ShellUploadAnswer>(it) }.getOrNull() }
    }
}

/** What [HostConnection.shellUpload] ends with: where the item is, or why it is not known to be there. */
internal sealed interface ShellUploadOutcome {
    /** Published at [path], which was typed into the pane. */
    data class Inserted(val path: String) : ShellUploadOutcome
    /** Published at [path]; the pane did not confirm taking the path. */
    data class Saved(val path: String) : ShellUploadOutcome
    /**
     * An `error` answer with its [code]. Only a refusal known to precede publication says the item
     * was not uploaded; another code does not confirm where it is.
     */
    data class Refused(val code: String) : ShellUploadOutcome
    /** No answer: the item may or may not be in the folder. */
    data object Unconfirmed : ShellUploadOutcome
}

/** How an item ended, as its row says it. */
internal sealed interface UploadResult {
    /** Published, and its path typed into the pane: the path, as the server confirmed it. */
    data class Inserted(val path: String) : UploadResult
    /** Published at [path]; the pane did not confirm taking the path. */
    data class Saved(val path: String) : UploadResult
    /** Nothing reached the folder: [reason] says why. */
    data class NotUploaded(val reason: String) : UploadResult
    /** Not confirmed: the item may or may not be in the folder, and [reason] says to look before trying again. */
    data class Unconfirmed(val reason: String) : UploadResult
}

/** What the core's answer stands for. Anything but ok, saved or error is not confirmed. */
internal fun HostConnection.Companion.shellUploadResult(answer: String?): ShellUploadOutcome {
    val result = ShellUploadAnswer.parse(answer) ?: return ShellUploadOutcome.Unconfirmed
    return when (result.status) {
        "ok" -> result.path?.let { ShellUploadOutcome.Inserted(it) } ?: ShellUploadOutcome.Unconfirmed
        "saved" -> result.path?.let { ShellUploadOutcome.Saved(it) } ?: ShellUploadOutcome.Unconfirmed
        "error" -> ShellUploadOutcome.Refused(result.code ?: "Unknown")
        else -> ShellUploadOutcome.Unconfirmed
    }
}

/**
 * The row's end of an outcome: the path where the item is, or why it is not known to be there.
 * Only the codes that say nothing was published are [UploadResult.NotUploaded]. A timeout, a code
 * this app does not know, or no answer, is [UploadResult.Unconfirmed]: the folder may hold the
 * item, so it is never sent again by itself.
 */
internal fun ShellUploadOutcome.toResult(): UploadResult = when (this) {
    is ShellUploadOutcome.Inserted -> UploadResult.Inserted(path)
    is ShellUploadOutcome.Saved -> UploadResult.Saved(path)
    is ShellUploadOutcome.Refused -> when (code) {
        "Canceled" -> UploadResult.NotUploaded(UPLOAD_CANCELED)
        "TargetChanged" -> UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED)
        "FileExists" -> UploadResult.NotUploaded(UPLOAD_EXISTS)
        "Unsupported" -> UploadResult.NotUploaded(UPLOAD_UNSUPPORTED)
        "OtherHost" -> UploadResult.NotUploaded(UPLOAD_OTHER_HOST)
        "Busy" -> UploadResult.NotUploaded(UPLOAD_BUSY)
        "FileTooLarge" -> UploadResult.NotUploaded(UPLOAD_TOO_LARGE)
        "BadFileName" -> UploadResult.NotUploaded(UPLOAD_BAD_NAME)
        "BadArchive" -> UploadResult.NotUploaded(UPLOAD_BAD_ARCHIVE)
        "TooManyEntries" -> UploadResult.NotUploaded(UPLOAD_TOO_MANY)
        "NoMemory" -> UploadResult.NotUploaded(UPLOAD_NO_MEMORY)
        else -> UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED)
    }
    ShellUploadOutcome.Unconfirmed -> UploadResult.Unconfirmed(UPLOAD_UNCONFIRMED)
}

/** One thing to upload, as a picker returned it: a document, or the root of a folder tree. */
internal class UploadItem(val name: String, val uri: Uri, val folder: Boolean) {
    var state by mutableStateOf<UploadState>(UploadState.Queued)
}

internal sealed interface UploadState {
    /** Waiting for Upload. */
    data object Queued : UploadState
    /** Being read and archived on a worker: [read] bytes of files so far. */
    data class Reading(val read: Long) : UploadState
    /** Its archive of [size] bytes is being sent, [sent] of them taken by the transport; [canceling] once Cancel was tapped. */
    data class Sending(val size: Int, val sent: Long, val canceling: Boolean = false) : UploadState
    data class Done(val result: UploadResult) : UploadState
}

/**
 * What a shell-folder upload needs of its connection, on main: the claim it holds while it runs
 * ([uploading] and its owner), and the core's token, progress, cancel and send.
 */
internal interface ShellUploadHost {
    /** Another send or upload holds the connection: an upload is refused. */
    val busy: Boolean
    var uploading: String?
    var uploadOwner: Any?
    /** A fresh token for the next item ([HostConnection.shellUploadStart]); null when the core can take none. */
    fun token(): Long?
    /** How many bytes of the item under way the transport took ([HostConnection.shellUploadSent]). */
    fun sent(): Long
    /** Ends the upload of [token] and no other ([HostConnection.cancelShellUpload]). */
    fun cancel(token: Long)
    /** [HostConnection.shellUpload] of one archive to the target's pane; [done] runs once, on main. */
    fun upload(token: Long, archive: ShellArchive, done: (ShellUploadOutcome) -> Unit)
}

/** [target]'s connection as a [ShellUploadHost], uploading to [target]'s pane. */
private class TargetShellUploadHost(private val target: ShellUploadTarget) : ShellUploadHost {
    private val conn = target.conn
    override val busy get() = conn.uploading != null || conn.composerRunning
    override var uploading by conn::uploading
    override var uploadOwner by conn::uploadOwner
    override fun token() = conn.shellUploadStart()
    override fun sent() = conn.shellUploadSent()
    override fun cancel(token: Long) = conn.cancelShellUpload(token)
    override fun upload(token: Long, archive: ShellArchive, done: (ShellUploadOutcome) -> Unit) =
        conn.shellUpload(target.session, target.block, target.epoch, token, archive.name, archive.bytes, archive.entries, archive.size, done)
}

/**
 * Upload to Shell Folder… while it is open: the pane it is for, and its list with the run under way. The controller holds
 * it ([io.github.yhzion.velo.AppController.shellUploading]) as it holds an open Compose ([OpenComposer]), so both go on
 * in an activity that Android makes again (#1359).
 */
internal class OpenShellUpload(val target: ShellUploadTarget, resolver: ContentResolver) {
    private val scope: CoroutineScope = MainScope()
    val queue = shellUploadQueue(TargetShellUploadHost(target), resolver, scope)

    fun close() {
        queue.dispose()
        scope.cancel()
    }
}

/**
 * The list of one opening of Upload to Shell Folder…, and its run (#1057). Main thread. Upload
 * takes the connection's claim, as a clipboard paste does, so no paste or insert writes meanwhile,
 * and sends the items one at a time: each is read and archived on a worker, then sent by the core
 * under a token of its own; the next starts only when the one before ended. A read that has not
 * returned after [READ_LIMIT_MS] fails its item and its late result is dropped. Each item ends
 * [UploadState.Done] and stays in the list: nothing is sent again by itself, as an upload that was
 * not confirmed may be in the folder. A run that finds the connection busy leaves its items queued
 * and says why. When the pane is no longer the one the command was chosen for ([stop]), or the
 * dialog goes ([dispose]), the item under way is canceled and the rest are not uploaded: nothing
 * is sent to another pane.
 */
internal class ShellUploadQueue(
    private val host: ShellUploadHost,
    /** The reads run in it, so they end when the dialog does. */
    private val scope: CoroutineScope,
    private val main: Handler = Handler(Looper.getMainLooper()),
    /** Reads and archives the item on the calling worker, telling its second argument the raw bytes read so far; an [IOException] fails the item. */
    private val archive: (item: UploadItem, read: (Long) -> Unit) -> ShellArchive,
) {
    val items = mutableStateListOf<UploadItem>()
    /** True from Upload until the last item of that run ended: nothing is added or started meanwhile. */
    var running by mutableStateOf(false)
        private set
    /** The item under way, read or sent. */
    var inFlight: UploadItem? = null
        private set
    /** The pane is no longer the one the command was chosen for: nothing more is uploaded from this list. */
    var stopped by mutableStateOf(false)
        private set
    /** The line over the list: why a run did not start, or why it stopped. Null hides it. */
    var notice by mutableStateOf<String?>(null)

    val queued get() = items.count { it.state == UploadState.Queued }

    var naming by mutableStateOf(false)
        private set

    /** The claim on the connection ([ShellUploadHost.uploadOwner]) while a run goes on; null between runs. */
    private var owner: Any? = null
    private var namingJob: Job? = null
    private var readJob: Job? = null
    /** The token of the item being sent. */
    private var token: Long? = null

    fun add(item: UploadItem) {
        if (items.size < UPLOAD_MAX_ITEMS) items += item
    }

    /**
     * Adds what a picker returned, each named as its row shows it (the names are read on a worker).
     * What the list has no room for is left out and said. A list that stopped while the names were
     * read takes nothing more.
     */
    fun add(uris: List<Uri>, folder: Boolean, resolver: ContentResolver) {
        if (stopped || running || naming || uris.isEmpty()) return
        val room = UPLOAD_MAX_ITEMS - items.size
        if (uris.size > room) notice = UPLOAD_TOO_MANY_ITEMS
        if (room <= 0) return
        val taken = uris.take(room)
        naming = true
        lateinit var worker: Job
        fun settle(picked: List<UploadItem>) {
            if (namingJob !== worker || stopped) return
            namingJob = null
            naming = false
            items += picked
        }
        worker = scope.launch(start = CoroutineStart.LAZY) {
            // A slow name lookup must not hold the dialog open or tie up another provider read.
            val limit = Runnable {
                settle(taken.map { UploadItem(uploadFallbackName(it), it, folder) })
                worker.cancel()
            }
            main.postDelayed(limit, 2_000L)
            try {
                val picked = withContext(Dispatchers.Main.immediate) { runInterruptible(Dispatchers.IO) { taken.map { UploadItem(uploadLabel(resolver, it, folder), it, folder) } } }
                settle(picked)
            } finally {
                main.removeCallbacks(limit)
            }
        }
        namingJob = worker
        worker.start()
    }

    private fun cancelNaming() {
        val worker = namingJob
        namingJob = null
        naming = false
        worker?.cancel()
    }

    /** Takes an item out of the list before its turn. */
    fun remove(item: UploadItem) {
        if (item.state == UploadState.Queued) items -= item
    }

    /** Uploads the queued items. A busy connection leaves them queued and says why. */
    fun start() {
        if (running || stopped || naming || queued == 0) return
        if (host.busy) {
            notice = UPLOAD_BUSY
            return
        }
        val claim = Any()
        host.uploadOwner = claim
        owner = claim
        running = true
        notice = null
        next()
    }

    /**
     * The pane is no longer the one the command was chosen for: the item under way is canceled,
     * the rest are not uploaded, and no later Upload starts from this list.
     */
    fun stop() {
        if (stopped) return
        stopped = true
        cancelNaming()
        val under = inFlight
        if (under != null) when (under.state) {
            is UploadState.Reading -> abandon(under, UPLOAD_TARGET_CHANGED)
            is UploadState.Sending -> cancelSend(under)
            else -> Unit
        }
        leftBehind()
    }

    /** The dialog went: the item under way is canceled and the claim is given back at once. */
    fun dispose() {
        stopped = true
        cancelNaming()
        val under = inFlight
        if (under != null) when (under.state) {
            is UploadState.Reading -> under.state = UploadState.Done(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED))
            is UploadState.Sending -> cancelSend(under)
            else -> Unit
        }
        leftBehind()
        finish()
    }

    /** Cancel on an item's row: one being read is dropped, one being sent is canceled by its token. The others go on. */
    fun cancel(item: UploadItem) {
        when (val state = item.state) {
            is UploadState.Reading -> abandon(item, UPLOAD_CANCELED)
            is UploadState.Sending -> cancelSend(item)
            else -> Unit
        }
    }

    /**
     * Cancel All (#1300): what still waits is not uploaded and the item under way is canceled as its row's Cancel does.
     * The run ends once that item did, and the dialog can be closed then. The list says how each item ended.
     */
    fun cancelAll() {
        if (!running) return
        for (item in items) if (item.state == UploadState.Queued) item.state = UploadState.Done(UploadResult.NotUploaded(UPLOAD_CANCELED))
        inFlight?.let(::cancel)
    }

    /** Nothing waits any more and the item under way is being canceled: Cancel All has nothing left to do. */
    val canceling get() = running && queued == 0 && items.any { (it.state as? UploadState.Sending)?.canceling == true }

    /** A read that will not be used: its late result is dropped, the item says why, and the run goes on. */
    private fun abandon(item: UploadItem, reason: String) {
        if (inFlight !== item || item.state !is UploadState.Reading) return
        inFlight = null
        val worker = readJob
        readJob = null
        item.state = UploadState.Done(UploadResult.NotUploaded(reason))
        worker?.cancel()
        next()
    }

    /** Asks the core to end the item's upload; the core's answer ends the item. */
    private fun cancelSend(item: UploadItem) {
        val state = item.state as? UploadState.Sending ?: return
        if (state.canceling) return
        item.state = state.copy(canceling = true)
        if (inFlight === item) token?.let(host::cancel)
    }

    /** Starts the next queued item's read, or ends the run. */
    private fun next() {
        if (!running) return
        if (host.uploadOwner !== owner) return lost()
        if (stopped) {
            leftBehind()
            return finish()
        }
        val item = items.firstOrNull { it.state == UploadState.Queued } ?: return finish()
        inFlight = item
        item.state = UploadState.Reading(0)
        host.uploading = "Uploading ${item.name}…"
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            // A read that never returns would hold the connection's claim indefinitely.
            val limit = Runnable { abandon(item, UPLOAD_UNREADABLE) }
            main.postDelayed(limit, READ_LIMIT_MS)
            val result = try {
                Result.success(withContext(Dispatchers.Main.immediate) { runInterruptible(Dispatchers.IO) {
                    archive(item) { read ->
                        main.post { if (inFlight === item && item.state is UploadState.Reading) item.state = UploadState.Reading(read) }
                    }
                } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                main.removeCallbacks(limit)
            }
            settled(item, result)
        }
        readJob = worker
        worker.start()
    }

    /**
     * Only the current read can start a send. Cancel, timeout and disposal stop accepting any
     * result even when its provider does not honor interruption.
     */
    private fun settled(item: UploadItem, result: Result<ShellArchive>) {
        if (inFlight !== item || item.state !is UploadState.Reading) return
        readJob = null
        if (host.uploadOwner !== owner) return lost()
        val failure = result.exceptionOrNull()
        if (failure != null) {
            item.state = UploadState.Done(UploadResult.NotUploaded(failure.localizedMessage ?: UPLOAD_UNREADABLE))
            return next()
        }
        send(item, result.getOrThrow())
    }

    private fun send(item: UploadItem, archive: ShellArchive) {
        if (host.uploadOwner !== owner) return lost()
        val started = host.token()
        if (started == null) return lost()
        token = started
        item.state = UploadState.Sending(archive.bytes.size, 0)
        host.uploading = "Uploading ${item.name}…"
        poll(item)
        host.upload(started, archive) { outcome -> ended(item, outcome) }
    }

    private fun ended(item: UploadItem, outcome: ShellUploadOutcome) {
        token = null
        inFlight = null
        item.state = UploadState.Done(outcome.toResult())
        if (!running) return
        if (outcome == ShellUploadOutcome.Refused("TargetChanged")) stopped = true
        if (stopped || host.uploadOwner !== owner) {
            leftBehind()
            return finish()
        }
        next()
    }

    /**
     * The claim was taken (the connection was destroyed) or the core can take no more: the item
     * under way, still read or about to be sent, is not uploaded, and nothing is sent from here.
     */
    private fun lost() {
        stopped = true
        val under = inFlight
        if (under != null) under.state = UploadState.Done(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED))
        inFlight = null
        leftBehind()
        finish()
    }

    /** The rest of the list is not uploaded: each says so, and the line over the list says why. */
    private fun leftBehind() {
        for (item in items) if (item.state == UploadState.Queued) item.state = UploadState.Done(UploadResult.NotUploaded(UPLOAD_TARGET_CHANGED))
        notice = UPLOAD_STOPPED
    }

    private fun finish() {
        running = false
        token = null
        inFlight = null
        readJob?.cancel()
        readJob = null
        if (host.uploadOwner === owner) {
            host.uploadOwner = null
            host.uploading = null
        }
        owner = null
    }

    /** Follows how many bytes of the archive under way the transport took, for its row. */
    private fun poll(item: UploadItem) {
        scope.launch {
            while (isActive) {
                val state = item.state
                if (state !is UploadState.Sending) break
                host.sent().takeIf { it > state.sent }?.let { item.state = state.copy(sent = it) }
                delay(UPLOAD_POLL_MS)
            }
        }
    }
}

/** The queue of a dialog: each item is read from [resolver] and archived as the server takes it. */
internal fun shellUploadQueue(host: ShellUploadHost, resolver: ContentResolver, scope: CoroutineScope): ShellUploadQueue =
    ShellUploadQueue(host, scope) { item, read ->
        val (name, root) = resolver.uploadRoot(item.uri, item.folder)
        archiveUpload(name, root, read)
    }

/** A queue that goes with the dialog it is made in. */
@Composable
private fun ownUploadQueue(target: ShellUploadTarget, host: ShellUploadHost?, onQueue: (ShellUploadQueue) -> Unit): ShellUploadQueue {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val queue = remember(target) { shellUploadQueue(host ?: TargetShellUploadHost(target), resolver, scope).also(onQueue) }
    DisposableEffect(queue) { onDispose { queue.dispose() } }
    return queue
}

/** Why the dialog stays open during a run, and what ends it (#1300). */
internal const val UPLOAD_RUNNING = "This stays open until the upload ends. To stop it, choose Cancel All."

/** The dialog's title; the palette's item adds the ellipsis ([UploadToShellFolderCommand]). */
internal const val UploadToShellFolderTitle = "Upload to Shell Folder"

/** The Upload button's words: how many items wait. */
internal fun uploadButtonLabel(queued: Int): String = when (queued) {
    0 -> "Upload"
    1 -> "Upload 1 item"
    else -> "Upload $queued items"
}

/**
 * Upload to Shell Folder… of the palette (#1057), for the pane [target] names. Files are added
 * several at a time and folders one at a time; Upload sends them, one after another, each with its
 * row of reading and sent bytes, its end and its Cancel. The dialog stays until it is closed, so
 * what was uploaded is still there to read. Nothing closes it while a run goes on: it says so, and
 * Cancel All takes Close's place until the run ended (#1300). Once the pane is no longer the one
 * the command was chosen for nothing more is sent from it. A launch that came meanwhile, as a
 * notification tapped during a run, waits until the dialog closes, and [waiting] names it (#1311).
 */
@Composable
internal fun ShellUploadDialog(
    target: ShellUploadTarget, isCurrent: () -> Boolean, onClose: () -> Unit,
    /** What opens once the dialog closes, as "notification"; null when nothing waits. */
    waiting: String? = null,
    /** The connection as the queue sees it; a test gives its own. */
    host: ShellUploadHost? = null,
    /** Hears the dialog's queue, for a test that adds items without a picker. */
    onQueue: (ShellUploadQueue) -> Unit = {},
    /** The list and its run: an [OpenShellUpload]'s, which outlives this dialog's activity. */
    queue: ShellUploadQueue = ownUploadQueue(target, host, onQueue),
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val current = isCurrent()
    if (!current) SideEffect { queue.stop() }
    fun take(uris: List<Uri>, folder: Boolean) {
        if (isCurrent()) queue.add(uris, folder, resolver)
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> take(uris, folder = false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) take(listOf(uri), folder = true) }
    fun pick(folder: Boolean) {
        if (!isCurrent() || queue.running || queue.stopped || queue.naming) return
        try {
            if (folder) folderPicker.launch(null) else files.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            queue.notice = UPLOAD_NO_PICKER
        }
    }
    // Back, the scrim and Close: nothing closes the dialog while a run goes on; a row's Cancel ends its item, Cancel All the run.
    fun dismiss() { if (!queue.running) onClose() }
    val idle = current && !queue.running && !queue.naming
    val s = VeloTheme.sizes
    OverlayHost(::dismiss) {
        OverlaySurface(Modifier.align(Alignment.Center).padding(s.overlayMargin).width(s.dialogWidth)) {
            val c = VeloTheme.surface
            Column(Modifier.padding(s.overlayPadding), verticalArrangement = Arrangement.spacedBy(s.overlayPadding)) {
                // The list takes the room left above the buttons' row, and scrolls: in any window, Close and Upload stay on screen.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                    Text(UploadToShellFolderTitle, Modifier.padding(horizontal = s.menuPadding).semantics { heading() },
                        style = VeloTheme.type.overlayTitle, color = c.text)
                    Text(target.label, Modifier.padding(horizontal = s.menuPadding), style = VeloTheme.type.caption, color = c.secondary)
                    Text(UPLOAD_HINT, Modifier.padding(horizontal = s.menuPadding), style = VeloTheme.type.caption, color = c.secondary)
                    Row(Modifier.padding(horizontal = s.menuPadding), horizontalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                        VeloButton("Add Files…", { pick(folder = false) }, Modifier.weight(1f), enabled = idle)
                        VeloButton("Add Folder…", { pick(folder = true) }, Modifier.weight(1f), enabled = idle)
                    }
                    if (waiting != null) Text("The $waiting will open when you close this.",
                        Modifier.padding(horizontal = s.menuPadding).semantics { liveRegion = LiveRegionMode.Polite },
                        style = VeloTheme.type.caption, color = c.secondary)
                    if (queue.running) Text(UPLOAD_RUNNING, Modifier.padding(horizontal = s.menuPadding).semantics { liveRegion = LiveRegionMode.Polite },
                        style = VeloTheme.type.caption, color = c.secondary)
                    queue.notice?.let {
                        Text(it, Modifier.padding(horizontal = s.menuPadding).semantics { liveRegion = LiveRegionMode.Polite },
                            style = VeloTheme.type.caption, color = c.dangerText)
                    }
                    for (item in queue.items) key(item) {
                        UploadItemRow(item, cancel = { queue.cancel(item) }, remove = { queue.remove(item) })
                    }
                }
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(s.menuPadding)) {
                    if (queue.running) VeloButton(if (queue.canceling) "Canceling…" else "Cancel All", queue::cancelAll,
                        Modifier.weight(1f).fillMaxHeight(), enabled = !queue.canceling)
                    else VeloButton("Close", ::dismiss, Modifier.weight(1f).fillMaxHeight())
                    VeloButton(uploadButtonLabel(queue.queued), queue::start, Modifier.weight(1f).fillMaxHeight(), ButtonKind.Primary,
                        enabled = idle && !queue.stopped && queue.queued > 0)
                }
            }
        }
    }
}

/**
 * An item's row: its name, what is happening to it or how it ended (the bytes read or sent, the
 * path it is at, or why it is not), before its turn Remove, and under way Cancel. The row is said
 * once, by name and status; its end is announced.
 */
@Composable
private fun UploadItemRow(item: UploadItem, cancel: () -> Unit, remove: () -> Unit) {
    val c = VeloTheme.surface
    val s = VeloTheme.sizes
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val state = item.state
    val words = when (state) {
        UploadState.Queued -> "Waiting"
        is UploadState.Reading -> "Reading… ${size(state.read)}"
        is UploadState.Sending -> if (state.canceling) "Canceling…" else "Sending ${size(state.sent)} of ${size(state.size.toLong())}"
        is UploadState.Done -> when (val result = state.result) {
            is UploadResult.Inserted -> result.path
            is UploadResult.Saved -> "Saved to ${result.path}. Check the pane: its path may not have been typed there."
            is UploadResult.NotUploaded -> result.reason
            is UploadResult.Unconfirmed -> result.reason
        }
    }
    val ended = state is UploadState.Done
    val notUploaded = state is UploadState.Done && state.result is UploadResult.NotUploaded
    val description = "${item.name}, $words"
    Column(
        Modifier.fillMaxWidth().glass().heightIn(min = s.control).padding(start = s.rowPadding)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(s.menuPadding / 2),
    ) {
        Row(Modifier.heightIn(min = s.control - s.menuPadding), horizontalArrangement = Arrangement.spacedBy(s.rowGap),
            verticalAlignment = Alignment.CenterVertically) {
            when (state) {
                UploadState.Queued -> Icon(if (item.folder) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null,
                    Modifier.size(s.iconSmall), tint = c.secondary)
                is UploadState.Reading, is UploadState.Sending ->
                    CircularProgressIndicator(Modifier.size(s.iconSmall), color = c.secondary, strokeWidth = s.edge)
                is UploadState.Done -> when (val result = state.result) {
                    is UploadResult.Inserted -> StatusMark(Status.Ok, "Inserted", icon = Icons.Default.Check)
                    is UploadResult.Saved -> StatusMark(Status.Warning, "Saved", icon = Icons.Default.Warning)
                    is UploadResult.NotUploaded -> StatusMark(Status.Danger, "Not uploaded", icon = Icons.Default.Close)
                    is UploadResult.Unconfirmed -> StatusMark(Status.Warning, "Not confirmed", icon = Icons.Default.Warning)
                }
            }
            Text(item.name, Modifier.weight(1f).saidBy(description), style = VeloTheme.type.bodyStrong,
                color = c.text, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            when (state) {
                UploadState.Queued -> RowIconButton(Icons.Default.Close, "Remove ${item.name}", remove)
                is UploadState.Reading -> RowIconButton(Icons.Default.Close, "Cancel ${item.name}", cancel)
                is UploadState.Sending -> RowIconButton(Icons.Default.Close, "Cancel ${item.name}", cancel, enabled = !state.canceling)
                is UploadState.Done -> Unit
            }
        }
        Text(words, Modifier.padding(start = s.iconSmall + s.rowGap).saidBy(description)
            .then(if (ended) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
            style = VeloTheme.type.caption, color = if (notUploaded) c.dangerText else c.secondary)
    }
}

/** An item's archive, ready to send: its ustar [bytes], how many entries it holds, and the raw bytes of its files. */
internal class ShellArchive(val name: String, val bytes: ByteArray, val entries: Int, val size: Int)

/** One item as it is archived: a regular file, or a folder whose children are listed when it is reached. */
internal sealed interface UploadNode {
    /** [size] as the provider announced it, null when it did not; [modified] in seconds. */
    class File(val size: Long?, val modified: Long, val open: () -> InputStream) : UploadNode
    class Folder(val modified: Long, val children: () -> List<Pair<String, UploadNode>>) : UploadNode
}

private const val TAR_BLOCK = 512
private const val TAR_END = 1024
/** The most a header's 11-digit octal time field holds. */
private const val TAR_MAX_MODIFIED = 8589934591L

/**
 * One item as a ustar archive (#1057), its one top-level entry named [name]: a file is its single
 * entry, and a folder is the entry `name/` followed by everything under it, each as `name/…`.
 * Every name is UTF-8; a long one is split between the ustar prefix and name fields, and one that
 * fits neither is refused. Headers carry a checksum, folders are type 5 and empty files are size
 * 0. The archive is at most [UPLOAD_LIMIT] bytes with its headers and end, holds at most
 * [UPLOAD_MAX_ENTRIES] entries, and no path twice: a second one would replace the first on the way.
 * [onRead], on the calling thread, hears the raw bytes of files read so far.
 */
internal fun archiveUpload(name: String, root: UploadNode, onRead: (Long) -> Unit = {}): ShellArchive {
    if (!usableAttachmentName(name)) throw IOException(UPLOAD_BAD_NAME)
    val tar = TarWriter(UPLOAD_LIMIT)
    var size = 0L
    var entries = 0
    val paths = HashSet<String>()
    /** Admits the entry at [path] (a folder's without its slash): each path once, and 256 entries at most. */
    fun admit(path: String) {
        if (!paths.add(path)) throw IOException(UPLOAD_DUPLICATE)
        if (++entries > UPLOAD_MAX_ENTRIES) throw IOException(UPLOAD_TOO_MANY)
    }
    fun file(path: String, node: UploadNode.File) {
        // The most the file can hold: what is left of the limit after its header, its padding and the archive's end.
        val most = UPLOAD_LIMIT - tar.length - TAR_BLOCK - TAR_END
        // A size that says too much refuses the file before it is opened; the read refuses what a size hid.
        if (most < 0 || (node.size != null && node.size > most)) throw IOException(UPLOAD_TOO_LARGE)
        val before = size
        val bytes = node.open().use { input ->
            readBounded(input, node.size, most, { read -> onRead(before + read) }) { IOException(UPLOAD_TOO_LARGE) }
        }
        tar.header(path, bytes.size, directory = false, modified = node.modified)
        tar.data(bytes)
        size = before + bytes.size
    }
    fun folder(path: String, node: UploadNode.Folder, depth: Int) {
        if (depth > UPLOAD_MAX_DEPTH) throw IOException(UPLOAD_TOO_DEEP)
        for ((child, under) in node.children()) {
            if (!usableAttachmentName(child)) throw IOException(UPLOAD_CHILD_NAME)
            val at = "$path/$child"
            admit(at)
            when (under) {
                is UploadNode.File -> file(at, under)
                is UploadNode.Folder -> {
                    tar.header("$at/", 0, directory = true, modified = under.modified)
                    folder(at, under, depth + 1)
                }
            }
        }
    }
    when (root) {
        is UploadNode.File -> {
            admit(name)
            file(name, root)
        }
        is UploadNode.Folder -> {
            admit(name)
            tar.header("$name/", 0, directory = true, modified = root.modified)
            folder(name, root, 1)
        }
    }
    tar.end()
    return ShellArchive(name, tar.bytes(), entries, size.toInt())
}

/** A ustar archive under way: 512-byte headers, data padded to a multiple of 512, and the two empty blocks that end it. */
private class TarWriter(private val limit: Int) {
    private var bytes = ByteArray(TAR_BLOCK * 128)
    private var used = 0

    val length get() = used

    fun header(path: String, size: Int, directory: Boolean, modified: Long) {
        val block = ByteArray(TAR_BLOCK)
        val (prefix, name) = tarName(path) ?: throw IOException(UPLOAD_NAME_TOO_LONG)
        put(block, 0, name)
        octal(block, 100, 8, if (directory) 0b111_101_101L else 0b110_100_100L)
        octal(block, 108, 8, 0)
        octal(block, 116, 8, 0)
        octal(block, 124, 12, size.toLong())
        octal(block, 136, 12, modified.coerceIn(0, TAR_MAX_MODIFIED))
        // The checksum is the header's byte sum read with its own field as spaces: six octal digits, a NUL and a space.
        for (i in 148 until 156) block[i] = ' '.code.toByte()
        block[156] = (if (directory) '5' else '0').code.toByte()
        "ustar\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(block, 257)
        block[263] = '0'.code.toByte()
        block[264] = '0'.code.toByte()
        octal(block, 329, 8, 0)
        octal(block, 337, 8, 0)
        put(block, 345, prefix)
        val sum = block.sumOf { it.toInt() and 0xff }.toString(8).padStart(6, '0')
        for (i in 0 until 6) block[148 + i] = sum[i].code.toByte()
        block[154] = 0
        block[155] = ' '.code.toByte()
        append(block)
    }

    fun data(bytes: ByteArray) {
        append(bytes)
        val pad = (TAR_BLOCK - bytes.size % TAR_BLOCK) % TAR_BLOCK
        if (pad != 0) append(ByteArray(pad))
    }

    fun end() = append(ByteArray(TAR_END))

    fun bytes() = bytes.copyOf(used)

    private fun append(more: ByteArray) {
        val end = used + more.size
        if (end > limit) throw IOException(UPLOAD_TOO_LARGE)
        if (end > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, end).coerceAtMost(limit))
        more.copyInto(bytes, used)
        used = end
    }

    private companion object {
        /** [text] in UTF-8; the rest of its field stays empty. [tarName] keeps it within the field. */
        fun put(block: ByteArray, at: Int, text: String) = text.toByteArray(Charsets.UTF_8).copyInto(block, at)

        /** [value] as a numeric field: [len] bytes of leading-zero octal digits, ended by a NUL. */
        fun octal(block: ByteArray, at: Int, len: Int, value: Long) {
            val digits = value.toString(8).padStart(len - 1, '0')
            for (i in digits.indices) block[at + i] = digits[i].code.toByte()
        }
    }
}

/**
 * [path] as ustar's name field (100 bytes) and its prefix field (155): the whole path when it
 * fits, else the longest split at a slash that fits both; null when no slash does. A folder's
 * entry ends with its slash, which is no place to split: the name would be empty.
 */
private fun tarName(path: String): Pair<String, String>? {
    if (path.utf8Length() <= 100) return "" to path
    var slash = path.lastIndexOf('/', path.length - 2)
    while (slash > 0) {
        val name = path.substring(slash + 1)
        if (name.utf8Length() <= 100 && path.utf8Length() - name.utf8Length() - 1 <= 155) return path.substring(0, slash) to name
        slash = path.lastIndexOf('/', slash - 1)
    }
    return null
}

private fun String.utf8Length() = toByteArray(Charsets.UTF_8).size

private val documentColumns = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID, OpenableColumns.DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
    OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_FLAGS,
)

/** What a document's provider says of it; what it said of nothing is null. */
private class DocumentRow(cursor: Cursor) {
    val id = cursor.text(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
    val name = cursor.text(OpenableColumns.DISPLAY_NAME)
    val directory = cursor.text(DocumentsContract.Document.COLUMN_MIME_TYPE) == DocumentsContract.Document.MIME_TYPE_DIR
    val size = cursor.number(OpenableColumns.SIZE)
    /** In seconds; 0 when the provider said nothing. */
    val modified = (cursor.number(DocumentsContract.Document.COLUMN_LAST_MODIFIED) ?: 0L) / 1000
    val virtual = cursor.number(DocumentsContract.Document.COLUMN_FLAGS)
        ?.let { it and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT.toLong() != 0L } == true
}

private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 }?.let { if (isNull(it)) null else getString(it) }

private fun Cursor.number(column: String): Long? = getColumnIndex(column).takeIf { it >= 0 }?.let { if (isNull(it)) null else getLong(it) }

/**
 * What the provider of [uri] says, one row per document: one for a document, its children for a
 * folder's. Read at most [limit] rows so a provider listing cannot outgrow the archive bounds.
 * A provider that cannot be asked is [unreadable].
 */
private fun ContentResolver.documentRows(uri: Uri, unreadable: String, limit: Int = 1): List<DocumentRow> = try {
    query(uri, documentColumns, null, null, null)?.use { c ->
        generateSequence { if (c.moveToNext()) DocumentRow(c) else null }.take(limit).toList()
    }
} catch (e: Exception) {
    throw IOException(unreadable)
} ?: throw IOException(unreadable)

private fun ContentResolver.documentStream(uri: Uri): InputStream = try {
    openInputStream(uri)
} catch (e: Exception) {
    throw IOException(UPLOAD_UNOPENED)
} ?: throw IOException(UPLOAD_UNOPENED)

/** What the list calls what a picker returned: its provider's name (a tree's is said of its root's document URI), else the last of its URI's path. */
private fun uploadLabel(resolver: ContentResolver, uri: Uri, folder: Boolean): String = try {
    val at = if (folder) DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) else uri
    resolver.documentRows(at, UPLOAD_UNREADABLE).firstOrNull()?.name
} catch (e: Exception) {
    null
} ?: uploadFallbackName(uri)

private fun uploadFallbackName(uri: Uri): String = uri.lastPathSegment.orEmpty().substringAfterLast('/')

/**
 * What a picker returned as an archive's root, read on the calling worker: its name and its
 * [UploadNode]. A document is one file. A tree is a folder: a tree URI only names its root, so the
 * root is asked for by the document URI built on the tree, and its children are listed as each is
 * reached, by the rule that a tar holds regular files and folders only. Anything else, a name
 * that cannot be an entry, a provider that says nothing, or a folder too large for one archive,
 * fails the item.
 */
internal fun ContentResolver.uploadRoot(uri: Uri, folder: Boolean): Pair<String, UploadNode> {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException(UPLOAD_UNREADABLE)
    if (!folder) {
        val row = documentRows(uri, UPLOAD_UNREADABLE).firstOrNull() ?: throw IOException(UPLOAD_NO_NAME)
        val name = row.name ?: throw IOException(UPLOAD_NO_NAME)
        if (row.directory) throw IOException(UPLOAD_NOT_A_FILE)
        if (row.virtual) throw IOException(UPLOAD_NOT_REGULAR)
        return name to UploadNode.File(row.size, row.modified) { documentStream(uri) }
    }
    val root = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: IllegalArgumentException) { throw IOException(UPLOAD_FOLDER_UNREADABLE) }
    val row = documentRows(DocumentsContract.buildDocumentUriUsingTree(uri, root), UPLOAD_FOLDER_UNREADABLE).firstOrNull() ?: throw IOException(UPLOAD_NO_NAME)
    val name = row.name ?: throw IOException(UPLOAD_NO_NAME)
    if (row.virtual) throw IOException(UPLOAD_NOT_REGULAR)
    if (!row.directory) throw IOException(UPLOAD_FOLDER_UNREADABLE)
    fun children(parent: String): List<Pair<String, UploadNode>> {
        // The root is already an entry, so the 256th child proves the archive cannot fit.
        val listed = documentRows(DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent), UPLOAD_FOLDER_UNREADABLE, UPLOAD_MAX_ENTRIES)
        if (listed.size == UPLOAD_MAX_ENTRIES) throw IOException(UPLOAD_TOO_MANY)
        return listed.map { row ->
            val id = row.id ?: throw IOException(UPLOAD_FOLDER_UNREADABLE)
            val child = row.name ?: throw IOException(UPLOAD_NO_NAME)
            if (row.virtual) throw IOException(UPLOAD_NOT_REGULAR)
            val at = DocumentsContract.buildDocumentUriUsingTree(uri, id)
            child to if (row.directory) UploadNode.Folder(row.modified) { children(id) } else UploadNode.File(row.size, row.modified) { documentStream(at) }
        }
    }
    return name to UploadNode.Folder(row.modified) { children(root) }
}
