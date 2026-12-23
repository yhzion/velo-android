package io.github.yhzion.velo.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.StateChip
import io.github.yhzion.velo.ui.theme.Status
import io.github.yhzion.velo.ui.theme.VeloDialog
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The first control API revision whose servers can offer Rex audio blocks (`audio_revision` in the native core). */
internal const val AUDIO_API_REVISION = 40L

private const val permission = Manifest.permission.RECORD_AUDIO
internal fun Context.canRecord() = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

/** The phone's audio device of one stream while the remote says it is ready. */
internal interface RexAudioOutput {
    /** Opens the device on a thread of its own; [RexAudioRun] closes it from the main thread. */
    fun start()

    fun close()
}

/**
 * Makes the device of one stream, of the flavor [capture] names, which reads what the remote sent or writes what
 * the phone recorded through [pcm]. A test passes one whose devices only record what was asked of them.
 */
internal fun interface RexAudioOutputFactory {
    fun open(context: Context, capture: Boolean, pcm: (ByteArray) -> Int, stopped: (String) -> Unit, held: (Boolean) -> Unit): RexAudioOutput
}

private val phoneOutput = RexAudioOutputFactory { context, capture, pcm, stopped, held ->
    RexAudioDevice(context, capture, pcm, stopped, held)
}

/**
 * Packets that one look reads from the remote before the speaker opens: the ring in the core holds five, so two of
 * its fills. More would keep sound that is already stale; fewer could lose the start of what is played.
 */
internal const val SpeakerLookReads = 10

/** Whether the first [count] bytes of [bytes] hold anything but digital silence. */
private fun sounds(bytes: ByteArray, count: Int): Boolean {
    for (i in 0 until count) if (bytes[i] != 0.toByte()) return true
    return false
}

/**
 * The Rex audio streams of one connection: one microphone and one speaker. A speaker someone starts
 * from the Rex Audio page keeps playing after they leave the page, look at another session or open
 * another dialog, until they stop it, the link ends or Velo leaves the screen. A microphone started there
 * stops with its page. Both run whatever the switches in Settings say: those are for the streams [auto] opens.
 * The workspace holds this beside its connection, so that no dialog owns a stream.
 *
 * [speakerDeclined] and [microphoneDeclined] are the ids of the sessions in which the person answered no. Settings
 * holds them, because a no outlives the workspace and with it this object.
 */
internal class RexAudioRuns(
    private val conn: HostConnection,
    context: Context,
    private val output: RexAudioOutputFactory = phoneOutput,
    speakerDeclined: MutableSet<String> = mutableSetOf(),
    microphoneDeclined: MutableSet<String> = mutableSetOf(),
) {
    val microphone = RexAudioRun(conn, context, capture = true, output = output)
    val speaker = RexAudioRun(conn, context, capture = false, output = output)

    /** Whether a stream of this connection runs, whoever opened it. */
    val running: Boolean get() = microphone.running || speaker.running

    /**
     * What serves the remote's Rex Microphone and Rex Speaker without the person opening Rex Blocks (#1276), each only
     * while its switch in Settings is on (#1289).
     */
    val auto = RexAudioAuto(this, speakerDeclined, microphoneDeclined)

    /** Ends both streams when Velo leaves its screen, its workspace or its link. */
    fun stopAll() {
        microphone.stopInternal()
        speaker.stopInternal()
    }

    /** Ends both streams on the person's word: each says "Stopped." unless the remote names another reason. */
    fun stopAllByUser() {
        auto.stoppedByUser(capture = true)
        auto.stoppedByUser(capture = false)
        microphone.stopInternal()
        speaker.stopInternal()
    }

    /** The person stopped the microphone: the automatic service leaves it alone until they look at another session. */
    internal fun stopMicrophoneByUser() {
        auto.stoppedByUser(capture = true)
        microphone.stopInternal()
    }

    internal fun stopSpeakerByUser() {
        auto.stoppedByUser(capture = false)
        speaker.stopInternal()
    }

    /**
     * The audio page is left. Its microphone by hand ends, and so does the sending the page asked of an automatic
     * one.
     */
    internal fun pageLeft() {
        auto.pageLeft()
        if (microphone.running && (!microphone.automatic || microphone.autoForce)) microphone.stopInternal()
    }

    /** The person tapped "Send microphone" on the audio page. */
    internal fun sendMicrophoneFromPage() = auto.sendFromPage()

    /** The audio page started a stream by hand: what stopped that flavor before is theirs to start at once. */
    internal fun manualStarted(capture: Boolean) = auto.manualStarted(capture)
}

/** Velo leaving the screen ends the Rex audio streams. A dialog over the page does not: that is how the microphone's permission is asked. */
internal fun rexAudioLifetime(stop: () -> Unit) =
    LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }

/** The command palette's rows for streams that work outside their page, and none while none does. */
internal fun rexAudioCommands(runs: RexAudioRuns, enabled: Boolean): List<PaletteCommand> = listOfNotNull(
    runs.microphone.takeIf { it.sending || it.autoForce || (!it.automatic && it.running) }?.let {
        PaletteCommand("Stop Rex Microphone", enabled) { runs.stopMicrophoneByUser() }
    },
    runs.speaker.takeIf { it.running && (!it.automatic || it.sending || it.requesting) }?.let {
        PaletteCommand("Stop Rex Speaker", enabled) { runs.stopSpeakerByUser() }
    },
)

/**
 * How the automatic service may open a stream again after one ended.
 *
 * Some ends say that trying again is of no use for now, so the flavor is left alone:
 * - The server has no stream of this flavor (`Unsupported`, `NoHelper`), until the person starts the flavor by
 *   hand or gives the microphone their answer again.
 * - The person stopped this flavor, or took back the microphone's answer, until they look at another session or
 *   start the flavor themselves.
 * - Another client holds the remote's device: it took the block (`NotOwner`); or three streams in a row were ended
 *   as busy within a minute; or three in a row were closed without a reason within a minute. Two clients that each
 *   open a stream again would otherwise end each other's forever. The device is left to that client until the person
 *   looks at another session, starts the flavor themselves, or comes back to Velo.
 *
 * The other ends wait, and are then tried again:
 * - A stream that lost its race with the link's reconnect or a changed block (`TargetChanged`, `NotConnected`) is
 *   opened again a quarter of a second later, up to [RaceLimit] times in a row.
 * - A stream ended because the remote's device was busy (`Busy`) waits [BusyPause]. Ends more than [BusyWindow]
 *   apart are separate occasions.
 * - Any other end, with a reason this list does not name or with none at all (`Closed`), waits [ErrorPause], then
 *   twice that, and so on up to [LongestPause]. The count starts over once a stream has reached this phone.
 *
 * All of this is forgotten while the flavor's switch in Settings is off, so a flavor turned on again starts fresh.
 */
