package io.github.yhzion.velo.ui

import android.content.Context
import android.graphics.Rect
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.core.shellBlock
import io.github.yhzion.velo.core.takesInput

/** A keyboard paste ([keyboardTextIsPaste]) into [block] of [conn] that waits for the user: the dialog's [title] ([pasteQuestion]) and the [text]. */
internal class KeyboardPaste(val conn: HostConnection, val block: String, val title: String, val text: String)

// Android repeats a down event. Both the terminal encoder and Rex's block input use 2 for a repeat (#1234).
private val KeyEvent.terminalAction: Int
    get() = if (action == KeyEvent.ACTION_DOWN && repeatCount > 0) 2 else action

/**
 * Invisible view that owns the soft keyboard. Committed text goes to `sendText`,
 * key events to `VeloCore.key`, both for the focused block of [connection]. A committed text
 * that is a paste follows the same rule as the pane's Paste action ([pasteTextIntoPane]).
 */
class TerminalInputView(context: Context) : View(context) {
    /** The focused block of [connection]; null while no pane of it is on screen, and while its input is paused ([paneInputPaused]). */
    var target: () -> String? = { null }
    /** The connection that owns [target]'s block; set together with it by the workspace drawing that connection. */
    var connection: HostConnection? = null
        set(value) {
            if (field === value) return
            field?.let { if (it.finishTyping === finishTyping) it.finishTyping = null }
            value?.finishTyping = finishTyping
            field = value
        }
    /**
     * What the keyboard composes, and the character before its cursor, are the pane's that has the focus as the person asks
     * for a new one (#1362) or goes to another ([HostConnection.finishTyping], #1365). All it types from there on is that one's.
     */
    private val finishTyping: () -> Unit = {
        sendLeftComposition()
        if (editors?.preedit.isNullOrEmpty()) forgetImeContext() else restartEditor()
    }
    /** Whether panes of [connection] are on screen while their input is paused ([io.github.yhzion.velo.ui.panesPaused]): a hardware key then goes nowhere. */
    var panesPaused: () -> Boolean = { false }
    /** Sticky modifier meta state from the key bar (e.g. Ctrl); consumed by the next key. */
    var stickyMeta: Int = 0
    /** Told after every key sent to a pane, with the sticky meta or without: the key bar's modifiers were used (#654). */
    var onStickyConsumed: () -> Unit = {}
    /** Opens the pane picker while the workspace has panes available for keyboard actions. */
    internal var onPaneMenuShortcut: (() -> Unit)? = null
    /** Opens the command palette while the workspace is shown and no other overlay is open. */
    internal var onPaletteShortcut: (() -> Unit)? = null
    internal var onPreviousPlaceShortcut: (() -> Unit)? = null
    internal var onNextPlaceShortcut: (() -> Unit)? = null
    /** Ctrl+Shift+Z: asks for what the person closed last back, while the workspace offers it (#631). */
    internal var onUndoCloseShortcut: (() -> Pair<ClosedNotice<HostConnection>, () -> Unit>?)? = null
    /** Ctrl+Alt+Shift+arrow: for a side, the move the workspace offers now, or null when that move is not possible. */
    internal var onMovePaneShortcut: ((PaneDirection) -> (() -> Unit)?)? = null
    /** Asks about a keyboard paste that the terminal would run line by line; null while nothing can ask, and the core then refuses it. */
    internal var onPasteQuestion: ((KeyboardPaste) -> Unit)? = null
    /** A tap gesture sends its key ([taps]): the workspace makes the finger feel it as a key bar key (#309). */
    internal var onTapKey: () -> Unit = {}
    /**
     * The app's run of tap gestures ([TapGestureInput]): it counts on the pane that takes keys
     * ([target], [connection]) and sends its key as the key bar's goes. The workspace sets its keys.
     */
    internal val taps = TapGestureInput<Pair<HostConnection, String>>(
        // The slop is read at each finger: a new display size changes it while the view stays.
        doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout().toLong(),
        slopPx = { ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat() },
        post = { r, ms -> postDelayed(r, ms) },
        unpost = { removeCallbacks(it) },
        now = { android.os.SystemClock.uptimeMillis() },
    ).also { taps ->
        // The pane that takes keys now: none while an overlay, a window over the app, a cover or a
        // lost connection holds them.
        taps.target = { connection?.takeIf { workspaceAcceptsInput && hasWindowFocus() }?.let { c -> target()?.let { c to it } } }
        taps.send = { key ->
            key.keyCode?.let { code ->
                onTapKey()
                if (!finishBarComposition()) sendKey(code, 0, 0)
            }
        }
        taps.paneSelects = { (c, block) -> c.hasSelection(block) }
        // The focus that left the pane and came back ends its run, though the pane takes keys again.
        taps.moves = { (c, _) -> c.focusMoves }
    }

