package io.github.yhzion.velo.ui

import android.os.Build
import android.os.CancellationSignal
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.HandwritingGesture
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.PreviewableHandwritingGesture
import android.view.inputmethod.SelectGesture
import android.view.inputmethod.SelectRangeGesture
import android.view.inputmethod.TextAttribute
import androidx.annotation.RequiresApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.RetainedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ui.theme.OverlayHost
import io.github.yhzion.velo.ui.theme.PaletteFrame
import io.github.yhzion.velo.ui.theme.PaletteRow
import io.github.yhzion.velo.ui.theme.SelectMenuItem
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import java.text.BreakIterator
import java.util.EnumSet
import java.util.concurrent.Executor
import java.util.function.IntConsumer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A question a Rex action asks the person on the phone (#657): an action in the server's configuration file that
 * calls `rex.ui.input` (a line of text) or `rex.ui.pick` (a choice from [items]). The core hands it on once its
 * rules let it through (`Prompt.read` in `rex/Prompt.zig`): Links and questions from Rex is on for this remote and
 * Velo was on the phone's screen. [ended] is the core saying that the question [call] ended without this phone's answer, as when another
 * device answered it first or the server stopped waiting for it: the app closes it.
 */
@Serializable
internal data class ScriptPrompt(
    val call: String,
    val ended: Boolean = false,
    val action: String? = null,
    val kind: String = "",
    val title: String = "",
    val placeholder: String? = null,
    val value: String? = null,
    val confirm: String? = null,
    val multiple: Boolean = false,
    val allowOther: Boolean = false,
    val items: List<Item> = emptyList(),
) {
    @Serializable
    data class Item(
        val id: String, val title: String, val subtitle: String? = null, val icon: String? = null, val detail: String? = null,
        val selected: Boolean = false,
    )

    /** A line of text, not a choice. */
    val input: Boolean get() = kind == "input"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): ScriptPrompt? = text?.let { runCatching { json.decodeFromString<ScriptPrompt>(it) }.getOrNull() }
    }
}

/** The person's answer, as the `promptAnswered` op carries it: the core checks it against the question (`Prompt.reply`). */
internal sealed interface PromptAnswer {
    data class Text(val text: String) : PromptAnswer
    data class Ids(val ids: List<String>) : PromptAnswer
    data object Cancelled : PromptAnswer

    fun json(): JsonObject = JsonObject(
        when (this) {
            is Text -> mapOf("text" to JsonPrimitive(text))
            is Ids -> mapOf("ids" to JsonArray(ids.map(::JsonPrimitive)))
            Cancelled -> mapOf("cancelled" to JsonPrimitive(true))
        },
    )
}

/** The remote a question came from: [io.github.yhzion.velo.HostConnection.promptLink] in the app. */
internal interface PromptLink {
    /** The remote is still there to answer. */
    val live: Boolean
    fun answered(call: String, answer: PromptAnswer)
    /**
     * This phone does not show the question: the core refuses it (`Prompt.untaken`, `Prompt.busy`), and the other devices keep it.
     * [busy]: another remote's question is on the phone, and a new one does not replace it.
     */
    fun declined(call: String, busy: Boolean = false)
}

/** A question on the phone, with the remote that asked it and that remote's name ([remote]). */
internal class HeldPrompt(val link: PromptLink, val prompt: ScriptPrompt, val remote: String)

/** What the app does with a question, or the end of one, from a remote ([promptStep]). */
internal enum class PromptStep {
    /** Shows it: the phone shows no other remote's question. */
    Show,
    /** Declines it: the switch is off, Velo is not on the phone's screen, or no workspace there shows questions. */
    Decline,
    /** Declines it as busy: another remote's question is on the phone, where the person may be about to answer it. */
    Busy,
    /** Closes the question on the phone: it ended. */
    Close,
    /** Nothing: the end of a question the phone does not show. */
    Ignore,
}

/**
 * What the app does with [prompt] from [link] ([io.github.yhzion.velo.AppController.receivePrompt]), as
 * [urlOpenStop] decides for a link. [enabled] is the person's switch, [resumed] that Velo is on the phone's screen,
 * [hosts] the workspaces there that show questions, and [held] the question on the phone now. A question is never
 * swapped for another remote's while the person may be about to answer it, as [UrlOpens] keeps a link question;
 * a remote's core hands on a newer question only when its older one is over (#1385), so that one takes its place.
 */
internal fun promptStep(prompt: ScriptPrompt, link: PromptLink, held: HeldPrompt?, enabled: Boolean, resumed: Boolean, hosts: Int): PromptStep =
    when {
        prompt.ended -> if (held?.link === link && held.prompt.call == prompt.call) PromptStep.Close else PromptStep.Ignore
        !enabled || !resumed || hosts == 0 -> PromptStep.Decline
        held != null && held.link !== link && held.link.live -> PromptStep.Busy
        else -> PromptStep.Show
    }