internal class RexAudioRetry {
    private var unsupported = false
    private var held = false
    private var yielded = false
    private var busy = 0
    private var busyAt = 0L
    private var closed = 0
    private var closedAt = 0L
    private var races = 0
    private var failures = 0
    private var retryAt = 0L

    /**
     * A stream ended with the remote's [code], at [now]. Returns whether this end gave the remote's device to
     * another client, who holds it from now on. A start that fails while another client holds it is no takeover.
     */
    fun ended(code: String, now: Long): Boolean {
        val wasYielded = yielded
        when (code) {
            "Unsupported", "NoHelper" -> unsupported = true
            "NotOwner" -> yielded = true
            "Busy" -> {
                busy = occasion(now, busyAt, busy)
                busyAt = now
                if (busy >= BusyLimit) yielded = true else retryAt = now + BusyPause
            }
            "Closed" -> {
                closed = occasion(now, closedAt, closed)
                closedAt = now
                failed(now)
                if (closed >= ClosedLimit) yielded = true
            }
            "TargetChanged", "NotConnected" -> {
                races++
                if (races <= RaceLimit) retryAt = now + RacePause else failed(now)
            }
            else -> failed(now)
        }
        return yielded && !wasYielded
    }

    /** The number of an occasion at [now]: one when the last one is longer ago than [BusyWindow], else one more. */
    private fun occasion(now: Long, last: Long, count: Int) = if (now - last >= BusyWindow) 1 else count + 1

    private fun failed(now: Long) {
        failures++
        retryAt = now + minOf(ErrorPause shl minOf(failures - 1, Doublings), LongestPause)
    }

    /** A stream reached this phone: what ended before it is history, and the counts start over. */
    fun reached() {
        races = 0
        failures = 0
    }

    /** Whether a stream may be opened at [now]. */
    fun mayOpen(now: Long) = !unsupported && !held && !yielded && now >= retryAt

    /** The person stopped this flavor, or took back the microphone's answer. */
    fun hold() {
        held = true
    }

    /**
     * The person started this flavor themselves, gave their answer again, or turned its switch off: what kept it
     * closed before counts no more.
     */
    fun release() {
        unsupported = false
        held = false
        yielded = false
        busy = 0
        closed = 0
        races = 0
        failures = 0
        retryAt = 0L
    }

    /** Velo came back to its screen: a device another client held is asked for again, and what ended before is another spell. */
    fun resumed() {
        yielded = false
        busy = 0
        closed = 0
    }

    /** Another session is shown: what was stopped or fought over belonged to the last one. */
    fun sessionChanged() {
        held = false
        yielded = false
        busy = 0
        closed = 0
        races = 0
        failures = 0
        retryAt = 0L
    }

    private companion object {
        const val RacePause = 250L
        const val RaceLimit = 10
        const val BusyLimit = 3
        const val BusyPause = 3_000L
        const val BusyWindow = 60_000L
        const val ClosedLimit = 3
        const val ErrorPause = 5_000L
        const val Doublings = 4
        const val LongestPause = 60_000L
    }
}

/**
 * Serves the remote's Rex Microphone and Rex Speaker without the person opening Rex Blocks (#1276). Each is served
 * only while the person's switch for it in Settings is on; both are off until they turn them on (#1289).
 *
 * The remote's devices exist only while a stream of this phone is open, so this keeps one stream of
 * each flavor that is switched on for the shown session. The phone's microphone and speaker stay off until the
 * person accepts, at the moment a program on the remote asks for one: the speaker asks before the phone
 * plays sound, and the microphone asks before it sends what the phone hears. A yes lasts as long as that request:
 * a program that plays or records again is asked about again, as is one whose sound comes back after a long silence,
 * and a stream that ends is opened again by [RexAudioRetry]. "Send microphone" on the Rex Audio page is a word for one
 * open stream.
 *
 * A no holds for the session it was given in. The stream ends with it, so that a remote whose default output is
 * Rex Speaker plays on its own device again and no program there records silence. In that session the device is
 * neither opened nor asked about again until the person starts it by hand or turns its switch off and on. The
 * sessions with a no are in [speakerDeclined] and [microphoneDeclined], which belong to Settings: a no outlasts a look
 * at another session or remote and Velo's time off screen, and turning the switch off forgets it for every session,
 * even while no workspace is on screen.
 */
