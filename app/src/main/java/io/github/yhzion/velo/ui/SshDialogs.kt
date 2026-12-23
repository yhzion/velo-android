package io.github.yhzion.velo.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.round
import io.github.yhzion.velo.ConnectionFailure
import io.github.yhzion.velo.SshQuestion
import io.github.yhzion.velo.SshQuestions
import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.ui.theme.DialogExtra
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

/*
 * What the SSH pool asks the user (SshQuestions.pending): the host key dialog and the dialog
 * for a password or a keyboard-interactive prompt, and what the failure notice says of an SSH
 * login. The words are the comparison page's and the desktop's; the models are pure, so the JVM
 * tests read them.
 */

/** A remote row's note while its SSH login waits for the user ([remoteRowNote]). */
internal const val NEEDS_ANSWER_NOTE = "needs your answer"

/** The label of the control that copies a failure's or a question's one-line command (convenience C). */
internal const val COPY_COMMAND = "Copy command"

/** What the failure notice of [remote] says while its SSH login waits for the user. */
internal fun needsAnswerText(remote: String) = "$remote needs your answer to connect."

/** The login [target] (`ssh://user@host[:port]`) as the dialogs name it: `user@host[:port]`. */
internal fun sshLogin(target: String): String = target.substringAfter("://")

/** The user and the host of the login [target] as the pool's sentences name them: an IPv6 host without brackets. */
private fun loginParts(target: String): Pair<String, String> {
    val login = sshLogin(target)
    val authority = login.substringAfterLast('@')
    val host = if (authority.startsWith('[')) authority.substringAfter('[').substringBefore(']') else authority.substringBefore(':')
    return login.substringBeforeLast('@') to host
}

/** How OpenSSH names a host key type in "… key fingerprint is": `ssh-ed25519` is ED25519. */
internal fun keyTypeName(keyType: String): String = when {
    keyType == "ssh-ed25519" -> "ED25519"
    keyType.startsWith("ecdsa-") -> "ECDSA"
    keyType == "ssh-rsa" -> "RSA"
    else -> keyType
}

/**
 * The command that prints the host's own fingerprint of a key of [keyType], run on the host to
 * compare. It reads the file the pool's `host_key_changed` fix reads (`errHostKeyChanged`).
 * Termux keeps its host keys under `$PREFIX/etc/ssh` and sets `PREFIX`. Linux and macOS leave
 * `PREFIX` unset, so on them the command reads `/etc/ssh`. `"$PREFIX"` is quoted so that fish,
 * which drops a word with an unset unquoted variable, reads it as empty too.
 */
internal fun hostKeyCommand(keyType: String): String {
    val file = when {
        keyType.startsWith("ecdsa-") -> "ecdsa"
        keyType == "ssh-rsa" -> "rsa"
        else -> "ed25519"
    }
    return "ssh-keygen -lf \"\$PREFIX\"/etc/ssh/ssh_host_${file}_key.pub"
}

/** The words of the host key dialog. */
internal data class HostKeyText(
    val title: String, val intro: String, val fingerprint: String, val compare: String, val command: String,
    val copy: String, val cancel: String, val confirm: String,
)

/** What the host key dialog says about [q], a `hostkey` question: the login, the key and how to check it on the host. */
internal fun hostKeyText(q: SshQuestion) = HostKeyText(
    title = "Check the host key",
    intro = "${sshLogin(q.target)} is new to this phone. Its ${keyTypeName(q.keyType)} key fingerprint is",
    fingerprint = q.fingerprint,
    compare = "Compare it on the host:",
    command = hostKeyCommand(q.keyType),
    copy = COPY_COMMAND,
    cancel = "Cancel",
    confirm = "Trust and connect",
)

/**
 * The words of the dialog that asks for a password or a prompt's answer: what is asked
 * ([sentence]), why it is asked again ([refused]), what Velo keeps ([note]), the phone key's
 * option of convenience A ([keyOption]) and whether the answer is hidden ([masked]).
 */