/**
 * Shows the question a Rex action asks ([AppController.scriptPrompt]) over the workspace on screen, in the command
 * palette. While no workspace is on screen the app declines a question ([AppController.promptHosts]), and one this
 * workspace held is declined when it leaves the screen: it would not be seen. An activity made again, as for a new font
 * size, shows it on (#1373). The core closes a question whose time is over. With more than one remote connected, the
 * palette names the remote that asks.
 */
@Composable
internal fun ScriptPromptHost(app: AppController) {
    RetainedEffect(app) {
        app.promptHosts++
        onRetire {
            app.promptHosts--
            if (app.promptHosts == 0) app.scriptPrompt?.let { held ->
                app.scriptPrompt = null
                held.link.declined(held.prompt.call)
            }
        }
    }
    val held = app.scriptPrompt ?: return
    if (!held.link.live) return
    val remote = held.remote.ifBlank { null }?.takeIf { app.connectedRemotes > 1 }
    key(held) {
        ScriptPromptPalette(held.prompt, remote) { answer ->
            // A peer may have answered while this key was queued, before the field leaves composition.
            if (app.scriptPrompt !== held || !held.link.live) return@ScriptPromptPalette
            app.scriptPrompt = null
            held.link.answered(held.prompt.call, answer)
        }
    }
}

/**
 * IME commands and physical keys edit one [TextFieldState]. Compose applies IME batches
 * at the outermost endBatchEdit. Keep keys and the commands following them in order at
 * that boundary. A batched Go uses the final text. A later edit cancels a waiting Go.
 */
internal class PromptEditor(private val view: View? = null, private val state: TextFieldState = TextFieldState()) {
    // A batch publishes its text at the outer end. Remember the source even if
    // the Enter callback arrives first, so a later editing key can still cancel it.
    private class Submission(var awaitingEnter: Boolean) {
        var fromEnter = awaitingEnter
        var requests = 0
        var text: String? = null
        val inBatch: Boolean get() = text == null
    }
    private class Delete(val owner: Connection)
    private enum class SubmitBlock { ClosedAfterDelete, DiscardedEdit }
    private enum class KeySource { Window, Ime }
    // An empty fallback at a caret can still delete a range selected before delivery.
    private enum class Effect { Cursor, Range, EmptyFallback, Text }
    private class Edit(
        val send: () -> Boolean, val cancel: (() -> Unit)? = null,
        val key: KeyEvent? = null, val source: KeySource = KeySource.Ime,
        var effect: Effect = Effect.Range,
    )

    private var current: Connection? = null
    private var lastDelete: Delete? = null
    private var submitBlock: SubmitBlock? = null

    var checkingGesture = false
        private set
    private var defaultAction = false
    private var imeEnter: Connection? = null

    fun keyboardAction(performDefaultAction: () -> Unit, onGo: () -> Unit) {
        val enter = imeEnter
        when {
            defaultAction -> performDefaultAction()
            enter != null -> if (enter === current) enter.requestGo(enter = true)
            ready -> onGo()
        }
    }

    // Finish accepted keys while dispatch still targets this field. A direct click
    // on a text answer need not move focus before reading it.
    fun finishKeys() {
        current?.finishKeys()
    }

    fun lostFocus() {
        // Never replay into a different control if focus moved without onExit.
        current?.retire()
        // The delete already ran. Its Go hold belongs to the focused field,
        // whereas an interrupted edit still blocks the next control.
        lastDelete = null
        if (submitBlock == SubmitBlock.ClosedAfterDelete) submitBlock = null
    }

    // Order hardware edits with the IME batch. Leave focus traversal, dismissal
    // and the field's Enter readiness check available while the batch is open.
    fun previewKey(event: KeyEvent): Boolean {
        val connection = current ?: return false
        // Undo and redo bypass InputTransformation. Check before the next key
        // (including the one that might restore the previous text).
        connection.cancelStaleGo()
        if (!connection.inBatch || event.isEnter || event.isSystem ||
            event.keyCode == KeyEvent.KEYCODE_TAB || event.keyCode == KeyEvent.KEYCODE_ESCAPE) return false
        return connection.deferKey(event, KeySource.Window)
    }

    // Hardware Enter reaches the field's keyboard action without calling performEditorAction.
    val ready: Boolean get() = submitBlock == null && lastDelete == null && current?.ready != false

    fun textChanged() {
        lastDelete = null
        submitBlock = null
        current?.onTextChanged()
    }