internal class RexAudioAuto(
    private val runs: RexAudioRuns,
    private val speakerDeclined: MutableSet<String>,
    private val microphoneDeclined: MutableSet<String>,
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    /** The microphone question this service put on screen, while it waits for the person. */
    var asked: LinkQuestion? = null
        private set

    /** The speaker question this service put on screen, while it waits for the person. */
    var askedSpeaker: LinkQuestion? = null
        private set

    /**
     * The token of the stream the Rex Audio page said "Send microphone" for. It is cleared when that stream ends and
     * when the page is left: a new core after a reconnect counts its tokens from the start again, so a later stream
     * can carry the same one.
     */
    private var pageFor = 0L

    /**
     * Android's microphone permission was refused: the stopped microphone is left alone until the person starts it
     * by hand, says yes or turns its switch off.
     */
    private var micDenied = false
    private var pendingRecord = false

    private val speakerRetry = RexAudioRetry()
    private val micRetry = RexAudioRetry()
    /** How many ends of each stream this service has read: each end is read once, whatever its reason and whatever started or ended before it. */
    private var speakerEnds = 0
    private var micEnds = 0
    private var lastMicDevice: String? = null

    private var session: String? = null
    private var notify: ((String) -> Unit)? = null

    /**
     * The person stopped a stream by hand: the service leaves that flavor alone until they look at another session
     * or start it themselves.
     */
    fun stoppedByUser(capture: Boolean) {
        if (capture) {
            micRetry.hold()
            pageFor = 0L
            pendingRecord = false
            runs.microphone.autoAllowed = false
        } else {
            speakerRetry.hold()
            runs.speaker.autoAllowed = false
        }
    }

    /**
     * A stream started from the audio page is the person's own: the end of that stream is news, what stopped it
     * before is theirs to start at once, and it takes back their no in this session.
     */
    fun manualStarted(capture: Boolean) {
        if (capture) releaseMicrophone() else releaseSpeaker()
    }

    /** The person answered the microphone's question with yes: the phone sends while this program records. */
    fun allowMicrophone() {
        releaseMicrophone()
        runs.microphone.autoAllowed = true
    }

    /** The person answered the speaker's question with yes: the phone plays while this program plays. */
    fun allowSpeaker() {
        releaseSpeaker()
        runs.speaker.autoAllowed = true
    }

    /** What kept the microphone closed in the shown session counts no more: a no, Android's refusal, or an earlier end. */
    private fun releaseMicrophone() {
        session?.let { microphoneDeclined -= it }
        forgetMicrophoneEnds()
    }

    /** What kept the microphone closed other than a no counts no more: Android's refusal, or an earlier end. */
    private fun forgetMicrophoneEnds() {
        micDenied = false
        pendingRecord = false
        micRetry.release()
    }

    /** What kept the speaker closed in the shown session counts no more: a no, or an earlier end. */
    private fun releaseSpeaker() {
        session?.let { speakerDeclined -= it }
        speakerRetry.release()
    }

    /**
     * The person tapped "Send microphone" on the audio page: the stream that is open sends at once. That word is
     * for that stream alone.
     */
    fun sendFromPage() {
        pageFor = runs.microphone.token
        micRetry.release()
        pendingRecord = false
        runs.microphone.autoAllowed = true
        runs.microphone.autoForce = true
    }

    /** Android's answer to the microphone permission the question led to. */
    fun onRecordPermission(granted: Boolean) {
        if (!pendingRecord) return
        pendingRecord = false
        if (granted) {
            allowMicrophone()
            return
        }
        micDenied = true
        micRetry.hold()
        val said = "Microphone access denied. Nothing was sent."
        runs.microphone.stopInternal(said)
        runs.microphone.message = said
        notify?.invoke(said)
    }

    /** The Rex Audio page is left: a microphone the page sent by hand ends too. */
    fun pageLeft() {
        pageFor = 0L
        val mic = runs.microphone
        if (mic.running && (!mic.automatic || mic.autoForce)) stoppedByUser(capture = true)
    }

    /**
     * Velo came back to its screen: a device another client held is asked for again, and a device still held after
     * that is told of again. An end that landed while Velo was away counts as read: the person is back, so the next
     * step reads no takeover in it.
     */
    fun resumed() {
        speakerRetry.resumed()
        micRetry.resumed()
        speakerEnds = runs.speaker.ends
        micEnds = runs.microphone.ends
    }

    /**
     * One step, taken on the main thread while the workspace is composed: [makePanel] is the shown
     * session's scope, [shown] says its workspace is the one drawn and [active] that Velo is resumed, and [canAsk] that no dialog covers
     * it. [speakerOn] and [microphoneOn] are the person's switches in Settings. [question] is the link question on
     * screen and [ask] shows or clears it.
     */
    fun sync(
        makePanel: () -> RexPanel?, session: String?, shown: Boolean, active: Boolean, canAsk: Boolean,
        speakerOn: Boolean, microphoneOn: Boolean,
        question: LinkQuestion?, ask: (LinkQuestion?) -> Unit, remote: String,
        canRecord: Boolean, requestRecord: () -> Unit, notice: (String) -> Unit,
    ) {
        notify = notice
        select(session)
        // The question on screen, as this step leaves it: only one question is asked at a time, and one that is
        // withdrawn makes room for the other device's.
        var onScreen = question
        // A switch that is off counts even while the workspace is not shown: the stream this service opened ends, its
        // question leaves, and what ended before is forgotten. Settings forgets each no itself as the switch goes off.
        // A stream the person started by hand goes on.
        if (!speakerOn) {
            runs.speaker.stopIfAuto()
            speakerRetry.release()
            onScreen = withdrawSpeaker(onScreen, ask)
        }
        if (!microphoneOn) {
            runs.microphone.stopIfAuto()
            forgetMicrophoneEnds()
            onScreen = withdrawMic(onScreen, ask)
        }
        // The person answered, or another question took the screen: it waits here no more.
        if (asked != null && question !== asked) asked = null
        if (askedSpeaker != null && question !== askedSpeaker) askedSpeaker = null
        if (session == null || !shown) {
            runs.microphone.stopIfAuto()
            runs.speaker.stopIfAuto()
            withdraw(onScreen, ask)
            return
        }
        if (!active) {
            withdraw(onScreen, ask)
            return
        }
        val panel = makePanel()
        if (panel == null || !panel.usable()) {
            withdraw(onScreen, ask)
            return
        }
        val time = now()
        val shownSession = session

        val speaker = runs.speaker
        val serveSpeaker = speakerOn && shownSession !in speakerDeclined
        if (speaker.running && speaker.automatic && speaker.autoSession != session) speaker.stopInternal()
        if (speaker.running && speaker.status.ready) speakerRetry.reached()
        speakerEnds = readEnd(speaker, speakerEnds) { code ->
            if (speakerRetry.ended(code, time)) notice(heldByAnother("Rex Speaker", remote, code, serveSpeaker))
        }
        // An end read with the switch off is told of and then forgotten too: the workspace's timer may rest after this
        // step, and the next one may find the switch on.
        if (!speakerOn) speakerRetry.release()
        if (!speaker.running && serveSpeaker && speakerRetry.mayOpen(time)) speaker.startAuto(panel)
        if (speaker.running && speaker.automatic) {
            // A program on the remote is playing sound: the person is asked before the phone plays it, for each program
            // until they say no. The stream keeps the yes only while that request goes on and ends it itself when the
            // program stops or has been silent for long.
            speaker.refreshRequesting(time)
            if (!speaker.requesting) onScreen = withdrawSpeaker(onScreen, ask)
            else if (!speaker.autoAllowed && askedSpeaker == null && canAsk && onScreen == null) {
                lateinit var q: LinkQuestion
                q = LinkQuestion(
                    "Play sound?",
                    "A program on $remote is playing sound.\n\nPlay it on this phone's speaker? If you cancel, Velo doesn't ask again in this session.",
                    confirm = "Play sound",
                    dismissed = {
                        if (askedSpeaker === q) askedSpeaker = null
                        speakerDeclined += shownSession
                        speaker.stopIfAuto()
                    },
                    open = {
                        if (askedSpeaker === q) askedSpeaker = null
                        allowSpeaker()
                    },
                )
                askedSpeaker = q
                onScreen = q
                ask(q)
            }
        } else {
            onScreen = withdrawSpeaker(onScreen, ask)
        }

        val mic = runs.microphone
        val serveMic = microphoneOn && shownSession !in microphoneDeclined
        if (mic.running && mic.automatic && mic.autoSession != session) mic.stopInternal()
        // The stream the page spoke for ended: its word ended with it, whatever token the next one carries.
        if (!mic.running) pageFor = 0L
        if (mic.running && mic.status.ready) micRetry.reached()
        micEnds = readEnd(mic, micEnds) { code ->
            if (micRetry.ended(code, time)) notice(heldByAnother("Rex Microphone", remote, code, serveMic))
        }
        // As the speaker's: an end read with the switch off does not keep the microphone closed once it is on.
        if (!microphoneOn) micRetry.release()
        if (mic.running && mic.automatic) {
            // The stream keeps the yes only while the program records and ends it itself when the program stops; the
            // page's word holds for the stream it was said on.
            mic.refreshRequesting(time)
            val recording = mic.requesting
            if (!recording) {
                // The program that recorded stopped: Android's permission question that was not answered goes with it.
                pendingRecord = false
            }
            // An answer this phone cannot honor is no answer: Android's microphone permission may have been given for
            // one time only or taken away since, and the question is where its request comes from: so it is asked again.
            val allowed = (mic.autoAllowed && canRecord) || mic.token == pageFor
            mic.autoAllowed = allowed
            val failed = mic.deviceFailure
            if (failed != null) {
                // Capture stopped on the phone, such as when its permission was revoked: nothing is sent, and the
                // stream that made the remote's device is ended so a program there does not record silence.
                if (failed != lastMicDevice) {
                    lastMicDevice = failed
                    micRetry.hold()
                    mic.stopInternal(failed)
                    notice(failed)
                    if (!canRecord) mic.autoAllowed = false
                }
            } else if (mic.status.ready && mic.status.active) {
                if (allowed) withdrawMic(onScreen, ask)
                else if (!micDenied && !pendingRecord && asked == null && canAsk && onScreen == null) {
                    lateinit var q: LinkQuestion
                    q = LinkQuestion(
                        "Send microphone?",
                        "A program on $remote is recording from Rex Microphone.\n\nSend this phone's microphone to $remote while it records? If you cancel, Velo doesn't ask again in this session.",
                        confirm = "Send microphone",
                        dismissed = {
                            if (asked === q) asked = null
                            pendingRecord = false
                            microphoneDeclined += shownSession
                            mic.stopIfAuto()
                        },
                        open = {
                            if (asked === q) asked = null
                            if (canRecord) allowMicrophone()
                            else {
                                pendingRecord = true
                                requestRecord()
                            }
                        },
                    )
                    asked = q
                    ask(q)
                }
            } else {
                lastMicDevice = null
                withdrawMic(onScreen, ask)
            }
        } else {
            lastMicDevice = null
            withdrawMic(onScreen, ask)
        }
        if (!mic.running && serveMic && !micDenied && micRetry.mayOpen(time)) mic.startAuto(panel)
    }

    /** Reads what ended a stream, once per end: the caller sets its next try from it. Returns how many ends were read. */
    private fun readEnd(run: RexAudioRun, read: Int, onEnd: (String) -> Unit): Int {
        if (run.ends == read) return read
        run.failureCode?.let(onEnd)
        return run.ends
    }

    /**
     * What the person is told when another client holds one of the remote's devices. Velo takes the device back by
     * itself only when this service [serves] it.
     */
    private fun heldByAnother(device: String, remote: String, code: String, serves: Boolean): String {
        val what = if (code == "NotOwner") "Another device took over $device on $remote."
        else "Another device on $remote keeps closing the $device stream."
        return if (serves) "$what Velo serves it again when you come back or switch session." else what
    }

    private fun select(next: String?) {
        if (next == session) return
        session = next
        speakerRetry.sessionChanged()
        micRetry.sessionChanged()
        lastMicDevice = null
        pendingRecord = false
        runs.microphone.stopIfAuto()
        runs.speaker.stopIfAuto()
    }

    /** Takes the microphone's question back, and off the screen if it is [onScreen]. Returns what is left on screen. */
    private fun withdrawMic(onScreen: LinkQuestion?, ask: (LinkQuestion?) -> Unit): LinkQuestion? {
        val q = asked ?: return onScreen
        asked = null
        if (onScreen !== q) return onScreen
        ask(null)
        return null
    }

    /** Takes the speaker's question back, as [withdrawMic]. */
    private fun withdrawSpeaker(onScreen: LinkQuestion?, ask: (LinkQuestion?) -> Unit): LinkQuestion? {
        val q = askedSpeaker ?: return onScreen
        askedSpeaker = null
        if (onScreen !== q) return onScreen
        ask(null)
        return null
    }

    /** Clears every question this service put on screen. */
    private fun withdraw(onScreen: LinkQuestion?, ask: (LinkQuestion?) -> Unit) {
        withdrawSpeaker(withdrawMic(onScreen, ask), ask)
    }
}
/**
 * One audio stream of [RexAudioRuns]: its token, what the remote last said of it, and the phone's
 * audio device while the remote says it is ready. It follows its run to the end, wherever the person
 * goes meanwhile, so its lifetime is not the page's that started it.
 */