internal data class AnswerText(
    val title: String, val sentence: String, val refused: String?, val note: String?, val keyOption: String?, val masked: Boolean,
    val cancel: String = "Cancel", val confirm: String = "Log in",
)

/**
 * What the dialog for [q] says. A password: the pool's prompt, a notice if the previous
 * password was rejected, what Velo keeps and the key option. A proxy password (#888) is
 * hidden, asks once per login, is never kept, and has no key option. A prompt
 * (keyboard-interactive) is the host's own text under the login's name; its answer is never
 * kept, and is hidden unless the host lets it show ([SshQuestion.echo]).
 */
internal fun answerText(q: SshQuestion): AnswerText {
    if (q.kind == "password") {
        val (user, host) = loginParts(q.target)
        return AnswerText(
            title = "Password", sentence = q.text, refused = if (q.retry) "Password rejected for $user on $host." else null,
            note = "Velo saves it on this phone, encrypted.", keyOption = "Use this phone's key from now on", masked = true,
        )
    }
    if (q.kind == "proxy_password") {
        return AnswerText(
            title = "Proxy password",
            sentence = "${q.text}\nFor ${sshLogin(q.target)}.",
            refused = if (q.retry) "Proxy rejected the previous password." else null,
            note = "Velo never keeps it on this phone.",
            keyOption = null,
            masked = true,
        )
    }
    return AnswerText(title = sshLogin(q.target), sentence = q.text, refused = if (q.retry) "The host is requesting another answer." else null,
        note = null, keyOption = null, masked = !q.echo)
}

/** Whether "Log in" sends [text] for [q]: a password or proxy password must have something in it; a prompt may be answered with nothing. */
internal fun canLogIn(q: SshQuestion, text: String): Boolean =
    (q.kind != "password" && q.kind != "proxy_password") || text.isNotEmpty()

/** One answer for [io.github.yhzion.velo.SshQuestions.answer], field for field. */
internal data class SshAnswer(val id: Long, val text: String, val ok: Boolean, val savePassword: Boolean, val installKey: Boolean) {
    // It may hold a password: never in a log or a test's message.
    override fun toString() = "SshAnswer(id=$id, ok=$ok, savePassword=$savePassword, installKey=$installKey)"
}

/**
 * The answer a dialog gives [q]: [ok] false (Cancel, Back, a tap beside it) declines it with
 * no text; [io.github.yhzion.velo.SshQuestions.answer] sends the pool [io.github.yhzion.velo.SSH_CANCEL]
 * for it. Trust answers a host key. A password is saved once its login connects, and with
 * [useKey] the phone key is installed then (convenience A). A prompt's answer is never kept.
 */
internal fun sshAnswer(q: SshQuestion, text: String, ok: Boolean, useKey: Boolean): SshAnswer = when {
    !ok -> SshAnswer(q.id, "", ok = false, savePassword = false, installKey = false)
    q.kind == "hostkey" -> SshAnswer(q.id, "", ok = true, savePassword = false, installKey = false)
    q.kind == "password" -> SshAnswer(q.id, text, ok = true, savePassword = true, installKey = useKey)
    else -> SshAnswer(q.id, text, ok = true, savePassword = false, installKey = false)
}

/**
 * Whether a question dialog's controls may take key focus: once the user [touched] it (keys
 * typed for the terminal before that must not answer it), or at once while an accessibility
 * service is on ([accessibilityOn]): TalkBack, Switch Access and Voice Access click without a
 * touch, and the focus their click asks for would otherwise be refused.
 */
internal fun questionTakesKeys(touched: Boolean, accessibilityOn: Boolean): Boolean = touched || accessibilityOn

/** How a question dialog can be left without its confirming button. */
internal enum class QuestionExit { Cancel, Back, TapOutside }

/**
 * What leaving the dialog of [q] by [exit] answers (ruling P10): only Cancel declines, and the
 * login stops until Reconnect. Back and a tap beside the dialog answer nothing and do nothing:
 * the question has no time of its own (#786), and stays on screen until it is answered, canceled,
 * or its login is closed (#630).
 */