    fun connect(target: InputConnection): InputConnection {
        current?.closeConnection()
        return Connection(target).also { current = it }
    }

    // A key must delete the selection, or one character on the appropriate side of the
    // caret. deleteSurroundingText alone skips selections and counts UTF-16 units.
    private fun InputConnection.delete(forward: Boolean): Boolean {
        if (!getSelectedText(0).isNullOrEmpty()) return finishComposingText() && commitText("", 1)
        val before = getTextBeforeCursor(Int.MAX_VALUE, 0)?.toString() ?: return false
        val after = getTextAfterCursor(Int.MAX_VALUE, 0)?.toString() ?: return false
        val cursor = before.length
        if ((forward && after.isEmpty()) || (!forward && before.isEmpty())) return true
        val chars = BreakIterator.getCharacterInstance()
        chars.setText(before + after)
        val boundary = chars.isBoundary(cursor)
        val start = if (forward && boundary) cursor else chars.preceding(cursor)
        val end = if (!forward && boundary) cursor else chars.following(cursor)
        return finishComposingText() && deleteSurroundingText(cursor - start, end - cursor)
    }

    private inner class Connection(private val target: InputConnection) : InputConnectionWrapper(target, false) {
        private var depth = 0
        private var textRevision = 0
        private var pendingGo: Submission? = null
        private var supported = true
        val inBatch: Boolean get() = depth > 0
        val ready: Boolean get() = supported && !inBatch

        // Only commands already sent to Compose live until the outer end. Deferred
        // commands belong solely to the queue: replay or cancellation consumes them.
        private val batch = EnumSet.noneOf(Effect::class.java)
        private val tail = ArrayDeque<Edit>()

        fun cancelStaleGo() {
            val text = pendingGo?.text ?: return
            if (!state.text.contentEquals(text)) pendingGo = null
        }

        fun onTextChanged() {
            textRevision++
            // Only changes published by the outer end belong to a batched Go.
            // An earlier change (e.g. accessibility SetText) supersedes queued keys.
            // A later change must never turn an unanswered Go into a new match.
            if (depth > 0 || pendingGo?.inBatch != true) pendingGo = null
            if (depth > 0) cancelEdits()
        }

        private fun edit(effect: Effect = Effect.Text, send: () -> Boolean): Boolean {
            if (current !== this) return false
            if (tail.isNotEmpty()) return tail.add(Edit(send, effect = effect))
            if (!send()) return false
            if (inBatch) batch.add(effect)
            return true
        }

        // Compose snapshots text at the call site. Do the same for mutable IME buffers.
        private inline fun editText(text: CharSequence, crossinline send: (CharSequence) -> Boolean): Boolean {
            val value = if (tail.isEmpty()) text else text.toString()
            return edit { send(value) }
        }

        private fun rangeEffect(start: Int, end: Int) = if (start == end) Effect.Cursor else Effect.Range
        private fun deleteEffect(before: Int, after: Int) = if (before == 0 && after == 0) Effect.Cursor else Effect.Text

        override fun setSelection(start: Int, end: Int) = edit(rangeEffect(start, end)) { target.setSelection(start, end) }
        override fun setComposingRegion(start: Int, end: Int) = edit(rangeEffect(start, end)) { target.setComposingRegion(start, end) }
        override fun finishComposingText() = edit(Effect.Cursor) { target.finishComposingText() }
        override fun commitText(text: CharSequence, newCursorPosition: Int) =
            editText(text) { target.commitText(it, newCursorPosition) }
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
            editText(text) { target.setComposingText(it, newCursorPosition) }
        override fun deleteSurroundingText(before: Int, after: Int) =
            edit(deleteEffect(before, after)) { target.deleteSurroundingText(before, after) }
        override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) =
            edit(deleteEffect(before, after)) { target.deleteSurroundingTextInCodePoints(before, after) }

