package io.github.yhzion.velo.fidelity

import android.content.Context
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.github.yhzion.velo.CoreEnv
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.core.CoreListener
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.VeloCore
import kotlinx.serialization.json.Json
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What `forwardRestore` was asked for: the server, the machine, the address on it and the phone's port. */
data class RestoreAsked(val server: String, val rexHost: String, val address: String, val localPort: Int)

/**
 * The native core, absent from a unit test: no library is loaded, and each call does nothing (each
 * core starts under its own handle, [starts], and a pane takes no bracketed paste, and a key or a text sent to a pane is only kept in [keys] or [texts]). A test that draws a [HostConnection]
 * names this shadow and instruments the core's package (Robolectric's `instrumentedPackages`), so
 * the real connection runs over it and its state is the one [fakeConnection] hands it.
 */
@Implements(VeloCore::class)
class ShadowVeloCore {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}

        /** The handle each core started under, in the order the cores started: a test maps a connection to its core with the last handle started for it. */
        val starts = mutableListOf<Long>()
        private var nextCore = 1L

        @JvmStatic @Implementation fun start(listener: CoreListener, caDirs: Array<String>, fontScaleDp: Float): Long =
            nextCore.also { handle -> starts += handle; nextCore += 1 }

        /**
         * Runs inside each `connect`, on the dialing thread, as the core runs what it reports while it dials (#545):
         * a refusal it hands over before the call returns. Null (the default) does nothing; a test that sets it
         * clears it.
         */
        var onConnect: ((url: String) -> Unit)? = null

        /** The tokens the last `connect` was given, as the app kept them; null when it was given none. */
        var lastTokens: String? = null

        @JvmStatic @Implementation fun connect(core: Long, url: String, reconnectTokens: String?) {
            lastTokens = reconnectTokens
            onConnect?.invoke(url)
        }

        /** Each `wake`'s core handle, in order: the app's foreground wake of a core waiting between tries (#801). */
        val wakes = CopyOnWriteArrayList<Long>()

        @JvmStatic @Implementation fun wake(core: Long) {
            wakes += core
        }

        /**
         * Each `clientLabel` with the node, device and model names it was given, since a test last cleared it (#640).
         * A dial may tell them from another thread, so the list takes that.
         */
        val labels = CopyOnWriteArrayList<Triple<String?, String?, String?>>()

        @JvmStatic @Implementation fun clientLabel(core: Long, nodeName: String?, deviceName: String?, model: String?) {
            labels += Triple(nodeName, deviceName, model)
        }

        /**
         * What the core's SSH question poll rules answer (`rex/SshQuestionPoll.zig`, #580), which a JVM test cannot run:
         * by default as for a test with no ssh login ([SshRulesStandIn.None]). A test that sets it puts it back.
         */
        var sshRules: SshRulesStandIn = SshRulesStandIn.None

        @JvmStatic @Implementation fun questionPollMs(remotes: IntArray, reconnectingSince: LongArray, asking: Boolean, now: Long): Long =
            sshRules.questionPollMs(remotes, reconnectingSince, asking, now)

        @JvmStatic @Implementation fun firstDialWaits(sshLogin: Boolean, nodeStarting: Boolean, sshReady: Boolean): Boolean =
            sshRules.firstDialWaits(sshLogin, nodeStarting, sshReady)

        @JvmStatic @Implementation fun dialsWhenSshReady(sshLogin: Boolean, nodeStarting: Boolean): Boolean =
            sshRules.dialsWhenSshReady(sshLogin, nodeStarting)

        @JvmStatic @Implementation fun reconnectingSince(previous: Long, status: Int, now: Long): Long =
            sshRules.reconnectingSince(previous, status, now)

        /** The core's QR rule (`net/QrCode.zig`, #659), for the frames its stand-in rows hold ([QrCodesTable]). */
        @JvmStatic @Implementation fun qrCodes(codes: Array<String>): Int = QrCodesTable.answer(codes)

        /** The core's rule for the links in a host's message (`rex/HostLinks.zig`, #1328), for the messages its stand-in rows hold ([HostLinksTable]). */
        @JvmStatic @Implementation fun hostLinks(message: String): IntArray? = HostLinksTable.answer(message)

        /** The core's rule for a remote on the phone's local network (`net/LocalNet.zig`, #716): the private addresses the tests dial. */
        var localNetworkAnswer: (String) -> Boolean = { it.contains("192.168.") || it.contains("10.0.2.2") }
        @JvmStatic @Implementation fun localNetworkLookup(url: String): String? = null
        @JvmStatic @Implementation fun localNetwork(url: String, resolved: String, subnets: String): Boolean = localNetworkAnswer(url)

        /** The core's rule for a folder typed for new sessions (`rex/model.zig`, #1335). */
        @JvmStatic @Implementation fun fullPath(path: String): Boolean = fullPathStandIn(path)

        var terminalEffectsAnswer: (Boolean, Boolean) -> Int = { _, _ -> 0 }
        @JvmStatic @Implementation fun terminalEffects(bell: Boolean, muted: Boolean): Int = terminalEffectsAnswer(bell, muted)

        @JvmStatic @Implementation fun paneBracketedPaste(core: Long, block: String): Boolean = false

        /**
         * Each composer send the app handed the core, since a test last cleared it: the pane, the text, the files' names, and
         * whether Return follows the text (#797). The send runs on its own thread, so the list takes that. Every send is confirmed.
         */
        val composerSends = CopyOnWriteArrayList<ComposerSend>()

        @JvmStatic @Implementation fun sendComposer(core: Long, epoch: Long, session: String, block: String, text: String, names: Array<String>, data: Array<ByteArray>, submit: Boolean): String? {
            composerSends += ComposerSend(block, text, names.toList(), submit)
            return "OK"
        }

        /**
         * What `panePorts` answers, as the core's JSON does (`Core.panePorts`); null, the default, is a remote that did
         * not answer. A test that sets it puts it back. Every core answers, for the one block a test names: the
         * handle tells cores apart no more, since a test drives the core it started last.
         */
        @JvmStatic var ports: String? = null

        @JvmStatic @Implementation fun panePorts(core: Long, block: String): String? =
            ports.takeIf { block == "block:one" && android.os.Looper.myLooper() != android.os.Looper.getMainLooper() }

        /** What `blockActions` answers for each block, as the core's JSON does (#1388), and the blocks it was asked for. A test clears both. */
        val blockActionLists = java.util.concurrent.ConcurrentHashMap<String, String>()
        val blockActionsAsked = CopyOnWriteArrayList<String>()

        @JvmStatic @Implementation fun blockActions(core: Long, block: String): String? {
            blockActionsAsked += block
            return blockActionLists[block].takeIf { android.os.Looper.myLooper() != android.os.Looper.getMainLooper() }
        }

        /**
         * The core's file row menu (#1394), as `VeloCore`'s calls answer it. Each hook null, the default, is a pane that
         * takes no menu (0), a remote that did not answer, a menu that is not current, a row that does not run and nothing
         * to close. A test that sets one puts it back.
         */
        @JvmStatic var rowAt: ((String, Float, Float) -> Long)? = null
        @JvmStatic var rowFetch: ((Long) -> String?)? = null
        @JvmStatic var rowCurrent: ((Long) -> Boolean)? = null
        @JvmStatic var rowRun: ((Long, Int) -> Boolean)? = null
        @JvmStatic var rowClose: ((Long) -> Unit)? = null

        @JvmStatic @Implementation fun rowMenuAt(core: Long, block: String, x: Float, y: Float): Long = rowAt?.invoke(block, x, y) ?: 0L

        @JvmStatic @Implementation fun rowMenu(core: Long, ticket: Long): String? =
            rowFetch?.invoke(ticket)?.takeIf { android.os.Looper.myLooper() != android.os.Looper.getMainLooper() }

        @JvmStatic @Implementation fun rowMenuRun(core: Long, ticket: Long, item: Int): Boolean = item >= 0 && (rowRun?.invoke(ticket, item) ?: false)

        @JvmStatic @Implementation fun rowMenuClose(core: Long, ticket: Long) {
            rowClose?.invoke(ticket)
        }

        @JvmStatic @Implementation fun rowMenuCurrent(core: Long, ticket: Long): Boolean = rowCurrent?.invoke(ticket) ?: false

        /**
         * Each forward asked of a core since a test last cleared it (#1330): the pane it goes through, the machine the
         * request names (null for `forwardOpen`, which takes the pane's own; "" for the server's) and the port. No
         * answer is a forward that failed.
         */
        val forwards = CopyOnWriteArrayList<Triple<String, String?, String>>()

        /** Each forward a core was asked to close, by its id, since a test last cleared it. */
        val forwardsClosed = CopyOnWriteArrayList<String>()

        @JvmStatic @Implementation fun forwardOpen(core: Long, block: String, host: String, port: Int): String? {
            forwards += Triple(block, null, "$host:$port")
            return null
        }

        @JvmStatic @Implementation fun forwardRequested(core: Long, block: String, rexHost: String, host: String, port: Int): String? {
            forwards += Triple(block, rexHost, "$host:$port")
            return null
        }

        /** Each forward a core was asked to restore (#1421), since a test last cleared it. */
        val forwardsRestored = CopyOnWriteArrayList<RestoreAsked>()

        /** Each ticket of a restore a core was told to allow, or no more, since a test last cleared it. */
        val forwardsRestorable = CopyOnWriteArrayList<Pair<Long, Boolean>>()

        /** The tickets each core allows now. As the real one does, it refuses a restore under any other, and a ticket is good for one. */
        private val allowedRestores = CopyOnWriteArraySet<Pair<Long, Long>>()

        /** What `forwardRestore` answers for the phone's port; null is a forward that failed. A test that sets it clears it. */
        @Volatile
        var restoreAnswer: ((Int) -> String?)? = null

        @JvmStatic @Implementation fun forwardRestore(core: Long, ticket: Long, server: String, rexHost: String, host: String, port: Int, localPort: Int): String? {
            forwardsRestored += RestoreAsked(server, rexHost, "$host:$port", localPort)
            if (!allowedRestores.remove(core to ticket)) return """{"status":"error","code":"Canceled"}"""
            return restoreAnswer?.invoke(localPort)
        }

        @JvmStatic @Implementation fun forwardRestorable(core: Long, ticket: Long, on: Boolean) {
            forwardsRestorable += ticket to on
            if (on) allowedRestores += core to ticket else allowedRestores -= core to ticket
        }

        /** How many times a core swept the tunnels its client left, since a test last cleared it. */
        val forwardSweeps = AtomicInteger()

        @JvmStatic @Implementation fun forwardSweep(core: Long): Boolean {
            forwardSweeps.incrementAndGet()
            return true
        }

        /** How many times a core was asked for its whole state again. */
        val stateRequests = AtomicInteger()

        @JvmStatic @Implementation fun requestState(core: Long) {
            stateRequests.incrementAndGet()
        }

        @JvmStatic @Implementation fun forwardClose(core: Long, id: String) {
            forwardsClosed += id
        }

        @Volatile
        var rexReply: ((String, String) -> String?)? = null

        /**
         * What `blockScope` answers as the session's scope (`expected` 0); another answer replaces the scope at the same session.
         * A new value ends the runs held, as the core ends them when its scope is invalidated, unless [rexScopeEndsHeld]
         * is off: then they stay held, as the run of a worker slow to return does. A running speaker is no dialog's
         * answer and the core keeps it on a scope change: its hold is left alone.
         */
        @Volatile
        var rexScopeEndsHeld = true
        @Volatile
        var rexScope: Long = 10L
            set(value) {
                if (field != value && rexScopeEndsHeld) {
                    val speaking = rexRuns.filter { it.third.contains("\"action\":\"speaker\"") }.map { it.first }.toSet()
                    rexHolds.forEach { (token, hold) -> if (token !in speaking) hold.countDown() }
                }
                field = value
            }

        /** The next rex block token: unique per run, so a late stop never reaches another run or test. */
        private val rexNextToken = AtomicLong(11L)

        /** Each rex block worker as (token, session, request), and each token whose `runBlock` call is still running, since a test last cleared them. */
        val rexRuns = CopyOnWriteArrayList<Triple<Long, String, String>>()
        val rexRunning = CopyOnWriteArrayList<Long>()

        /**
         * Requests whose worker stays running like a service until `stopBlock` (a guide or an audio stream), which a test
         * sets. A worker stopped before it starts returns at once.
         */
        @Volatile
        var rexHold: ((String, String) -> Boolean)? = null

        /** What a held run answers once it is stopped: null (the default), as a worker stopped here does. */
        @Volatile
        var rexHeldReply: String? = null

        /** What `blockStatus` answers for a running token, as the core's JSON does; null (the default) answers nothing. */
        @Volatile
        var rexStatus: ((Long) -> String?)? = null

        private val rexHolds = ConcurrentHashMap<Long, CountDownLatch>()
        private val rexStopped = CopyOnWriteArrayList<Long>()
        /** Each token reserved for a worker that has not entered `runBlock` yet, since a test last cleared them. */
        private val rexReserved = CopyOnWriteArrayList<Long>()

        /** Ends every held run with [answer], as a run that failed or that the remote ended answers by itself. */
        fun endRexHolds(answer: String? = null) {
            rexHeldReply = answer
            rexHolds.values.forEach { it.countDown() }
        }

        /** Whether the run of [token] is held open, as it is once its worker has entered `runBlock`: a test ends it only then. */
        fun holds(token: Long): Boolean = rexHolds.containsKey(token)

        /** Whether no rex worker is reserved or running: a test lets them finish before it resets the stand-ins. */
        fun settled(): Boolean = rexReserved.isEmpty() && rexRunning.isEmpty()

        /** Makes the next rex block token [token]: a new core after a reconnect counts its tokens from the start again. */
        fun nextToken(): Long = rexNextToken.get()

        /**
         * Makes the stand-in count tokens again from [token], as a new core after a reconnect does. A token it hands
         * out again was never stopped in that core, so the old stop is forgotten with it.
         */
        fun reuseToken(token: Long) {
            rexNextToken.set(token)
            rexStopped.removeAll { it >= token }
        }

        @JvmStatic
        @Implementation
        fun blockScope(core: Long, session: String, expected: Long): Long = when {
            expected == 0L -> rexScope
            expected == rexScope -> rexNextToken.getAndIncrement().also { rexReserved += it }
            else -> 0L
        }

        @JvmStatic
        @Implementation
        fun runBlock(core: Long, token: Long, session: String, request: String, archive: ByteArray?, fd: Int): String? {
            rexRunning += token
            rexReserved -= token
            rexRuns += Triple(token, session, request)
            return try {
                if (rexHold?.invoke(session, request) == true) {
                    val stop = CountDownLatch(1)
                    rexHolds[token] = stop
                    if (token in rexStopped) stop.countDown()
                    else try {
                        stop.await()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    rexHeldReply
                } else rexReply?.invoke(session, request)
            } finally {
                rexHolds.remove(token)
                rexRunning.remove(token)
            }
        }

        @JvmStatic
        @Implementation
        fun stopBlock(core: Long, token: Long) {
            if (token == 0L) {
                rexStopped.addAll(rexReserved)
                rexStopped.addAll(rexRunning)
                rexHolds.values.forEach { it.countDown() }
            } else {
                rexStopped += token
                rexHolds[token]?.countDown()
            }
        }

        @JvmStatic
        @Implementation
        fun blockStatus(core: Long, token: Long): String? = rexStatus?.invoke(token)

        /** Each guide step sent as (token, generation, step), since a test last cleared it, and what `blockStep` answers. */
        val rexSteps = CopyOnWriteArrayList<Triple<Long, Long, String>>()
        @Volatile
        var rexStepAnswer: (Long, Long, String) -> Boolean = { _, _, _ -> true }

        @JvmStatic
        @Implementation
        fun blockStep(core: Long, token: Long, generation: Long, step: String): Boolean {
            rexSteps += Triple(token, generation, step)
            return rexStepAnswer(token, generation, step)
        }

        /** Each PCM transfer as `token capture bytes`, since a test last cleared it; no bytes move unless a test says how many. */
        val rexPcm = CopyOnWriteArrayList<String>()
        @Volatile
        var rexPcmAnswer: (Boolean, ByteArray) -> Int = { _, _ -> 0 }

        @JvmStatic
        @Implementation
        fun blockPcm(core: Long, token: Long, data: ByteArray, capture: Boolean): Int {
            rexPcm += "$token $capture ${data.size}"
            return rexPcmAnswer(capture, data)
        }

        /** Puts the rex stand-ins back as a test finds them and releases any worker still held. */
        fun resetRex() {
            rexStopped.addAll(rexRunning)
            rexHolds.values.forEach { it.countDown() }
            rexReply = null
            rexHold = null
            rexHeldReply = null
            rexStatus = null
            rexScopeEndsHeld = true
            rexScope = 10L
            rexStepAnswer = { _, _, _ -> true }
            rexPcmAnswer = { _, _ -> 0 }
            rexRuns.clear()
            rexRunning.clear()
            rexReserved.clear()
            rexSteps.clear()
            rexPcm.clear()
            rexHolds.clear()
        }

        /** Each pane's text, by block, as a test sets it; a test that sets it clears it. */
        val paneText = mutableMapOf<String, String>()

        /** A pane's text, as a drag's ghost reads its first lines ([HostConnection.viewportText]): none for a pane no test gave one. */
        @JvmStatic @Implementation fun paneCopy(core: Long, block: String, viewport: Boolean): String = paneText[block] ?: ""

        /**
         * What `paneImageList` answers, as the core's JSON does (#1274); null, the default, is a pane that holds no list.
         * [imageAt] says what image lies under a point, by a test's own rule, and [imagePixels] what `paneImagePixels` answers by
         * image id (null: the terminal no longer holds it). A test that sets one clears it.
         */
        @Volatile var imageList: String? = null
        @Volatile var imageAt: ((String, Float, Float) -> String?)? = null
        @Volatile var imagePixels: ((Long) -> ByteArray?)? = null

        /** The side asked of each `paneImagePixels`, in px, since a test last cleared it. */
        val imageSides = CopyOnWriteArrayList<Int>()

        @JvmStatic @Implementation fun paneImageList(core: Long, block: String): String? = imageList
        @JvmStatic @Implementation fun paneImageAt(core: Long, block: String, x: Float, y: Float): String? = imageAt?.invoke(block, x, y)
        @JvmStatic @Implementation fun paneImagePixels(core: Long, block: String, id: Long, generation: Long, maxSide: Int): ByteArray? {
            imageSides += maxSide
            return imagePixels?.invoke(id)
        }

        /** UI tests stop at JNI; test_pane exercises the same key codes on a real Ghostty history. */
        @JvmStatic @Implementation fun paneCopyModeKey(core: Long, block: String, key: Int, extend: Boolean): Boolean {
            events += "copy-mode $block $key $extend"
            if (key == android.view.KeyEvent.KEYCODE_ESCAPE) selection = ""
            return true
        }

        /** What `paneJump` answers, as the real core's `Pane.jump` does: whether the jump moved anything. A test that
         *  sets it puts it back; false is a pane already at the end it jumped to (`Pane.jump`). */
        @JvmStatic var jumpMoves: Boolean = true

        @JvmStatic @Implementation fun paneJump(core: Long, block: String, to: Int): Boolean {
            events += "jump $block $to"
            return jumpMoves
        }

        var selection = ""
        @JvmStatic @Implementation fun paneSelectedText(core: Long, block: String): String = selection

        /** Each pane scale sent, as (block, scale, live), since a test last cleared it. */
        val paneScales = mutableListOf<Triple<String, Float, Boolean>>()

        /**
         * Scale, surface and fit of each block, and each copy mode key and jump, in order, since a test last cleared it:
         * `scale a`, `surface a`, `fit a`, `copy-mode a 92 false` (key code, Shift), `jump a 2` (`PaneJump`'s ordinal).
         */
        val events = mutableListOf<String>()

        @JvmStatic @Implementation fun paneScale(core: Long, block: String, scale: Float, live: Boolean) {
            paneScales += Triple(block, scale, live)
            events += "scale $block"
        }

        @JvmStatic @Implementation fun paneSurface(core: Long, block: String, surface: Surface?, w: Int, h: Int) {
            events += "surface $block"
        }

        /** Each session a `selectSession` named, since a test last cleared it. */
        val selected = mutableListOf<String>()
        /** Whether each of those asked for a waiting tab to be opened, since a test last cleared it. */
        val openWaiting = mutableListOf<Boolean>()

        @JvmStatic @Implementation fun selectSession(core: Long, sessionId: String, openWaiting: Boolean) {
            selected += sessionId
            this.openWaiting += openWaiting
        }

        /** The token an upload to a shell folder starts with: 0, none, unless a test sets it. */
        var shellUploadToken = 0L
        /** The name of each archive an upload handed the core, and each token it was told to cancel. */
        val shellUploads = CopyOnWriteArrayList<String>()
        val shellUploadCancels = CopyOnWriteArrayList<Long>()
        /** Where a test sets it, the upload's worker waits for it before it answers. */
        var shellUploadHold: CountDownLatch? = null

        @JvmStatic @Implementation fun shellUploadStart(core: Long): Long = shellUploadToken

        @JvmStatic @Implementation fun shellUploadCancel(core: Long, token: Long) {
            shellUploadCancels += token
            shellUploadHold?.countDown()
        }

        @JvmStatic @Implementation fun shellUpload(core: Long, epoch: Long, session: String, block: String, token: Long, name: String,
            archive: ByteArray, entries: Int, size: Int): String? {
            shellUploads += name
            shellUploadHold?.await(30, TimeUnit.SECONDS)
            return if (token in shellUploadCancels) null else """{"status":"ok","path":"/tmp/$name"}"""
        }

        fun resetShellUploads() {
            shellUploadHold?.countDown()
            shellUploadHold = null
            shellUploadToken = 0L
            shellUploads.clear()
            shellUploadCancels.clear()
        }

        /** What [composerTarget] answers for a pane: 0, no target, unless a test sets it and puts it back. */
        var composerTargetAnswer = 0L
        @JvmStatic @Implementation fun composerTarget(core: Long, session: String, block: String, requirePaste: Boolean): Long = composerTargetAnswer

        /** Each command sent, since a test last cleared it. */
        val commands = mutableListOf<String>()

        /** The same commands by the handle of the core they reached ([starts]): a test that tells cores apart clears it where it clears [commands]. */
        val commandsByCore = mutableMapOf<Long, MutableList<String>>()

        /** What [command] answers for each command, as the core's receipt of it: 0 (none) unless a test sets it and puts it back. */
        var receipt: (json: String) -> Long = { 0 }

        /** Runs as a command comes, before anything else is known of it: a test sees what was sent ahead of it. */
        var onCommand: (() -> Unit)? = null

        @JvmStatic @Implementation fun command(core: Long, json: String): Long {
            onCommand?.invoke()
            commands += json
            commandsByCore.getOrPut(core) { mutableListOf() }.add(json)
            if (json.contains("\"op\":\"fit\"")) json.substringAfter("\"block\":\"").substringBefore('"')
                .let { if (it.isNotEmpty()) events += "fit $it" }
            return receipt(json)
        }

        /** Each key a pane was sent, as (block, keyCode, action), since a test last cleared it. */
        val keys = mutableListOf<Triple<String, Int, Int>>()

        @JvmStatic @Implementation fun key(core: Long, block: String, keyCode: Int, metaState: Int, unicode: Int, action: Int, plain: Int) {
            keys += Triple(block, keyCode, action)
        }

        /** Each text a pane was sent, as (block, text), since a test last cleared it. */
        val texts = mutableListOf<Pair<String, String>>()

        @JvmStatic @Implementation fun sendText(core: Long, block: String, text: String): Boolean {
            texts += block to text
            return true
        }

        /** The pane the core says got what was typed since the person asked for it, as (the pane before, the new one). */
        var wentOn: Pair<String, String>? = null

        @JvmStatic @Implementation fun inputWentOn(core: Long, before: String, after: String) = wentOn == before to after

        /** The pane whose typing the core holds for a new one. */
        var heldPane: String? = null

        @JvmStatic @Implementation fun heldPane(core: Long): String? = heldPane

        /** Each composition a pane was given to show, as (block, text), since a test last cleared it. */
        val preedits = mutableListOf<Pair<String, String>>()

        @JvmStatic @Implementation fun panePreedit(core: Long, block: String, text: String) {
            preedits += block to text
        }

        /** This core has bracketed paste off. Only record multiline input once confirmed. */
        @JvmStatic @Implementation fun paste(core: Long, block: String, text: String, confirmed: Boolean): Boolean {
            if (!confirmed && text.any { it.isISOControl() && it != '\t' }) return false
            texts += block to text
            return true
        }

        /** Each set of demanded blocks sent, as the JSON `demandBlocks` takes, since a test last cleared it. */
        val demands = mutableListOf<String>()
        @JvmStatic @Implementation fun demandBlocks(core: Long, json: String) {
            demands += json
        }

        /**
         * What the download calls answer (`RemoteFileOpener`): [downloadBegin], [downloadFetch] and [downloadRelease]
         * of a test, as the core's (`Core.paneDownloadBegin` and the download of `native/src/rex/Download.zig`). The
         * defaults are a download that is not a file, nothing fetched and nothing released. A test that sets one puts
         * it back, as it puts back its recorded calls.
         */
        var downloadBegin: (block: String, path: String, ifNoneMatch: String?, generation: Long) -> String? =
            { _, _, _, _ -> """{"status":"error","code":"not_found"}""" }
        var downloadFetch: (ticket: String, fd: Int, announced: Long, generation: Long) -> Long = { _, _, _, _ -> -2L }
        var downloadRelease: (ticket: String, generation: Long) -> Boolean = { _, _ -> false }

        /** Each download begin asked, as `block path ifNoneMatch generation`, and each ticket fetched and released. */
        val downloads = mutableListOf<String>()

        @JvmStatic @Implementation fun downloadGeneration(core: Long): Long = 1L

        @JvmStatic @Implementation fun paneDownloadBegin(core: Long, block: String, path: String, ifNoneMatch: String?, generation: Long): String? {
            downloads += "begin $block $path ${ifNoneMatch ?: "-"} $generation"
            return downloadBegin(block, path, ifNoneMatch, generation)
        }

        @JvmStatic @Implementation fun downloadFetch(core: Long, ticket: String, fd: Int, announced: Long, generation: Long): Long {
            downloads += "fetch $ticket ${fd >= 0} $announced $generation"
            return downloadFetch(ticket, fd, announced, generation)
        }

        @JvmStatic @Implementation fun downloadRelease(core: Long, ticket: String, generation: Long): Boolean {
            downloads += "release $ticket $generation"
            return downloadRelease(ticket, generation)
        }

        @JvmStatic @Implementation fun downloadCancel(core: Long) {
            downloads += "cancel"
        }

        /** The blocks whose pane holds its latest screen, as a test says them (#511); none until it does. */
        val ready = mutableSetOf<String>()

        @JvmStatic @Implementation fun paneReady(core: Long, block: String): Boolean = block in ready

        /** The frames each block's pane has drawn, as a test says them (#511); 0 for a block it does not list. */
        val swaps = mutableMapOf<String, Long>()

        @JvmStatic @Implementation fun paneSwaps(core: Long, block: String): Long = swaps[block] ?: 0L

        /**
         * Which pane of each block this is, as a test says them (#532): the number a test moves to stand for the pane
         * of the block made anew. The core numbers its panes from 1, so the card reads 0 as no pane at all for the
         * block (a pane on its way out, #532); the answer here is 1 until a test moves the number, and a test's
         * numbers only go up when it does.
         */
        val generations = mutableMapOf<String, Long>()

        @JvmStatic @Implementation fun paneGeneration(core: Long, block: String): Long = generations[block] ?: 1L

        /** The block of each `panePreview`, in the order of the calls (#511): a pane's view gave its surface to be drawn on, with nothing taken. Robolectric's views have no surface, so it is not looked at. */
        val previews = mutableListOf<String>()
        @JvmStatic @Implementation fun panePreview(core: Long, block: String, surface: Surface?, w: Int, h: Int, minimized: Boolean) {
            previews += block
        }

        /** Each pan a pane was sent, as `block dx dy x y`, since a test last cleared it (#542). */
        val pans = mutableListOf<String>()
        @JvmStatic @Implementation fun panePan(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
            pans += "$block $dxPx $dyPx $xPx $yPx"
        }

        /** Each pointer's scroll a pane was sent, as `block dx dy x y`, since a test last cleared it (#554): no pan, so that the core can tell the two apart. */
        val pointerScrolls = mutableListOf<String>()
        @JvmStatic @Implementation fun panePointerScroll(core: Long, block: String, dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
            pointerScrolls += "$block $dxPx $dyPx $xPx $yPx"
        }

        /** Cores passed to `destroy`, plus an optional hook [onDestroy] for lock-contention tests (#911). */
        val destroyedCores = CopyOnWriteArrayList<Long>()
        @Volatile var onDestroy: (() -> Unit)? = null
        /** Each core that was told that its connection is being destroyed. */
        val coresRetired = CopyOnWriteArrayList<Long>()

        @JvmStatic @Implementation fun retireCloses(core: Long): Long {
            coresRetired += core
            return 0
        }

        @JvmStatic @Implementation fun destroy(core: Long) {
            onDestroy?.invoke()
            destroyedCores += core
            allowedRestores.removeIf { it.first == core }
        }

        /**
         * Each `paneFind` call recorded as `block:needle:direction:topInsetPx:options`, plus an
         * optional hook [onPaneFind] for concurrency tests (#911). Never fakes native search
         * answers for UI tests: returns 0L (Robolectric's default for unshadowed Long methods).
         * A test that sets [onPaneFind] clears it in `finally`.
         */
        val finds = CopyOnWriteArrayList<String>()
        @Volatile var onPaneFind: (() -> Unit)? = null
        @JvmStatic @Implementation fun paneFind(core: Long, block: String, needle: String, direction: Int, topInsetPx: Int, options: Int): Long {
            finds += "$block:$needle:$direction:$topInsetPx:$options"
            onPaneFind?.invoke()
            return 0L
        }
    }
}