internal fun exitAnswer(q: SshQuestion, exit: QuestionExit): SshAnswer? =
    if (exit == QuestionExit.Cancel) sshAnswer(q, "", ok = false, useKey = false) else null

/**
 * Convenience B: the command that adds the public key [line] to `~/.ssh/authorized_keys`, typed
 * in a terminal on the host. A quote in the line (an imported key's comment) is escaped, so it
 * cannot end the quoted line early.
 */
internal fun sshInstallCommand(line: String): String =
    "mkdir -p ~/.ssh && chmod 700 ~/.ssh && echo '${line.replace("'", "'\\''")}' >> ~/.ssh/authorized_keys"

/** What the failure notice says ([text]) and the one-line command "Copy command" copies ([fix]; null: no such control). */
internal data class FailureNotice(val text: String, val fix: String?)

/**
 * The failure notice of a remote that is down (the empty pane area, the rail's popover):
 * its [failure] and that failure's fix (convenience C), copied exactly as the pool gave it. A
 * login that [needsAnswer] says so instead, with no fix: the pool reports as "declined" a question
 * that ended without the user's answer, although the user canceled nothing, and Reconnect asks again.
 */
internal fun failureNotice(failure: ConnectionFailure?, needsAnswer: Boolean, remote: String): FailureNotice? = when {
    needsAnswer -> FailureNotice(needsAnswerText(remote), null)
    failure == null -> null
    else -> FailureNotice(failure.text, failure.fix.ifEmpty { null })
}

/**
 * What the passing notice says for [error]: the "declined" sentence of a login that only went
 * unanswered ([needsAnswer]) says that it needs an answer, as [failureNotice] does. Every other
 * notice, a command's among them, stays as it is.
 */
internal fun errorNotice(error: String, failure: ConnectionFailure?, needsAnswer: Boolean, remote: String): String =
    if (needsAnswer && failure?.code == "declined" && error == failure.text) needsAnswerText(remote) else error

/** Put [text] on the clipboard: a command or a public key, nothing secret. */
internal fun copyPlainText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Velo", text))
}

/** Offer [text] to another app through the share sheet. */
internal fun shareText(context: Context, text: String) {
    val chooser = Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        // No app takes text: Copy is beside it.
    }
}

/** A command, a fingerprint or a key, in a monospaced block that can be selected. */
@Composable
internal fun CodeBlock(text: String, modifier: Modifier = Modifier, textTag: String? = null) {
    CodeBlock(AnnotatedString(text), modifier, if (textTag != null) Modifier.testTag(textTag) else Modifier)
}

/** A [CodeBlock] of a [text] with looks of its own; [under] lies under the text, from the same corner. */
@Composable
private fun CodeBlock(
    text: AnnotatedString, modifier: Modifier, textModifier: Modifier, selection: SelectionState = rememberSelectionState(),
    onTextLayout: (TextLayoutResult) -> Unit = {}, under: @Composable () -> Unit = {},
) {
    val s = VeloTheme.sizes
    SelectionContainer(selection, modifier.fillMaxWidth().clip(rounded(VeloTheme.radii.tile)).background(VeloTheme.surface.glass)
        .padding(horizontal = s.rowPadding, vertical = s.menuPadding)) {
        Box {
            under()
            // As wide as the block, so that a press beside a short line selects in it.
            Text(text, Modifier.fillMaxWidth().then(textModifier), style = VeloTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                color = VeloTheme.surface.text, onTextLayout = onTextLayout)
        }
    }
}

/**
 * The SSH pool's question the user answers now ([SshQuestions.pending]), as a dialog over
 * whatever screen is up. Only Cancel declines it ([exitAnswer]); Back and a tap beside it do
 * nothing. Each question gets a dialog of its own, so nothing typed for one reaches another.
 * The question comes up uninvited, maybe while the user types into the terminal on a hardware
 * keyboard: [QuestionDialog] takes no key until the user touches it.
 */