        // InputConnectionWrapper forwards these directly to the target, bypassing the methods above.
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?) =
            edit(rangeEffect(start, end)) { target.setComposingRegion(start, end, textAttribute) }
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
            editText(text) { target.commitText(it, newCursorPosition, textAttribute) }
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
            editText(text) { target.setComposingText(it, newCursorPosition, textAttribute) }
        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?) =
            editText(text) { target.replaceText(start, end, it, newCursorPosition, textAttribute) }

        private val hasReplacementRange: Boolean get() = !state.selection.collapsed || state.composition != null

        private fun pending(effect: Effect, includeKeys: Boolean = true) =
            effect in batch || tail.any { it.effect == effect && (includeKeys || it.key == null) }

        private fun emptyAtCaret(): Boolean {
            if (hasReplacementRange || pending(Effect.Text)) return false
            // On an empty field a deferred gesture has nothing to replace. A new
            // edit cancels the queue, but not ranges already sent to Compose.
            if (state.text.isEmpty() && tail.isNotEmpty()) return true
            // A queued selection gesture can still hit. A fallback already sent to
            // Compose is a known miss and cannot create a selection of its own.
            return Effect.Range !in batch && tail.all { it.effect == Effect.Cursor }
        }

        // Tab can retire this connection during replay. Recheck the actual replacement
        // range before deciding that cancelling a queued empty fallback loses no text.
        private fun hasTextEdit() = pending(Effect.Text) || (pending(Effect.EmptyFallback) && hasReplacementRange)

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun performHandwritingGesture(gesture: HandwritingGesture, executor: Executor?, consumer: IntConsumer?) {
            fun report(result: Int) {
                if (consumer == null) return
                if (executor == null) consumer.accept(result) else executor.execute { consumer.accept(result) }
            }
            // The state-based input connection can still edit the field after close.
            if (current !== this) return report(InputConnection.HANDWRITING_GESTURE_RESULT_CANCELLED)
            if (depth == 0) return super.performHandwritingGesture(gesture, executor, consumer)
            val selects = gesture is SelectGesture || gesture is SelectRangeGesture
            val fallback = if (selects && gesture.fallbackText == "" && emptyAtCaret()) Effect.EmptyFallback else Effect.Text
            if (tail.isNotEmpty()) {
                tail.add(Edit({
                    target.performHandwritingGesture(gesture, executor, consumer)
                    true
                }, { report(InputConnection.HANDWRITING_GESTURE_RESULT_CANCELLED) },
                    effect = if (selects && gesture.fallbackText == null) Effect.Range else fallback))
                return
            }
            // The state-based field applies handwriting outside its IME batch. Let Compose
            // classify the gesture now, but use the field's InputTransformation to prevent
            // the tentative change from leaking if the connection is replaced.
            var result = InputConnection.HANDWRITING_GESTURE_RESULT_UNKNOWN
            checkingGesture = true
            try {
                super.performHandwritingGesture(gesture, Runnable::run) { result = it }
            } finally {
                checkingGesture = false
            }
            when (result) {
                InputConnection.HANDWRITING_GESTURE_RESULT_FALLBACK ->
                    edit(fallback) { target.commitText(gesture.fallbackText.orEmpty(), 1) }
                InputConnection.HANDWRITING_GESTURE_RESULT_SUCCESS -> {
                    tail.add(Edit({
                        target.performHandwritingGesture(gesture, null, null)
                        true
                    }, effect = if (selects) Effect.Range else Effect.Text))
                }
            }
            report(result)
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun previewHandwritingGesture(gesture: PreviewableHandwritingGesture, cancellationSignal: CancellationSignal?) =
            current === this && super.previewHandwritingGesture(gesture, cancellationSignal)

        override fun performContextMenuAction(id: Int): Boolean {
            if (current !== this) return false
            // StatelessInputConnection posts these same three keys asynchronously.
            // A posted Cut can otherwise delete a replacement connection's selection.
            val code = when (id) {
                android.R.id.cut -> KeyEvent.KEYCODE_CUT
                android.R.id.copy -> KeyEvent.KEYCODE_COPY
                android.R.id.paste -> KeyEvent.KEYCODE_PASTE
                android.R.id.selectAll -> {
                    // Compose reads the field length at the time of the call.
                    if (!inBatch) return super.performContextMenuAction(id)
                    tail.add(Edit({ target.performContextMenuAction(id); true }))
                    return false // As in Compose, select-all returns false even when applied.
                }
                else -> return super.performContextMenuAction(id)
            }
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            return false // Keep Compose's result for context menu commands.
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (current !== this) return false
            val host = view ?: return false
            // Let the field decide whether this key invokes its action. If it
            // does, the request belongs to this connection, even with modifiers.
            if (event.isEnter) {
                imeEnter = this
                try {
                    host.dispatchKeyEvent(event)
                } finally {
                    imeEnter = null
                }
                return true
            }
            return if (inBatch) deferKey(event, KeySource.Ime) else dispatch(host, event, KeySource.Ime)
        }

        // Android may recycle the event before endBatchEdit. Keep the layout result as
        // well as the key and modifiers. Compose owns shortcuts and dead-key state.
        fun deferKey(event: KeyEvent, source: KeySource): Boolean {
            val host = view ?: return false
            val key = object : KeyEvent(event) {
                private val character = event.unicodeChar
                override fun getUnicodeChar() = character
            }
            // The batch can contain both Enter and an undo. Compare around a key
            // queued *after* that Enter, never one that produced its intended text.
            // A subsequent explicit Go still requests the batch's final text.
            val prior = pendingGo
            tail.add(Edit({
                val before = state.text.toString()
                val revision = textRevision
                val sent = dispatch(host, key, source)
                if (current === this && !state.text.contentEquals(before)) {
                    // Undo and redo bypass InputTransformation. Count the change here,
                    // before the next queued Go check, without releasing the delete hold.
                    if (textRevision == revision) textRevision++
                    if (prior?.fromEnter == true && pendingGo === prior) pendingGo = null
                }
                sent
            }, key = key, source = source, effect = key.effect))
            return true
        }

        private fun dispatch(host: View, key: KeyEvent, source: KeySource): Boolean {
            if (current !== this) return false
            val delete = key.keyCode == KeyEvent.KEYCODE_DEL || key.keyCode == KeyEvent.KEYCODE_FORWARD_DEL
            if (delete && key.hasNoModifiers()) {
                // Compose Backspace can split a joined emoji or a decomposed character.
                if (key.action != KeyEvent.ACTION_DOWN) return true
                if (!target.delete(key.keyCode == KeyEvent.KEYCODE_FORWARD_DEL)) return false
            } else {
                // InputConnection.sendKeyEvent would post to the window, letting the
                // next edit overtake this key. Use the focused field right here instead.
                host.dispatchKeyEvent(key)
            }
            if (source == KeySource.Ime && delete && key.action == KeyEvent.ACTION_DOWN) holdGoAfterDelete(host)
            return true
        }

        // Keep the original cancellation boundary for a Go following DEL. Only the
        // latest deletion can release it. The key itself has already edited the field.
        private fun holdGoAfterDelete(host: View) {
            val key = Delete(this)
            lastDelete = key
            val posted = host.post {
                if (lastDelete !== key) return@post
                lastDelete = null
                // A close without a replacement while the field still has focus
                // requires another edit before the IME can submit.
                if (current == null && submitBlock == null) submitBlock = SubmitBlock.ClosedAfterDelete
                current?.deliverGo()
            }
            if (!posted) lastDelete = null
        }

        private fun cancelEdits() {
            // A cancellation consumer can call the connection again synchronously.
            val callbacks = tail.mapNotNull { it.cancel }
            tail.clear()
            callbacks.forEach { it() }
        }

        override fun beginBatchEdit(): Boolean {
            if (current !== this || !supported) return false
            if (ifSupported { super.beginBatchEdit() } != true) {
                supported = false
                return false
            }
            depth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            // An extra end would underflow Compose's counter and strand even the next ordinary edit.
            if (current !== this || depth == 0) return false
            depth--
            // A selection made after the gesture was queued can disappear when Compose
            // publishes a cursor command or replays an arrow, before Tab cancels the gesture.
            if (depth == 0 && tail.isNotEmpty() && hasReplacementRange) {
                for (edit in tail) if (edit.effect == Effect.EmptyFallback) edit.effect = Effect.Text
            }
            val nested = ifSupported { super.endBatchEdit() }
            // Android returns true while inside a batch and false on the last end.
            if (nested != (depth > 0)) supported = false
            if (ready) {
                batch.clear()
                while (tail.isNotEmpty()) {
                    if (!tail.removeFirst().send()) {
                        submitBlock = SubmitBlock.DiscardedEdit
                        cancelEdits()
                        break
                    }
                }
                pendingGo?.let { if (it.inBatch) it.text = state.text.toString() }
                deliverGo()
            }
            return nested == true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            if (current !== this) return false
            if (actionCode == EditorInfo.IME_ACTION_GO) return requestGo()
            // KeyboardActionHandler receives every action, without an action code.
            defaultAction = true
            return try {
                super.performEditorAction(actionCode)
            } finally {
                defaultAction = false
            }
        }

        fun requestGo(enter: Boolean = false): Boolean {
            if (!supported) return false
            cancelStaleGo()
            // A new connection's synchronous Go cannot inherit a retired key or
            // queue itself for a future edit. A fresh Enter has its own key delivery.
            val deletion = lastDelete
            val retiredDelete = deletion != null && deletion.owner !== this
            val guarded = submitBlock != null || (retiredDelete && !enter)
            if (guarded && !hasTextEdit()) return true
            val go = if (enter) Submission(awaitingEnter = true) else pendingGo ?: Submission(awaitingEnter = false)
            if (enter) {
                val host = view ?: return false
                val posted = host.post {
                    if (current !== this || pendingGo !== go) return@post
                    go.awaitingEnter = false
                    deliverGo()
                }
                if (!posted) return false
            }
            // Multiple requests share one delivery (including a posted Enter).
            // Only the last request's check can cancel it.
            val request = ++go.requests
            if (guarded) {
                // Compose hasn't published the batch yet. Check at this Go's position:
                // a no-op before it cannot borrow a text change from a later command.
                val revision = textRevision
                tail.add(Edit({
                    if (pendingGo === go && go.requests == request && revision == textRevision) pendingGo = null
                    true
                }))
            }
            go.fromEnter = enter
            go.text = if (inBatch) null else state.text.toString()
            pendingGo = go
            return deliverGo()
        }

        // The outer end, Enter and the last deletion can arrive in any order. Each
        // releases only its own condition. Consume the request even on a filter miss.
        private fun deliverGo(): Boolean {
            cancelStaleGo()
            val go = pendingGo ?: return true
            if (go.inBatch || go.awaitingEnter || lastDelete != null || !ready) return true
            pendingGo = null
            if (submitBlock != null) return true
            return target.performEditorAction(EditorInfo.IME_ACTION_GO)
        }

        fun finishKeys() {
            pendingGo = null
            if (inBatch && (pending(Effect.Text, includeKeys = false) || pending(Effect.EmptyFallback))) {
                // The unfinished transaction owns the IME keys and cursor commands.
                // Cancel even a harmless fallback instead of executing it on close.
                retire(keepWindowKeys = true)
            } else if (tail.any { it.key != null }) {
                // A key-only batch retains its own selection, including on IME restart.
                while (current === this && supported && depth > 0) endBatchEdit()
            }
        }

        override fun closeConnection() {
            if (current !== this) return
            finishKeys()
            retire()
        }

        fun retire(keepWindowKeys: Boolean = false) {
            if (current !== this) return
            pendingGo = null
            current = null
            // Tab DOWN can retire us during replay, leaving only its UP in the queue.
            if (hasTextEdit()) submitBlock = SubmitBlock.DiscardedEdit
            ifSupported { super.closeConnection() }
            // With the old connection detached these take the ordinary hardware path
            // through the still-focused field, against its last published selection.
            // A modifier or a move alone cannot authorize the previous answer. Undo
            // and redo can change the text without running InputTransformation.
            if (keepWindowKeys && view != null) {
                val before = state.text.toString()
                for (edit in tail) {
                    if (current != null) break
                    if (edit.source == KeySource.Window && edit.key != null) view.dispatchKeyEvent(edit.key)
                }
                if (!state.text.contentEquals(before)) submitBlock = null
            }
            cancelEdits()
        }

        // An editor without a reliable batch boundary cannot safely submit until it is replaced.
        private inline fun <T> ifSupported(call: () -> T): T? = try {
            call()
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: AbstractMethodError) {
            null
        }
    }

    private val KeyEvent.effect: Effect get() {
        // Compose edits on DOWN (including repeats). UP only releases that key,
        // even if Shift or the layout result changed while it was held.
        if (action == KeyEvent.ACTION_UP) return Effect.Cursor
        // Compose handles a printable layout result before mapping the key code.
        if (action == KeyEvent.ACTION_DOWN && !Character.isISOControl(unicodeChar)) return Effect.Text
        if (KeyEvent.isModifierKey(keyCode)) return Effect.Cursor
        return when (keyCode) {
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_COPY -> Effect.Cursor
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN ->
                if (modifiers and KeyEvent.META_SHIFT_ON == 0 && unicodeChar == 0) Effect.Cursor else Effect.Range
            KeyEvent.KEYCODE_ESCAPE -> Effect.Range
            else -> when {
                action != KeyEvent.ACTION_DOWN -> Effect.Range
                (keyCode == KeyEvent.KEYCODE_A || keyCode == KeyEvent.KEYCODE_C) && isCtrlPressed && unicodeChar == 0 -> Effect.Range
                else -> Effect.Text
            }
        }
    }
}