    /**
     * The workspace takes keys now (no overlay, cover or lost connection): when it stops, a run of
     * taps ends unsent, and a request for the keyboard is over.
     */
    var workspaceAcceptsInput = false
        set(value) {
            if (!value) {
                taps.cancel()
                endKeyboardRequest()
            }
            field = value
        }
    val acceptsFocusedInput: Boolean
        get() = workspaceAcceptsInput && hasFocus() && hasWindowFocus()

    /** Whether the terminal can show the on-screen keyboard, not whether it can receive composed text. */
    internal var terminalKeyboardAllowed = true
        set(value) {
            if (value == field) return
            field = value
            if (!value) {
                endKeyboardRequest()
                restartEditor()
            }
        }

    private data class HardwarePress(
        val connection: HostConnection,
        val block: String,
        val stickyMeta: Int,
        val unicode: Int? = null,
    ) {
        fun send(event: KeyEvent) {
            val meta = event.metaState or stickyMeta
            if (unicode != null) connection.key(block, event.keyCode, meta, unicode, event.terminalAction)
            else connection.key(block, event.keyCode, meta, event.getUnicodeChar(meta), event.terminalAction, event.plainChar(meta))
        }
    }
    private val hardwarePresses = mutableMapOf<Pair<Int, Int>, HardwarePress>()
    private val hardwareDeadKey = HardwareDeadKey()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun onCheckIsTextEditor() = true

    // The editors of the keyboard and of an accessibility input method. They write to the bound
    // pane ([editorConnection], [editorBlock]) as it is at each call, so a connection Android
    // keeps follows the pane. Replaced only when the keyboard's input restarts ([restartEditor]).
    private var editors: TerminalEditorState? = null
    // The editors while a window over the app has the focus: what they get waits for the focus.
    private var interruptedEditors: TerminalEditorState? = null
    private var activityResumed = false
    private var editorConnection: HostConnection? = null
    private var editorBlock: String? = null
    // Set when a keyboard paste is asked about: what the keyboard sends after it, before the
    // workspace shows the question and takes the keyboard, must not reach the terminal before it.
    private var pasteAsking = false
    private val keyboardRequest = KeyboardRequest()

    /**
     * Asks Android for the keyboard. The request stays open until the keyboard is up, and is
     * made again when Android starts the input anew before that ([KeyboardRequest]).
     */
    internal fun requestKeyboard() {
        if (!terminalKeyboardAllowed) return
        // showSoftInput may start the input itself before it asks: that start is not a later one.
        keyboardRequest.ended()
        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(this, 0)
        keyboardRequest.asked(keyboardUp())
    }

    /** The keyboard is sent away, or the terminal is no longer the editor that takes the keys: an open request ends. */
    internal fun endKeyboardRequest() = keyboardRequest.ended()