internal class RexAudioRun internal constructor(
    private val conn: HostConnection, private val context: Context, val capture: Boolean,
    private val output: RexAudioOutputFactory,
) {
    var token by mutableStateOf(0L)
        private set
    val running get() = token != 0L
    var status by mutableStateOf(RexStatus())
        internal set
    var message by mutableStateOf<String?>(null)
        internal set

    /** The automatic service opened this stream, rather than a tap on the audio page. */
    var automatic by mutableStateOf(false)
        private set

    /** The session an automatic stream serves, to follow the one shown. */
    var autoSession by mutableStateOf<String?>(null)
        private set

    /** Whether the automatic microphone may send, and whether the page asked it to send before a program records. The page reads the first. */
    var autoAllowed by mutableStateOf(false)
    var autoForce by mutableStateOf(false)

    /**
     * Whether a program on the remote asks for this phone's device now: records from the microphone, or plays sound for
     * the speaker. Only sound that arrived begins the speaker's request; silence in it does not end it while the
     * remote says that the program plays, unless it lasts for [LongPause]. Kept current by the stream's own look, so
     * the page and the service read a value Compose sees change.
     */
    var requesting by mutableStateOf(false)
        private set

    /** The phone's audio device is open: the microphone sends or the speaker plays. */
    var sending by mutableStateOf(false)
        private set

    /** The device stopped while the stream stays open, such as another app's sound; it waits for the program to stop. */
    var deviceFailure by mutableStateOf<String?>(null)
        private set

    /**
     * The code the last run ended with, for the automatic service to decide whether to try again. [closed] when the
     * remote ended the stream and named no reason; nothing when the person stopped it.
     */
    var failureCode by mutableStateOf<String?>(null)
        private set

    /** How many times a stream ended here, with a reason or without: the automatic service reads each end once. */
    var ends = 0
        private set

    private var stopping = false
    private var deviceGeneration = 0
    private var deviceFailedAt = 0L

    /** Another app's sound has the audio focus: the stream goes on, and nothing is played until it returns. */
    var held by mutableStateOf(false)
        private set
    private val main = Handler(Looper.getMainLooper())
    private var device: RexAudioOutput? = null
    private val tick = Runnable { follow() }

    /** Sound that arrived before the speaker opened. Filled on the main thread while no device is open, emptied by the device's thread. */
    private val preRoll = ConcurrentLinkedQueue<ByteArray>()

    /**
     * When sound last arrived for this stream: sound begins the automatic speaker's request, the speaker stays open a
     * moment after it, until the remote agrees, and a long time without any ends the request. Zero while none arrived
     * yet.
     */
    private val lastDataAt = AtomicLong()

    /** What one look reads from the remote before the speaker opens. */
    private val look = ByteArray(Packet)

    /** Starts the stream on the session [panel] was opened on; only a live scope of that session's dialog may start one. */
    fun start(panel: RexPanel) = start(panel, automatic = false, allowed = false)

    internal fun startAuto(panel: RexPanel) = start(panel, automatic = true, allowed = false)

    private fun start(panel: RexPanel, automatic: Boolean, allowed: Boolean) {
        if (running) return
        message = null
        status = RexStatus()
        requesting = false
        stopping = false
        held = false
        deviceFailure = null
        failureCode = null
        autoForce = false
        sending = false
        preRoll.clear()
        lastDataAt.set(0L)
        this.automatic = automatic
        autoSession = if (automatic) panel.session else null
        autoAllowed = automatic && capture && allowed
        val kind = if (capture) "microphone" else "speaker"
        token = panel.start(buildJsonObject { put("action", kind) }.toString(), null, -1, ::ended)
        if (token == 0L) {
            status = RexStatus()
            ends++
            failureCode = if (panel.usable()) "BadAnswer" else "TargetChanged"
            message = if (panel.usable()) rexFailure(null) else rexFailure("TargetChanged")
        } else main.postDelayed(tick, QuickLook)
    }

    internal fun stopInternal(reason: String = "Stopped.", failed: Boolean = false) {
        if (!running || stopping) return
        stopping = true
        requesting = false
        status = RexStatus()
        message = reason
        failureCode = if (failed) "Device" else null
        conn.stopRexBlock(token)
        closeDevice()
    }

    /** Ends this stream when the automatic service opened it, and nothing else. */
    internal fun stopIfAuto() {
        if (running && automatic) stopInternal()
    }

    private fun follow() {
        val id = token
        if (id == 0L || stopping) return
        conn.rexStatus(id)?.let { text ->
            val next = runCatching { blockJson.decodeFromString<RexStatus>(text) }.getOrNull()
            if (next == null) {
                stopInternal(rexFailure("BadAnswer"), failed = true); return
            }
            status = next
        }
        val now = SystemClock.uptimeMillis()
        // A failure of the phone's device belongs to one use of the remote's device: the next one tries again.
        if (deviceFailure != null && !status.active && now - deviceFailedAt >= FailureHold) deviceFailure = null
        // The remote says a program plays only once it has played for a moment. The sound that arrives before that
        // is kept, and the speaker opens on it, so the start of it is not lost to that delay. A sink may keep
        // sending silence while nothing plays: only sound counts.
        if (automatic && !capture && status.ready && device == null && deviceFailure == null && token == id) keepArriving(now)
        refreshRequesting(now)
        val sounding = status.active || preRoll.isNotEmpty() || heard(now)
        val want = when {
            !status.ready -> false
            !automatic -> true
            capture -> autoAllowed && (autoForce || status.active)
            else -> autoAllowed && sounding
        }
        if (want && device == null && deviceFailure == null && token == id) openDevice(id)
        else if (!want && device != null) {
            // What arrived for a program that stopped is not kept for the next one.
            closeDevice(drain = automatic && !capture)
        } else if (!sounding && device == null) preRoll.clear()
        // A stream without its device is looked at often, so the remote's first sound is kept whole and a program
        // that starts recording is caught before it has long been listening to nothing.
        if (token == id) main.postDelayed(tick, if (!status.ready || (automatic && device == null)) QuickLook else Look)
    }

    /** Whether sound arrived for this stream within the last [Quiet]. */
    private fun heard(now: Long): Boolean {
        val at = lastDataAt.get()
        return at != 0L && now - at < Quiet
    }

    /** Whether the last sound of this stream is [LongPause] ago or longer. False while no last sound is known. */
    private fun silentForLong(now: Long): Boolean {
        val at = lastDataAt.get()
        return at != 0L && now - at >= LongPause
    }

    /**
     * Reads whether a program asks for this stream's device now. The stream's own look calls it on every tick and the
     * automatic service calls it on every step: the answer does not wait for the workspace to look, so a program that
     * stopped ends the person's yes for this stream at once, even while Velo is paused.
     *
     * The remote calls a program active while it holds the speaker open, though it plays only silence, as a muted
     * browser does. So the speaker's request begins with sound alone (#1289), and from then on goes on while the
     * remote calls the program active: a pause in speech does not end the person's yes. A pause of [LongPause] does,
     * though the remote still calls a program active: the one that played may be gone while another holds the speaker
     * open in silence, and the next sound may be a program the person was never asked about.
     */
    internal fun refreshRequesting(now: Long = SystemClock.uptimeMillis()) {
        if (!running) {
            requesting = false
            return
        }
        val asking = automatic && status.ready &&
            (if (capture) status.active else heard(now) || requesting && status.active && !silentForLong(now))
        requesting = asking
        // A device failure pauses the speaker's sound reads, so the grant waits while it is tried again, but no longer
        // than for any other silence: by then the sound may be another program's.
        if (automatic && !asking && (!capture || !autoForce) && (deviceFailure == null || silentForLong(now))) autoAllowed = false
    }

    /**
     * Reads what the remote has sent so far, before the speaker opens, and keeps only the sound in it. One look
     * reads at most two of the ring's fills, so it stays short whatever the core answers.
     */
    private fun keepArriving(now: Long) {
        repeat(SpeakerLookReads) {
            val count = conn.rexPcm(token, look, capture = false)
            if (count <= 0) return
            if (sounds(look, count)) {
                lastDataAt.set(now)
                // Sound is kept only for a speaker that may open at once: while the person is asked, what arrives is
                // let go, so a late yes plays no old sound.
                if (autoAllowed) preRoll.add(look.copyOf(count))
            }
        }
    }

    private fun openDevice(id: Long) {
        val generation = ++deviceGeneration
        val opened = output.open(
            context,
            capture,
            { bytes ->
                // What was kept before the speaker opened plays first.
                val kept = if (capture) null else preRoll.poll()
                val count = kept?.let { System.arraycopy(it, 0, bytes, 0, it.size); it.size }
                    ?: conn.rexPcm(id, bytes, capture)
                // Silence that keeps arriving does not keep the speaker open.
                if (count > 0 && !capture && sounds(bytes, count)) lastDataAt.set(SystemClock.uptimeMillis())
                count
            },
            { reason -> if (token == id && deviceGeneration == generation) deviceStopped(reason) },
            { now -> if (token == id && deviceGeneration == generation) held = now },
        )
        device = opened
        sending = true
        opened.start()
    }

    private fun deviceStopped(reason: String) {
        if (automatic) {
            closeDevice()
            deviceFailure = reason
            deviceFailedAt = SystemClock.uptimeMillis()
        } else stopInternal(reason, failed = true)
    }

    private fun closeDevice(drain: Boolean = false) {
        deviceGeneration++
        device?.close()
        device = null
        sending = false
        held = false
        preRoll.clear()
        if (drain && token != 0L) {
            for (i in 0 until 6) if (conn.rexPcm(token, look, false) <= 0) break
        }
    }

    private fun ended(answer: String?) {
        token = 0L
        requesting = false
        ends++
        status = RexStatus()
        held = false
        closeDevice()
        deviceFailure = null
        main.removeCallbacks(tick)
        val reply = answer?.let { runCatching { blockJson.decodeFromString<RexResult>(it) }.getOrNull() }
        when {
            // Our own stop stays as said, unless the remote's reason is worth more than the phone's word.
            stopping && reply != null && reply.code in remoteReasons -> {
                message = rexFailure(reply.code)
                failureCode = reply.code
            }

            !stopping && (reply == null || reply.code != null || reply.status !in listOf("ok", "saved")) -> {
                failureCode = reply?.code ?: "BadAnswer"
                message = rexFailure(reply?.code)
            }

            // The remote ended the stream itself and named no reason: the service waits before opening one again.
            !stopping -> failureCode = closed
        }
    }

    private companion object {
        /** Bytes of one packet of the remote's speaker, as [RexAudioDevice] reads: a fiftieth of a second. */
        const val Packet = 3840

        /** How long the automatic speaker stays open after the last sound, waiting for the remote to say the program stopped. */
        const val Quiet = 500L

        /** How long the automatic speaker's request outlasts the last sound while the remote says that a program plays. */
        const val LongPause = 10_000L

        /** How long a failed device is not tried again while sound keeps arriving, so a device that fails does not fail again with each look. */
        const val FailureHold = 1_000L

        const val QuickLook = 60L
        const val Look = 200L

        /** What [failureCode] holds when the remote ended a stream and named no reason. */
        const val closed = "Closed"
    }
}