private val KeyEvent.isEnter: Boolean get() = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

// Compose clickable, selectable and toggleable share these activation keys. Check
// the live editor at dispatch, without changing pointer or accessibility clicks.
private fun Modifier.promptAction(editor: PromptEditor, current: () -> Boolean = { true }) = onPreviewKeyEvent {
    val key = it.nativeKeyEvent
    val activate = key.isEnter || key.keyCode == KeyEvent.KEYCODE_SPACE || key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER
    activate && (!editor.ready || !current())
}

@Composable
private fun PromptWindow(
    state: TextFieldState, onGo: () -> Unit, onDismissRequest: () -> Unit,
    modifier: Modifier, placeholder: String, keyFocus: () -> Boolean, content: LazyListScope.(PromptEditor) -> Unit,
) {
    // Install inside the window: OverlayLayerBox composes its entries outside the caller's locals.
    OverlayHost(onDismissRequest, scrimTag = "palette-scrim") {
        val view = LocalView.current
        val editor = remember(view, state) { PromptEditor(view, state) }
        val changes = remember(editor) {
            InputTransformation {
                if (editor.checkingGesture) revertAllChanges()
                else if (!originalText.contentEquals(asCharSequence())) editor.textChanged()
            }
        }
        val interceptor = remember(editor) {
            PlatformTextInputInterceptor { request, session ->
                session.startInputMethod { info -> editor.connect(request.createInputConnection(info)) }
            }
        }
        InterceptPlatformTextInput(interceptor) {
            PaletteFrame(
                modifier.align(Alignment.TopCenter).padding(VeloTheme.sizes.overlayMargin),
                focus = false, keyFocus = keyFocus, content = { content(editor) },
            ) { field, icon ->
                VeloTextField(
                    state, changes,
                    // Observe exit from the field before focus changes. Keep its focus gate on the field itself.
                    Modifier.focusProperties { onExit = { editor.finishKeys() } }.focusGroup()
                        .then(field).onFocusChanged { if (!it.isFocused) editor.lostFocus() }
                        .onPreviewKeyEvent { editor.previewKey(it.nativeKeyEvent) },
                    placeholder, icon, tagPrefix = "palette",
                ) { performDefaultAction ->
                    editor.keyboardAction(performDefaultAction, onGo)
                }
            }
        }
    }
}