    private fun keyboardUp() = rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true

    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (insets.isVisible(android.view.WindowInsets.Type.ime())) keyboardRequest.keyboardShown()
        return super.onApplyWindowInsets(insets)
    }

    private val accessibleEditor = TerminalAccessibilityEditor(this,
        active = { activityResumed && acceptsFocusedInput && editorConnection === connection && editorBlock != null && editorBlock == target() },
        insert = ::insertAccessibleText,
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = accessibleEditor

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        accessibleEditor.focusEvent(event)
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) {
            hardwareDeadKey.clear()
            forgetImeContext()
            cancelImeInterruption()
            endKeyboardRequest()
            // The keys go elsewhere, as to another field of this window: a row menu still awaited would take them (#1394).
            connection?.rowMenuCancel()
        }
        accessibleEditor.updateVisibility()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // A window over the workspace (a menu, a dialog, the system's) takes the keys: a run of taps ends,
        // and so does a request for the keyboard.
        if (!hasWindowFocus) {
            hardwareDeadKey.clear()
            taps.cancel()
            endKeyboardRequest()
        }
        // A deferred commit must be able to notify services from the visible input field.
        accessibleEditor.updateVisibility()
        if (hasWindowFocus) {
            interruptedEditors?.flushDeferred()
            interruptedEditors?.preeditHidden = false
            interruptedEditors = null
            editors?.preeditHidden = false
        } else {
            // The pane behind the window does not show what the keyboard composes there.
            editors?.preeditHidden = true
            if (hasFocus() && workspaceAcceptsInput && activityResumed) {
                forgetImeContext()
                interruptedEditors = editors
            }
        }
    }

    /** The editors take input again. Android starts the keyboard's input itself when the window gets the focus back. */
    internal fun onActivityResumed() {
        activityResumed = true
        accessibleEditor.updateVisibility()
    }

    /**
     * The editors stay open and refuse input until the resume, so the keyboard never holds a closed
     * one. What they compose goes to its pane ([sendLeftComposition]). What waits behind another
     * window is discarded, not sent.
     */
    internal fun onActivityPaused() {
        sendLeftComposition()
        activityResumed = false
        hardwareDeadKey.clear()
        taps.cancel()
        endKeyboardRequest()
        cancelImeInterruption()
        editors?.discardDeferred()
        accessibleEditor.invalidateTarget()
    }

    private fun cancelImeInterruption() {
        interruptedEditors?.discardDeferred()
        interruptedEditors = null
    }

    internal fun forgetImeContext() {
        editors?.forgetContext()
    }

    private fun insertAccessibleText(text: String): Boolean {
        val destination = connection ?: return false
        val block = target() ?: return false
        val session = destination.state.session ?: return false
        if (destination.composerRunning || text.any { Character.isISOControl(it) && it !in "\n\t" }) return false
        if (text.none { it in "\n\t" }) {
            retireComposition()
            return text.isEmpty() || sendFieldText(destination, block, text)
        }
        // Lines go to a shell as one atomic send of Compose's; a pane of another creator has no such send (#1220), and
        // takes them as a paste, asked about first as the keyboard's paste of them is.
        if (!destination.state.shellBlock(block)) {
            retireComposition()
            pasteTextIntoPane(destination, block, text)
            return true
        }
        val epoch = destination.composerTarget(session, block, requirePaste = true)
        if (epoch == 0L) return false

        // The worker rechecks paste mode before writing. Retire preedit only for an
        // admitted send, before the IME can submit its old candidate a second time.
        val accepted = destination.sendComposer(session, block, text, null, null, epoch) { error ->
            if (error != null) destination.error = error.message
            else if (destination.state.session == session) notifyFieldChange(destination, block)
        }
        if (accepted) retireComposition()
        return accepted
    }

    internal fun disconnectInput() {
        workspaceAcceptsInput = false
        hardwareDeadKey.clear()
        connection = null
        target = { null }
        panesPaused = { false }
        onPaneMenuShortcut = null
        onPaletteShortcut = null
        onPreviousPlaceShortcut = null
        onNextPlaceShortcut = null
        onUndoCloseShortcut = null
        onMovePaneShortcut = null
        onPasteQuestion = null
        onTapKey = {}
        refreshEditorTarget()
        terminalKeyboardAllowed = true
    }

    /**
     * Binds the editors to the pane that takes the keys now, or to none: as the workspace is drawn,
     * and before an editor writes. The editors stay open
     * and follow it: Android's connections to them are kept, and write to nothing while no pane
     * is bound. A composition was for the pane before: it is sent there ([sendLeftComposition]), unless
     * the pane is a new one that got what was typed for it ([HostConnection.inputWentOn]). There it
     * goes on, and the keyboard is told nothing: told of a cursor that moved, Gboard drops a
     * composition it has just started.
     */
    internal fun refreshEditorTarget() {
        val block = if (workspaceAcceptsInput) target() else null
        if (editorConnection === connection && editorBlock == block) return
        // A new tab or pane the person asked for, which got what they typed meanwhile (#1362).
        val before = editorBlock
        val wentOn = editorConnection === connection && before != null && block != null && connection?.inputWentOn(before, block) == true
        // The workspace has taken the keys, or the pane that asked is left: the question holds the paste now.
        pasteAsking = false
        // Before the binding changes: the pane before still shows the composition that goes on or ends here.
        if (wentOn) editors?.leavePane()
        else {
            sendLeftComposition()
            hardwareDeadKey.clear()
            retireComposition()
        }
        editorConnection = connection
        editorBlock = block
        editors?.showPreedit()
        accessibleEditor.invalidateTarget()
    }

    /**
     * The input leaves the bound pane: something covers it, another one gets the focus, the app is left, or Android ends
     * the keyboard's connection, as when a menu with a window of its own opens. What the keyboard composes goes to the pane
     * first, as an ordinary text field keeps it (#1365): the pane shows it already, and a keyboard composes a whole Korean
     * word until the space. The caller drops the composition then. Not sent: to a pane whose connection is down, which
     * takes no input; lines, which could need a question ([pasteTextIntoPane]); and what was composed behind another
     * window, as a dictation can be, which the pane never showed. True when the pane has all of it.
     */
    private fun sendLeftComposition(): Boolean {
        val state = editors ?: return false
        if (pasteAsking || !activityResumed || state.unseen) return false
        val text = state.unsent()
        if (keyboardTextIsPaste(text)) return false
        boundPane { host, block -> return !paneInputPaused(host.state.status) && (text.isEmpty() || sendFieldText(host, block, text)) }
        return false
    }

    /**
     * The bound pane changes, or gets text from elsewhere. A composition the editors hold
     * ([holdsTerminalComposition]) is dropped, not sent, and the keyboard's input restarts so
     * that the keyboard forgets it. Without one the editors and Android's connections to them
     * stay: only the character the keyboard reads before its cursor is no longer there, and the
     * keyboard is told so.
     */
    private fun retireComposition() {
        if (editors?.holdsComposition() == true) restartEditor() else forgetImeContext()
    }

    /**
     * Closes the editors and restarts the keyboard's input: the keyboard forgets the composition
     * it holds, and its next key starts afresh. Called only to retire such a composition: one the
     * editors hold when the pane changes or gets text from elsewhere ([retireComposition]), one
     * that a key of the app has just sent ([finishBarComposition]), or one that an armed modifier
     * took as its key before it reached the editors ([sendArmedKey]).
     */
    private fun restartEditor() {
        cancelImeInterruption()
        editors?.close()
        editors = null
        if (hasFocus()) context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(this)
    }

    /**
     * Sends what the keyboard is composing before a key of the bar or a hardware key, and
     * restarts the keyboard's input: the keyboard still holds that composition. True while a
     * paste waits for its question ([pasteTextIntoPane]), whether this composition or a commit
     * just before it asked: the key then waits with it and the caller does not send it.
     */
    fun finishBarComposition(): Boolean {
        if (pasteAsking) return true
        if (editors?.composing?.finishBeforeExternalKey() != true) return false
        restartEditor()
        return pasteAsking
    }

    /**
     * Text from a pane's menu or its selection is about to go to the pane. What the keyboard
     * composes goes first, as before a key of the bar ([finishBarComposition]), and the keyboard
     * starts afresh: letters it streamed (#18) would otherwise be edited after the paste, erasing
     * it. An editor that cannot send now (a window over the app) has its composition retired.
     * True while a paste waits for its question: the caller does not paste then.
     */
    fun finishCompositionBeforePaste(): Boolean {
        if (finishBarComposition()) return true
        retireComposition()
        return false
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_SEND
        // A keyboard offers its images only for the types declared here (#160).
        declareKeyboardContent(outAttrs)
        // Android starts the input anew and has dropped a request it had not answered (#299). Asked
        // again once this start is made: a request from inside it would be dropped with the first.
        if (keyboardRequest.open) post {
            if (keyboardRequest.inputStarted(keyboardUp(), acceptsFocusedInput)) requestKeyboard()
        }
        // A new connection joins the live editors, which follow the bound pane ([refreshEditorTarget]).
        val state = editors ?: run {
            cancelImeInterruption()
            TerminalEditorState({ start, end ->
                // Also while no pane is bound: the editors stay through that time, and the keyboard
                // has to learn that the character it typed is no longer before its cursor.
                if (hasFocus() && hasWindowFocus() && activityResumed) {
                    context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.updateSelection(this, start, end, -1, -1)
                }
            }, preeditShown = { text ->
                if (text.isNotEmpty()) hardwareDeadKey.clear()
                boundPane { host, block -> host.preedit(block, text) }
            }).also {
                it.preeditHidden = !hasWindowFocus()
                editors = it
            }
        }
        val preedit = state.preedit
        outAttrs.initialSelStart = android.text.Selection.getSelectionStart(preedit).coerceAtLeast(0)
        outAttrs.initialSelEnd = android.text.Selection.getSelectionEnd(preedit).coerceAtLeast(0)
        // Read at each call: the editor writes to the pane bound then, and to nothing while none is.
        fun bound() = !pasteAsking && editors === state && workspaceAcceptsInput && hasFocus() &&
            editorConnection != null && editorConnection === connection && editorBlock != null && editorBlock == target()
        return TerminalEditor(this,
            // The pane that takes the keys can change before the workspace draws it and binds the editors to it (#1351).
            accepts = {
                refreshEditorTarget()
                bound() && hasWindowFocus() && activityResumed
            },
            interrupted = { state === interruptedEditors && bound() && activityResumed },
            state = state,
            commit = ::emitText,
            finish = { text -> boundPane { host, block -> sendFieldText(host, block, text) } },
            key = { code -> sendKey(code, 0, if (code == KeyEvent.KEYCODE_ENTER) 13 else 0) },
            makeRoom = ::sendOwnBackspace,
            forward = { event -> boundPane { host, block -> forward(event, host, block) } },
            armedKey = ::sendArmedKey,
            plainInput = { stickyMeta == 0 },
            paste = { text -> boundPane { host, block -> pasteTextIntoPane(host, block, text) } },
            latinFinal = { keyboardLatinIsFinal(keyboardLanguage()) },
            content = ::pasteKeyboardContent,
            left = { editors === state && sendLeftComposition() },
        )
    }

    /**
     * An image the keyboard inserts (#160), from its clipboard strip for example, goes to the bound
     * pane as a file from the clipboard does (#109): the server types its path, without Enter.
     * True when the paste started. False, and nothing sent, for content without a `content:` URI,
     * with no pane bound, while a paste waits for its question, when the read grant is refused, and
     * when the paste is refused at once (another send). The grant lasts until the file is read.
     */
    private fun pasteKeyboardContent(info: InputContentInfo, flags: Int): Boolean {
        val host = editorConnection
        val block = editorBlock
        val bound = host != null && block != null
        if (!keyboardContentAccepted(info.contentUri.scheme, bound) || host == null || block == null) return false
        // What the keyboard composes goes first, as before the other pastes.
        if (finishCompositionBeforePaste()) return false
        val granted = flags and InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0
        if (granted) {
            try {
                info.requestPermission()
            } catch (_: Exception) {
                host.error = REFUSED
                return false
            }
        }
        val file = keyboardContentFile(info.contentUri, info.description)
        return pasteFileIntoPane(context, host, block, file, onReadDone = { if (granted) info.releasePermission() })
    }

    /**
     * The language of the keyboard's current subtype, null when it names none. Read for each
     * letter that would stream (#18): a keyboard switches its language without a new connection.
     */
    private fun keyboardLanguage(): String? {
        val subtype = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.currentInputMethodSubtype ?: return null
        @Suppress("DEPRECATION") // The tag is empty for a subtype declared with a locale string only.
        return subtype.languageTag.ifEmpty { subtype.locale }
    }

    /** Runs [action] for the pane the editors are bound to ([refreshEditorTarget]): nothing while none is bound. */
    private inline fun boundPane(action: (HostConnection, String) -> Unit) {
        val host = editorConnection ?: return
        val block = editorBlock ?: return
        action(host, block)
    }

    /**
     * Shared by keyboard and clipboard paste: the core frames text for bracketed paste; unsafe
     * unbracketed text must be confirmed. Without a confirmation handler the core refuses it. A pane that
     * takes no input now (#1220) gets nothing, and a pane of another creator is asked about as an unbracketed
     * terminal is ([pastesBracketed]).
     */
    internal fun pasteTextIntoPane(destination: HostConnection, block: String, text: String) {
        if (!destination.state.takesInput(block)) return
        hardwareDeadKey.clear()
        forgetImeContext()
        val title = pasteQuestion(text, destination.pastesBracketed(block))
        val ask = onPasteQuestion
        if (title == null || ask == null) return sendPanePaste(destination, block, text, confirmed = false)
        pasteAsking = true
        ask(KeyboardPaste(destination, block, title, text))
    }

    /** The paste goes, once asked about where it was ([pasteTextIntoPane]): read at the send, a pane that takes no input since gets none (#1220). */
    internal fun sendPanePaste(destination: HostConnection, block: String, text: String, confirmed: Boolean) {
        if (!destination.state.takesInput(block)) return
        if (destination.paste(block, text, confirmed) && text.isNotEmpty()) notifyFieldChange(destination, block)
    }

    /**
     * The question about a keyboard paste was answered or ended: the pane takes the keyboard's
     * input again. Nothing restarts here: a composition that a key of the app ended as a paste
     * was retired with that key ([finishBarComposition]).
     */
    internal fun pasteAnswered() {
        pasteAsking = false
    }

    /** Macro steps own their modifiers. Leave the bar latch alone for the next ordinary key. */
    internal fun sendMacro(host: HostConnection, steps: List<io.github.yhzion.velo.MacroStep>): Boolean {
        hardwareDeadKey.clear()
        val block = target() ?: return false
        val session = host.state.session ?: return false
        // A key bar tap doesn't require the hidden IME view to have keyboard focus.
        fun writable() = activityResumed && workspaceAcceptsInput && hasWindowFocus() && !pasteAsking &&
            connection === host && editorConnection === host && editorBlock == block && target() == block &&
            host.connected && !host.composerRunning && host.state.session == session
        if (!writable()) return false
        val epoch = host.composerTarget(session, block)
        if (epoch == 0L || finishBarComposition()) return false
        forgetImeContext()
        return dispatchMacro(steps, { writable() && host.composerTarget(session, block) == epoch },
            text = { host.sendText(block, it) },
            key = { code, meta, unicode, action -> host.key(block, code, meta, unicode, action) })
    }

    fun sendText(text: String) {
        forgetImeContext()
        emitText(text)
    }

    private fun emitText(text: String) {
        hardwareDeadKey.clear()
        val block = target() ?: return
        val a = connection ?: return
        if (stickyMeta != 0 && text.codePointCount(0, text.length) == 1) {
            val cp = text.codePointAt(0)
            // Android names a key for a letter and a digit only. Any other character goes with 0, and the core
            // finds the key that types it (Keys.zig, chordOf): a program may need it to see the modifier (#1326).
            val code = KeyEvent.keyCodeFromString("KEYCODE_" + text.uppercase()).takeIf { it != KeyEvent.KEYCODE_UNKNOWN } ?: 0
            val shifted = if (stickyMeta and KeyEvent.META_SHIFT_ON != 0) {
                val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
                val key = map.getEvents(text.toCharArray())?.firstOrNull {
                    it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode)
                }
                key?.let { map.get(it.keyCode, it.metaState or KeyEvent.META_SHIFT_ON) }
                    ?.takeIf { it > 0 } ?: Character.toUpperCase(cp)
            } else cp
            sendKey(code, stickyMeta, shifted)
            return
        }
        sendFieldText(a, block, text)
    }

    private fun sendFieldText(host: HostConnection, block: String, text: String): Boolean {
        hardwareDeadKey.clear()
        if (!host.sendText(block, text)) return false
        if (text.isNotEmpty()) notifyFieldChange(host, block)
        // Typed with no modifier waiting, it is a key between two taps of one: the next tap is a first tap (#654). Text
        // that goes plain while one waits leaves it waiting, as before.
        if (text.isNotEmpty() && stickyMeta == 0) consumeStickyMeta()
        return true
    }

    // A paste may finish after a question or in a worker. Never announce it on another pane.
    private fun notifyFieldChange(host: HostConnection, block: String) {
        if (host === editorConnection && block == editorBlock) accessibleEditor.textSubmitted()
    }

    fun sendKey(keyCode: Int, meta: Int, unicode: Int) {
        hardwareDeadKey.clear()
        forgetImeContext()
        val block = target() ?: return
        val a = connection ?: return
        val m = meta or stickyMeta
        a.key(block, keyCode, m, unicode, KeyEvent.ACTION_DOWN)
        a.key(block, keyCode, m, unicode, KeyEvent.ACTION_UP)
        consumeStickyMeta()
    }

    /**
     * The Backspace with which the editor erases what a composition replaces. The person typed none, so
     * the armed modifiers stay out of it and wait for a key: Ctrl+Backspace would delete a word.
     */
    private fun sendOwnBackspace() {
        if (stickyMeta == 0) return sendKey(KeyEvent.KEYCODE_DEL, 0, 0)
        boundPane { host, block ->
            host.key(block, KeyEvent.KEYCODE_DEL, 0, 0, KeyEvent.ACTION_DOWN)
            host.key(block, KeyEvent.KEYCODE_DEL, 0, 0, KeyEvent.ACTION_UP)
        }
    }

    /**
     * With Ctrl or Alt of the key bar armed, [text] the keyboard composes — one jamo of the
     * two-set Korean layout or one Latin letter — is sent as that modifier with the Latin key
     * of its place ([armedKeyText]): Ctrl with the Korean C key is Ctrl+C, and so is the c a predicting
     * English keyboard composes. One other character that no input method converts, such as é or с, goes with the
     * modifier too, as when it is committed. True when it was sent. The keyboard still holds the text as
     * its composition, so the editor is restarted and the next key starts afresh.
     */
    private fun sendArmedKey(text: String): Boolean {
        val key = armedKeyText(text, stickyMeta) ?: return false
        // The armed modifier takes the key of the jamo or the letter, as it takes a direct commit.
        sendText(key)
        restartEditor()
        return true
    }

    internal fun dispatchHardwareKey(event: KeyEvent, terminalOwnsFocus: Boolean): Boolean {
        val key = event.deviceId to event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            hardwarePresses.remove(key)
            if (!terminalOwnsFocus) return false
            val destination = connection ?: return false
            val block = target() ?: return false
            forgetImeContext()
            // The key comes after the syllable the keyboard is still composing ([keyFlushesComposition]).
            val modifier = KeyEvent.isModifierKey(event.keyCode)
            if (keyFlushesComposition(modifier = modifier) && finishBarComposition()) return true
            withHardwareStickyMeta(stickyMeta, modifier, ::consumeStickyMeta) { meta ->
                val effectiveMeta = event.metaState or meta
                val raw = event.getUnicodeChar(effectiveMeta)
                val resolved = hardwareDeadKey.press(modifier, effectiveMeta, raw)
                // Pin dead-key and composed code points across repeat and release so releasing Shift
                // before the physical key still reports the dead accent on ACTION_UP (#910).
                val pinned = resolved.takeIf { resolved != raw || isDeadKeyUnicode(resolved) && !leftAltAlone(effectiveMeta) }
                val press = HardwarePress(destination, block, meta, pinned)
                hardwarePresses[key] = press
                press.send(event)
            }
            return true
        }

        // In a key chord, downTime can refer to a different key.
        val press = hardwarePresses[key] ?: return false
        when (event.action) {
            KeyEvent.ACTION_UP -> {
                hardwarePresses.remove(key)
                // Release the original pane even after a workspace switch.
                press.send(event)
            }
            KeyEvent.ACTION_DOWN -> {
                if (terminalOwnsFocus && press.connection === connection && press.block == target()) {
                    press.send(event)
                }
            }
        }
        return true
    }

    private fun forward(event: KeyEvent, destination: HostConnection, block: String) {
        if (event.action == KeyEvent.ACTION_DOWN) hardwareDeadKey.clear()
        val meta = event.metaState or stickyMeta
        destination.key(block, event.keyCode, meta, event.getUnicodeChar(meta), event.terminalAction, event.plainChar(meta))
        if (event.action == KeyEvent.ACTION_UP) consumeStickyMeta()
    }

    /**
     * A key went to the pane: the key bar lets its armed modifiers go and keeps the locked ones ([onStickyConsumed]).
     * Also with none armed, so that a modifier tapped after any key is a first tap again (#654).
     */
    private fun consumeStickyMeta() {
        stickyMeta = 0
        onStickyConsumed()
    }
}

/**
 * What the key types with Ctrl, Alt and Meta taken out of [meta], 0 when none of them is held. Android gives no
 * character with Ctrl, and the default key map gives one for left Alt; the core chooses between the two
 * (`Keys.eventChar` and `Keys.ctrlChar`, #1339, #1344).
 */
private fun KeyEvent.plainChar(meta: Int): Int {
    val chord = KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK
    return if (meta and chord == 0) 0 else getUnicodeChar(meta and chord.inv())
}

/** Android gives the lengths on each side of the cursor separately. */
internal inline fun sendSurroundingDeletes(before: Int, after: Int, send: (Int) -> Unit) {
    repeat(before.coerceAtLeast(0)) { send(KeyEvent.KEYCODE_DEL) }
    repeat(after.coerceAtLeast(0)) { send(KeyEvent.KEYCODE_FORWARD_DEL) }
}