@Composable
internal fun SshQuestionDialog(questions: SshQuestions) {
    val pending by questions.pending.collectAsState()
    val q = pending ?: return
    val send = { a: SshAnswer -> questions.answer(a.id, a.text, a.ok, a.savePassword, a.installKey) }
    key(q.id) {
        when (q.kind) {
            "hostkey" -> HostKeyDialog(q, send)
            "notice" -> HostNoticeDialog(q, hide = { questions.hideNotice(q.id) })
            else -> AnswerDialog(q, send)
        }
    }
}

/** A web link in a host's message: from [start] to [end] of it, where [address] is written out. */
internal class HostLink(val start: Int, val end: Int, val address: String)

/** The web [links] in a host's message, and the one of them the Open button opens; null for no button. */
internal class HostLinks(val links: List<HostLink>, val open: HostLink?)

/** The links the core finds in a host's [message] ([VeloCore.hostLinks]). */
internal fun hostLinks(message: String): HostLinks {
    val found = VeloCore.hostLinks(message) ?: return HostLinks(emptyList(), null)
    val links = found.drop(1).chunked(2) { (start, end) -> HostLink(start, end, message.substring(start, end)) }
    return HostLinks(links, links.getOrNull(found[0]))
}

/**
 * "This host is waiting": what a host wrote while its login waits, such as the page where the person approves it.
 * Hide and Copy message stay on the phone and answer nothing. A tap on a web link of the message opens it, as Open
 * does with the one `https` address (#1328). The host is not trusted: the message shows each address whole, and as
 * the dialog comes up uninvited, keys typed for the terminal reach neither a link nor Open ([rememberUninvitedKeys]).
 */
@Composable
private fun HostNoticeDialog(q: SshQuestion, hide: () -> Unit) {
    val context = LocalContext.current
    val keys = rememberUninvitedKeys()
    val found = remember(q.text) { hostLinks(q.text) }
    val doubleTapMillis = LocalViewConfiguration.current.doubleTapTimeoutMillis
    val taps = remember { LinkTapGate(doubleTapMillis) }
    var failure by remember { mutableStateOf<String?>(null) }
    var failures by remember { mutableIntStateOf(0) }
    fun open(link: HostLink) {
        if (!taps.take(SystemClock.uptimeMillis())) return
        failure = launchLink(context, link.address, privateLink = true).notice(link.address)
        if (failure != null) failures++
    }
    val openIt = found.open?.let { link ->
        DialogExtra("Open", Modifier.keyFocusAfterTouch(keys.canFocus), contentDescription = "Open ${link.address}") { open(link) }
    }
    VeloDialog("This host is waiting", onDismissRequest = hide, modifier = keys.touch, text = sshLogin(q.target),
        cancelText = "Hide", confirmText = "Copy message", onConfirm = { copyPlainText(context, q.text) }, keyFocus = { true }, extra = openIt) {
        // A screen reader hears why a link did not open, as it hears of a copy.
        val said = remember { BringIntoViewRequester() }
        WithCopiedNote(failure, VeloTheme.space.s8, Modifier.padding(horizontal = VeloTheme.sizes.menuPadding).bringIntoViewRequester(said), Modifier.fillMaxWidth()) {
            HostMessage(q.text, found.links, keys.canFocus, ::open)
        }
        // Open stands beside a long message, whose end is out of sight.
        LaunchedEffect(failures) { if (failures > 0) said.bringIntoView() }
    }
}

/**
 * A host's [message], in a block where a tap on an address of [links] calls [open]: the finger comes down on it and
 * leaves it there. A long press selects, as in every [CodeBlock], and the tap that ends a selection opens nothing. A screen reader gets the links as Compose's own
 * ([LinkAnnotation]); in the text drawn, those take every press on and near them, so that the address could not be
 * selected and a long press opened it. Keys reach each link while [canFocus] says so ([LinkKeyStop]).
 */