// A keyed row keeps its DOWN when filtering moves it. With no MOVE, clickable can accept
// the UP without checking its position. Check the press before clickable's Main pass.
private data object PromptRowTouch : ModifierNodeElement<PromptRowTouchNode>() {
    override fun create() = PromptRowTouchNode()
    override fun update(node: PromptRowTouchNode) = Unit
}

private class PromptRowTouchNode : Modifier.Node(), PointerInputModifierNode, CompositionLocalConsumerModifierNode {
    private var press: PointerId? = null
    private var multiTouch = false
    private var down = Offset.Zero

    override fun onCancelPointerInput() {
        press = null
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        // A consumed move cancels clickable. Leave every later UP to LazyColumn, even if
        // the finger that started the drag lifts first and its successor never moves again.
        if (pass == PointerEventPass.Final) {
            if (pointerEvent.changes.any { it.previousPressed && it.pressed && it.isConsumed && it.positionChangedIgnoreConsumed() }) {
                press = null
            }
            return
        }
        if (pass != PointerEventPass.Initial) return
        // A second finger invalidates the original press, even on another hit path.
        // Block its own DOWN so it cannot start a fresh click on that other row.
        val single = pointerEvent.changes.size == 1 && pointerEvent.motionEvent?.pointerCount == 1
        if (!single) multiTouch = true
        for (change in pointerEvent.changes) {
            if (change.changedToDown()) {
                if (!single) {
                    change.consume()
                    continue
                }
                press = change.id
                multiTouch = false
                down = requireLayoutCoordinates().localToWindow(change.position)
            } else if (change.changedToUp() && change.id == press) {
                if (multiTouch || !validRelease(change.position, bounds)) change.consume()
                press = null
            }
        }
    }