@Composable
internal fun AudioPanel(panel: RexPanel, options: RexCatalog, audio: RexAudioRuns, back: () -> Unit) {
    val mic = audio.microphone
    val speaker = audio.speaker
    val context = LocalContext.current
    var asking by retain { mutableStateOf(false) }
    var sendAfterPermission by retain { mutableStateOf(false) }
    val replaced = scopeReplaced(panel)
    // Permission only enables the button. Returning from a system dialog never starts capture.
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking = false
        // The scope can go while Android's question is up: an answer about one that did starts nothing.
        panel.foundGone()
        if (sendAfterPermission) {
            sendAfterPermission = false
            if (granted) audio.sendMicrophoneFromPage()
            else {
                audio.stopMicrophoneByUser()
                mic.message = "Microphone access denied. Nothing was sent."
            }
        } else {
            mic.message =
                if (granted) "Permission granted. Tap Start microphone to send audio." else "Microphone access denied. Nothing was sent."
        }
    }

    // A microphone the page started by hand, or one it sent from standby, stops with the page. One the automatic
    // service opened waits there for the remote: leaving the page does not end it. The speaker belongs to the
    // connection and goes on after the page and the dialog are left.
    DisposableEffect(mic) { onDispose { audio.pageLeft() } }
    VeloDialog(
        "Rex Audio", back, "Stop all", { audio.stopAllByUser() }, cancelText = "Back", text = panel.target,
        confirmEnabled = audio.running, focusCancel = true
    ) {
        if (replaced) BlockNote(rexFailure("TargetChanged"))
        // The warning is about what a person sends from this page. One whose scope was replaced sends
        // nothing, and a server that offers no microphone takes none: there the note says only when
        // audio plays.
        if (!replaced) BlockNote(
            when {
                mic.running && mic.automatic && !mic.autoForce ->
                    "The speaker keeps playing after you leave this page; the microphone waits for the remote. Stop them here or from the command palette. Anyone recording from Rex Microphone on the remote can hear what you send."

                options.microphone ->
                    "The speaker keeps playing after you leave this page; the microphone stops. Stop the speaker here or from the command palette. Anyone recording from Rex Microphone on the remote can hear what you send."

                else -> "The speaker keeps playing after you leave this page. Stop it here or from the command palette."
            }
        )
        if (options.microphone) AudioControl(
            mic, true, replaced, !asking,
            start = {
                if (!context.canRecord()) {
                    asking = true
                    grant.launch(permission)
                } else {
                    mic.start(panel)
                    if (mic.running) audio.manualStarted(capture = true)
                }
            },
            send = {
                if (!context.canRecord()) {
                    asking = true
                    sendAfterPermission = true
                    grant.launch(permission)
                } else audio.sendMicrophoneFromPage()
            },
            stop = { audio.stopMicrophoneByUser() },
        )
        if (options.speaker) AudioControl(
            speaker, false, replaced, true,
            start = {
                speaker.start(panel)
                if (speaker.running) audio.manualStarted(capture = false)
            },
            send = {},
            stop = { audio.stopSpeakerByUser() },
        )
        if ((mic.running && mic.automatic) || (speaker.running && speaker.automatic)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            StateChip("Connected automatically", Status.Active)
        }
    }
}