@Composable
private fun HostMessage(message: String, links: List<HostLink>, canFocus: () -> Boolean, open: (HostLink) -> Unit) {
    val look = SpanStyle(color = VeloTheme.surface.actionText, textDecoration = TextDecoration.Underline)
    val shown = buildAnnotatedString {
        append(message)
        for (link in links) addStyle(look, link.start, link.end)
    }
    val spoken = buildAnnotatedString {
        append(message)
        for (link in links) addLink(LinkAnnotation.Url(link.address) { open(link) }, link.start, link.end)
    }
    var layout by remember(message) { mutableStateOf<TextLayoutResult?>(null) }
    fun linkAt(at: Offset) = layout?.let { text -> links.find { link -> (link.start until link.end).any { at in text.getBoundingBox(it) } } }
    val selection = rememberSelectionState()
    val taps = Modifier.pointerInput(links, selection) {
        awaitEachGesture {
            val down = awaitFirstDown().position
            val pressed = if (selection.selectedTexts.isEmpty()) linkAt(down) else null
            // Null once the press selects or scrolls.
            val up = waitForUpOrCancellation()
            if (pressed != null && up != null && linkAt(up.position) == pressed) open(pressed)
        }
    }
    CodeBlock(shown, Modifier, taps.semantics { text = spoken }, selection, onTextLayout = { layout = it }) {
        layout?.let { text -> for (link in links) LinkKeyStop(text.getPathForRange(link.start, link.end), Modifier.keyFocusAfterTouch(canFocus)) { open(link) } }
    }
}

/**
 * Where Tab stops at a link of a host's message: a button of the link's [outline], for keys alone. It lies under the
 * text, which takes the touches, and a screen reader has the link in the text.
 */
@Composable
private fun LinkKeyStop(outline: Path, modifier: Modifier, open: () -> Unit) {
    val at = outline.getBounds()
    val extent = with(LocalDensity.current) { at.size.toDpSize() }
    val shape = remember(outline) { GenericShape { _, _ -> addPath(outline, -at.topLeft) } }
    // Compose lets a short button take touches around it too, and so beside the text.
    val rules = LocalViewConfiguration.current
    val exact = remember(rules) { object : ViewConfiguration by rules { override val minimumTouchTargetSize get() = DpSize.Zero } }
    CompositionLocalProvider(LocalViewConfiguration provides exact) {
        Box(Modifier.offset { at.topLeft.round() }.size(extent).clip(shape).clearAndSetSemantics {}.then(modifier).clickable(onClick = open))
    }
}

/**
 * The ways out of a question dialog: Cancel calls [onDismissRequest] with what it answers;
 * Back and a tap beside the dialog are switched off when they answer nothing ([exitAnswer]).
 *
 * Nothing in it is focused when it opens, and nothing can take key focus until the user
 * touches it ([content] gets the rule for its own controls): keys typed for the terminal
 * neither fill its field nor press Cancel, and Enter does nothing. A field gets the keys once
 * tapped, and its Done (Enter) then logs in. While an accessibility service is on, its
 * controls take focus at once ([questionTakesKeys]): TalkBack's double tap is a click, not a
 * touch, and the field it focuses must accept that focus.
 */
@Composable
private fun QuestionDialog(
    q: SshQuestion, send: (SshAnswer) -> Unit, title: String, text: String, cancelText: String, confirmText: String, onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.(canFocus: () -> Boolean) -> Unit,
) {
    val keys = rememberUninvitedKeys()
    VeloDialog(title, onDismissRequest = { exitAnswer(q, QuestionExit.Cancel)?.let(send) }, confirmText = confirmText,
        onConfirm = onConfirm, modifier = keys.touch, text = text, cancelText = cancelText, confirmEnabled = confirmEnabled,
        closesOnBack = exitAnswer(q, QuestionExit.Back) != null, closesOnTapOutside = exitAnswer(q, QuestionExit.TapOutside) != null,
        keyFocus = keys.canFocus, content = { content(keys.canFocus) })
}