    private fun validRelease(position: Offset, bounds: IntSize): Boolean {
        // These rows are direct LazyColumn children. Test both rectangles in their own
        // coordinates: a rotated viewport's bounding box includes clipped parts of a row.
        val row = requireLayoutCoordinates()
        val viewport = row.parentLayoutCoordinates ?: return false
        if (position !in bounds.toSize().toRect() ||
            viewport.localPositionOf(row, position) !in viewport.size.toSize().toRect()) return false
        // Clip to the window root too. Measure finger travel independently of row motion.
        val up = row.localToWindow(position)
        return up in row.boundsInWindow() && (up - down).getDistance() <= currentValueOf(LocalViewConfiguration).touchSlop
    }
}

private class PickFilter(prompt: ScriptPrompt, query: String) {
    private val typed = query.trim()
    val matches = prompt.items.withIndex().filter { (_, item) ->
        typed.isEmpty() || item.title.contains(typed, true) || item.subtitle?.contains(typed, true) == true
    }
    val other = typed.takeIf { prompt.allowOther && it.isNotEmpty() }

    fun firstAnswer(): PromptAnswer? = matches.firstOrNull()?.value?.let { PromptAnswer.Ids(listOf(it.id)) }
        ?: other?.let { PromptAnswer.Text(it) }
}