@Composable
private fun AudioControl(
    action: RexAudioRun, capture: Boolean, replaced: Boolean, canStart: Boolean,
    start: () -> Unit, send: () -> Unit, stop: () -> Unit,
) {
    val name = if (capture) "microphone" else "speaker"
    val state = action.status
    // An automatic microphone waits for the person's answer without sending. The page can send by hand, or stop it.
    val awaiting = capture && action.running && action.automatic && state.ready && !action.sending && !action.autoForce && !action.autoAllowed
    // A stream whose scope was replaced has nothing more to say: the dialog's first note says it.
    val note = action.deviceFailure?.takeIf { !replaced } ?: action.message?.takeIf { !replaced } ?: when {
        !action.running -> if (capture) "Phone microphone → Rex Microphone" else "Rex Speaker → phone audio output"
        !state.ready -> "Connecting to Rex $name…"
        action.held -> "Paused while another app plays sound"
        awaiting -> if (state.active) "A remote program is listening" else "Waiting for a remote program"
        capture -> if (state.active) "Sending · A remote program is listening" else "Sending · Waiting for a remote program"
        action.requesting && action.autoAllowed -> "Playing remote audio"
        action.requesting -> "A remote program is playing sound"
        else -> if (state.active && !action.automatic) "Playing remote audio" else "Listening · Waiting for remote audio"
    }
    BlockNote(note)
    // Over the button, to be read before it is tapped (#1268). On a Linux server Rex Speaker becomes the default output
    // while a client holds it, so what other programs play comes along; measured on a server without a sound card only,
    // so it says "may".
    if (!capture && !replaced) BlockNote("While the speaker is on, other sound the remote plays may also come out here.")
    VeloButton(
        when {
            awaiting -> "Send microphone"
            action.running -> "Stop $name"
            else -> "Start $name"
        },
        {
            when {
                awaiting -> send()
                action.running -> stop()
                else -> start()
            }
        },
        Modifier.fillMaxWidth(),
        // Stop stays on for a stream the watch has not cut yet; Start needs the scope.
        enabled = action.running || (canStart && !replaced),
        kind = if (action.running && !awaiting) ButtonKind.Destructive else ButtonKind.Secondary
    )
}