/** The package [ShadowVeloCore] needs instrumented: VeloCore's. */
const val CorePackage = "io.github.yhzion.velo.core"

/** A composer send as [ShadowVeloCore] was asked for it. */
data class ComposerSend(val block: String, val text: String, val names: List<String>, val submit: Boolean)

private val stateJson = Json { encodeDefaults = true }

/**
 * A real [HostConnection] to [url] over [ShadowVeloCore], showing [state] as if the core had
 * published it: the state goes through [HostConnection.onState], as the core's does, and is applied
 * on the main thread's next turn.
 */
fun fakeConnection(context: Context, state: UiState, url: String = "https://${state.server}.example.ts.net"): HostConnection {
    val prefs = context.getSharedPreferences("fake-core", Context.MODE_PRIVATE)
    val env = CoreEnv(emptyArray(), 1f, context.resources.displayMetrics.density, GlyphRasterizer(context.assets), Settings(prefs), HostStore(prefs))
    return HostConnection(url, env, initiallyParked = false, onConnectivityChanged = {}).also { it.publish(state) }
}

/** This connection shows [state] as if the core had published it: applied on the main thread's next turn. */
private val published = java.util.Collections.synchronizedMap(java.util.WeakHashMap<HostConnection, Long>())

/** The first state of a connection is generation 1, as the core's is: its accumulator starts at 0. */
fun HostConnection.publish(state: UiState) {
    val gen = (published[this] ?: 0L) + 1
    published[this] = gen
    onState(gen, true, stateJson.encodeToString(UiState.serializer(), state))
}

/** A [fakeConnection] for this composition, destroyed when it leaves. */
@Composable
fun rememberFakeConnection(state: UiState): HostConnection {
    val context = LocalContext.current
    val conn = remember(state) { fakeConnection(context, state) }
    DisposableEffect(conn) { onDispose { conn.destroy() } }
    return conn
}