/**
 * A question in the command palette: its title first, after the name of the [remote] that asks when the phone has
 * more than one, with the action that asks it, then the field, which takes the text of an input question and filters
 * the items of a pick. A single pick answers with the item tapped (or the first one Enter finds); a pick that allows
 * other text offers the typed text as well; a multiple pick checks items and answers with [ScriptPrompt.confirm].
 * Closing the palette answers that the person closed the question.
 *
 * The question comes up uninvited, maybe while the person types into the terminal on a hardware keyboard: as the SSH
 * pool's questions ([UninvitedKeys]), nothing in it is focused and no keyboard comes up until the person touches it,
 * so keys typed for the terminal neither fill its field nor answer it. With an accessibility service on, its controls
 * take focus at once.
 */
@Composable
internal fun ScriptPromptPalette(prompt: ScriptPrompt, remote: String? = null, onAnswer: (PromptAnswer) -> Unit) = key(prompt) {
    val keys = rememberUninvitedKeys()
    val gate = Modifier.keyFocusAfterTouch(keys.canFocus).then(PromptRowTouch)
    // The same field edits an input's initial text or a pick's initial filter.
    // An activity made again has what was typed and chosen (#1367).
    val state = retain { TextFieldState(prompt.value.orEmpty(), TextRange.Zero) }
    val chosen = retain { mutableStateListOf<String>().apply { addAll(prompt.items.filter { it.selected }.map { it.id }) } }
    val confirm = prompt.confirm?.ifBlank { null } ?: "Done"
    // An IME can commit text and send Go before the next composition. Read the same filter at both sites.
    val filter by remember(prompt) { derivedStateOf { PickFilter(prompt, state.text.toString()) } }
    val onGo: () -> Unit = {
        when {
            prompt.input -> onAnswer(PromptAnswer.Text(state.text.toString()))
            // A multiple pick answers in the question's order: the core keeps that order too.
            prompt.multiple -> onAnswer(PromptAnswer.Ids(prompt.items.map { it.id }.filter { it in chosen }))
            else -> filter.firstAnswer()?.let(onAnswer)
        }
    }

    PromptWindow(
        state, onGo = onGo, onDismissRequest = { onAnswer(PromptAnswer.Cancelled) }, modifier = keys.touch,
        // The question's title is the palette's first line, so the field does not repeat it.
        placeholder = prompt.placeholder?.ifBlank { null } ?: if (prompt.input) "" else "Filter",
        keyFocus = keys.canFocus,
    ) { editor ->
        item {
            // As the command palette's "No matching command": the palette's own words, not a row.
            Column(Modifier.padding(VeloTheme.sizes.menuPadding)) {
                // As a pane alert names its remote: "remote · title".
                Text(listOfNotNull(remote, prompt.title).joinToString(" · "), style = VeloTheme.type.body, color = VeloTheme.surface.secondary)
                prompt.action?.ifBlank { null }?.let { Text("Asked by $it", style = VeloTheme.type.caption, color = VeloTheme.surface.secondary) }
            }
        }
        when {
            prompt.input -> item {
                PaletteRow(confirm, modifier = gate.promptAction(editor), onClick = {
                    editor.finishKeys()
                    onGo()
                })
            }
            else -> {
                val matches = filter.matches
                val other = filter.other
                // This index belongs to the original question, so even repeated IDs keep distinct
                // identities through filtering. A new question gets a new palette (including reused calls).
                items(matches, key = { "option:${it.index}:${it.value.id}" }) { (index, item) ->
                    val note = listOfNotNull(item.subtitle, item.detail).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null }
                    SelectMenuItem(
                        item.title, selected = prompt.multiple && item.id in chosen, note = note, checkbox = prompt.multiple,
                        // Tab can focus a row just before the field's last key filters it out.
                        modifier = gate.promptAction(editor) { filter.matches.any { it.index == index } },
                        onClick = {
                            if (!prompt.multiple) onAnswer(PromptAnswer.Ids(listOf(item.id)))
                            else if (!chosen.remove(item.id)) chosen.add(item.id)
                        },
                    )
                }
                if (other != null) item(key = "other:$other") {
                    PaletteRow("Use “$other”", modifier = gate.promptAction(editor), onClick = {
                        // The row may still show the previous text while the new filter is pending.
                        editor.finishKeys()
                        if (other == filter.other) onAnswer(PromptAnswer.Text(other))
                    })
                }
                if (matches.isEmpty() && other == null) item {
                    Text("No matching item", Modifier.padding(VeloTheme.sizes.menuPadding), style = VeloTheme.type.body,
                        color = VeloTheme.surface.secondary)
                }
                if (prompt.multiple) item { PaletteRow(confirm, modifier = gate.promptAction(editor), onClick = onGo) }
            }
        }
    }
}