/** Every stop-or-continue decision for one audio stream: capture consent, the startup route
 * baseline versus a later migration or loss, audio focus, and the one-way closed latch that
 * keeps a stopped or denied stream from delivering PCM or resuming on its own. No
 * android.media object is touched here, so the production rules run deterministically in
 * tests; RexAudioDevice only supplies events and I/O. */
internal class RexAudioRules(private val stopped: (String) -> Unit, private val holding: (Boolean) -> Unit = {}) {
    private val heldFlag = AtomicBoolean()
    private val closed = AtomicBoolean()
    private val opened = AtomicBoolean()
    private val route = AtomicInteger(noRoute)

    private companion object {
        const val noRoute = Int.MIN_VALUE
        const val routeChanged = "The audio output or input changed. Start again to use the new device."
    }

    /** True while the stream may open a device, move PCM or act on a callback. */
    val running get() = !closed.get()

    /** Owner stop (Stop button, leaving the dialog, disposal): silent and final. */
    fun close() {
        closed.set(true)
    }

    /** Device or transport failure: latches the stream closed and notifies the owner once. */
    fun fail(message: String) {
        if (closed.compareAndSet(false, true)) stopped(message)
    }

    /** The device is running now and this is its route, read right after startRecording()
     * or play() and before the first PCM byte. Only the first selection counts: a routing
     * callback that already delivered the initial selection wins, so a late baseline can
     * never overwrite it and hide a real route migration. A device that already differs from
     * that selection ends the stream at once, before a byte moves on one no one chose. */
    fun started(device: Int?) {
        opened.set(true)
        if (device == null || route.compareAndSet(noRoute, device) || route.get() == device) return
        fail(routeChanged)
    }