/**
 * The key rule of a question that comes up uninvited ([questionTakesKeys]), such as [QuestionDialog] or a Rex action's
 * question ([ScriptPromptPalette]): [touch] goes on its surface and notes the user's first touch, and [canFocus] says
 * whether its controls may take key focus now.
 */
internal class UninvitedKeys(val touch: Modifier, val canFocus: () -> Boolean)

@Composable
internal fun rememberUninvitedKeys(): UninvitedKeys {
    var touched by remember { mutableStateOf(false) }
    val accessibility = accessibilityServiceOn()
    // Seen before the controls see it (the initial pass), so a tap on the field focuses it.
    val touch = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touched = true
        }
    }
    return UninvitedKeys(touch) { questionTakesKeys(touched, accessibility.value) }
}

/** Whether an accessibility service (TalkBack, Switch Access, Voice Access…) is on, kept up to date. */
@Composable
private fun accessibilityServiceOn(): State<Boolean> {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val on = remember(manager) { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { on.value = it }
        manager?.addAccessibilityStateChangeListener(listener)
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    return on
}

/** A control of a question takes key focus only once the question was touched, or with an accessibility service on ([UninvitedKeys]). */
internal fun Modifier.keyFocusAfterTouch(canFocus: () -> Boolean): Modifier = focusProperties { this.canFocus = canFocus() }

/** "Check the host key": the key the host showed, the command to compare it on the host, and Trust and connect. Nothing is focused when it opens. */
@Composable
private fun HostKeyDialog(q: SshQuestion, send: (SshAnswer) -> Unit) {
    val text = hostKeyText(q)
    val context = LocalContext.current
    val s = VeloTheme.sizes
    QuestionDialog(q, send, text.title, text.intro, text.cancel, text.confirm, onConfirm = { send(sshAnswer(q, "", ok = true, useKey = false)) }) { canFocus ->
        CodeBlock(text.fingerprint)
        // The words sit where the dialog's own text does, inside the corner's curve.
        Text(text.compare, Modifier.padding(horizontal = s.menuPadding), style = VeloTheme.type.body, color = VeloTheme.surface.secondary)
        CodeBlock(text.command)
        VeloButton(text.copy, { copyPlainText(context, text.command) }, Modifier.keyFocusAfterTouch(canFocus))
    }
}

/**
 * A password ("Password", with what Velo keeps and "Use this phone's key from now on", on by
 * default) or a prompt's answer. The field takes the keys once tapped, and Done logs in.
 */
@Composable
private fun AnswerDialog(q: SshQuestion, send: (SshAnswer) -> Unit) {
    val text = answerText(q)
    val s = VeloTheme.sizes
    // Memory only: an answer is never saved with the screen's state. An activity made again has it, and so its choice (#1367).
    var answer by retain { mutableStateOf("") }
    var useKey by retain { mutableStateOf(true) }
    val usable = canLogIn(q, answer)
    fun logIn() {
        if (usable) send(sshAnswer(q, answer, ok = true, useKey = useKey))
    }
    QuestionDialog(q, send, text.title, text.sentence, text.cancel, text.confirm, onConfirm = ::logIn, confirmEnabled = usable) { canFocus ->
        VeloTextField(
            answer, { answer = it }, Modifier.fillMaxWidth().keyFocusAfterTouch(canFocus),
            placeholder = if (q.kind == "password" || q.kind == "proxy_password") "Password" else "Answer", error = text.refused,
            keyboardOptions = KeyboardOptions(keyboardType = if (text.masked) KeyboardType.Password else KeyboardType.Text,
                autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { logIn() }),
            visualTransformation = if (text.masked) PasswordVisualTransformation() else VisualTransformation.None,
        )
        text.note?.let { Text(it, Modifier.padding(horizontal = s.menuPadding), style = VeloTheme.type.caption, color = VeloTheme.surface.secondary) }
        text.keyOption?.let { Box(Modifier.keyFocusAfterTouch(canFocus)) { Toggle(it, useKey) { on -> useKey = on } } }
    }
}