    /** Routing callback ruling: the first route after startup is the initial selection;
     * any later different or vanished route stops the stream. Inert once closed. */
    fun rerouted(device: Int?): Boolean {
        if (!running) return false
        val next = device ?: noRoute
        if (route.compareAndSet(noRoute, next) || next == route.get()) return false
        fail(routeChanged)
        return true
    }

    /** Capture consent, checked before the device opens and again before every packet:
     * refusal before start, revocation afterwards. Consent granted later never reopens a
     * stopped stream; only an explicit tap starts a new one. */
    fun consent(granted: Boolean): Boolean {
        if (granted) return running
        fail(if (opened.get()) "Microphone access was revoked." else "Allow microphone access first.")
        return false
    }

    /** True while another app's sound has the audio focus: the stream goes on, and what arrives is not played. */
    val held get() = heldFlag.get()

    /** Audio focus ruling, answering whether the stream was ended. A permanent loss ends playback for good,
     * and a later gain never revives it. A transient one, or one that would have this duck, holds playback
     * until the focus comes back: the stream goes on and what arrives meanwhile is dropped, so a short sound
     * from another app does not end a stream the person started. */
    fun focus(change: Int): Boolean {
        if (!running) return false
        return when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                fail("Another app needs audio. Playback stopped.")
                true
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> hold(true)
            AudioManager.AUDIOFOCUS_GAIN -> hold(false)
            else -> false
        }
    }

    private fun hold(now: Boolean): Boolean {
        if (heldFlag.getAndSet(now) != now) holding(now)
        return false
    }
}

/** Starts the thread a device runs on. A test supplies one that cannot. */
internal fun interface RexAudioSpawn {
    fun start(work: () -> Unit)
}

private val audioThread = RexAudioSpawn { work -> Thread(work, "rex-audio").start() }

/** One foreground device per stream. Nonblocking I/O bounds the time to release on Stop,
 * including when no remote program is playing and the audio route is disappearing. */
internal class RexAudioDevice(
    private val context: Context, private val capture: Boolean, private val pcm: (ByteArray) -> Int,
    private val stopped: (String) -> Unit, private val held: (Boolean) -> Unit = {},
    private val spawn: RexAudioSpawn = audioThread,
) : RexAudioOutput {
    private val main = Handler(Looper.getMainLooper())
    private val rules = RexAudioRules({ message -> main.post { stopped(message) } }, { now -> main.post { held(now) } })
    private val routing = AudioRouting.OnRoutingChangedListener { changed ->
        // The latch is checked before the device is read: after Stop the device may be released.
        if (rules.running) rules.rerouted(changed.routedDevice?.id)
    }

    override fun start() {
        try {
            spawn.start {
                try {
                    if (capture) record() else play()
                } catch (_: SecurityException) {
                    rules.fail("Microphone access was revoked.")
                } catch (_: RuntimeException) {
                    rules.fail("Velo couldn't use this audio device.")
                }
            }
        } catch (_: OutOfMemoryError) {
            // No thread to be had. The stream is closed and its owner told, as for any device failure.
            rules.fail("Velo couldn't start audio. Try again.")
        }
    }

    override fun close() {
        rules.close()
    }

    private fun record() {
        if (!rules.running || !rules.consent(context.canRecord())) return
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val min = AudioRecord.getMinBufferSize(16000, channel, encoding)
        check(min > 0)
        val input = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, channel, encoding, maxOf(min, 3200))
        val packet = ByteArray(640)
        try {
            if (!rules.running) return
            input.addOnRoutingChangedListener(routing, main)
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            rules.started(input.routedDevice?.id)
            var offset = 0
            while (rules.running) {
                if (!rules.consent(context.canRecord())) return
                val n = input.read(packet, offset, packet.size - offset, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0)
                if (n == 0) {
                    Thread.sleep(5); continue
                }
                offset += n
                if (offset == packet.size) {
                    if (!rules.running || !rules.consent(context.canRecord()) || pcm(packet) != packet.size) return rules.fail(
                        "Microphone stream ended."
                    )
                    offset = 0
                }
            }
        } finally {
            packet.fill(0)
            input.removeOnRoutingChangedListener(routing)
            input.release()
        }
    }

    private fun play() {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener({ change -> rules.focus(change) }, main).build()
        val audio = context.getSystemService(AudioManager::class.java) ?: return rules.fail("Audio isn't available.")
        if (!rules.running) return
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return rules.fail("Another app is using audio.")
        try {
            val channel = AudioFormat.CHANNEL_OUT_STEREO
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val min = AudioTrack.getMinBufferSize(48000, channel, encoding)
            check(min > 0)
            val output = AudioTrack.Builder().setAudioAttributes(attributes).setTransferMode(AudioTrack.MODE_STREAM)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(48000).setChannelMask(channel).setEncoding(encoding).build()
                )
                .setBufferSizeInBytes(maxOf(min, 11520)).build()
            val packet = ByteArray(3840)
            try {
                if (!rules.running) return
                output.addOnRoutingChangedListener(routing, main)
                output.play()
                rules.started(output.routedDevice?.id)
                while (rules.running) {
                    val count = pcm(packet)
                    if (count < 0) return rules.fail("Speaker stream ended.")
                    if (count == 0) {
                        Thread.sleep(5); continue
                    }
                    // Another app's sound has the focus: what arrives meanwhile is dropped, so playback returns to live.
                    if (rules.held) continue
                    var offset = 0
                    while (offset < count && rules.running) {
                        val n = output.write(packet, offset, count - offset, AudioTrack.WRITE_NON_BLOCKING)
                        check(n >= 0)
                        if (n == 0) Thread.sleep(5) else offset += n
                    }
                }
            } finally {
                packet.fill(0)
                output.removeOnRoutingChangedListener(routing)
                output.release()
            }
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }
}
