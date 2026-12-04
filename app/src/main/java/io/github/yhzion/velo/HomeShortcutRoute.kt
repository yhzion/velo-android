package io.github.yhzion.velo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.ui.screenSafeDrawing
import io.github.yhzion.velo.ui.tabName
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.delay

/**
 * Opens a home-screen shortcut's target (#545) the way a pane notification opens its pane ([paneNotificationGate]):
 * its saved remote becomes the active one, and its session or tab is shown as soon as the remote can show it. What
 * to do at each state of the remote is the core's rule ([ShortcutRules.open]); this sends what it says. The opening
 * ends at once when the target shows ([leave]): from there the workspace is as the sidebar would have left it.
 *
 * Until then its notice takes the workspace's place ([HomeShortcutNotice]). A remote that cannot be reached, or a
 * target that does not show in time, offers Try Again; a session or a tab that is gone offers the others of its remote
 * or session, and a choice is opened the same way. The shortcut itself is not changed.
 */
@Composable
internal fun homeShortcutGate(app: AppController, address: String, rules: ShortcutRules, leave: () -> Unit): PaneNotificationGate {
    var target by remember(address) { mutableStateOf(rules.parse(address)) }
    // Each Try Again and each choice is an attempt: its time starts again and its step is sent again.
    var attempt by remember(address) { mutableIntStateOf(0) }
    var late by remember(address) { mutableStateOf(false) }
    val shown = target
    val remote = shown?.let { t -> app.saved.firstOrNull { it.id == t.remote } }
    val conn = remote?.let(app::connectionOf)
    // A failure kept from before a Try Again stays until the remote connects: only the one that answers the Try
    // Again counts, which renews the connection's notice ([HostConnection.errorReports]).
    val reportsBefore = remember(shown, attempt) { conn?.errorReports }
    // Read through a derived state: the step changes far less often than the remote's state does. The remote's state
    // without its titles ([HostConnection.steady]) holds every id the rule reads.
    val opening by remember(shown, late, attempt) {
        derivedStateOf {
            val t = shown ?: return@derivedStateOf ShortcutOpening(ShortcutStep.RemoteGone)
            val c = app.saved.firstOrNull { it.id == t.remote }?.let(app::connectionOf)
            val failed = c?.failure != null && (attempt == 0 || c.errorReports != reportsBefore)
            rules.open(shortcutInput(t, app.saved, c?.steady, connected = c?.connected == true, failed = failed, late = late))
                ?: ShortcutOpening(ShortcutStep.RemoteGone)
        }
    }
    LaunchedEffect(shown, attempt) {
        late = false
        delay(rules.lateMs)
        late = true
    }
    // Once per target: the remote it names becomes the one the workspace draws.
    LaunchedEffect(shown, remote?.url) { remote?.let { app.activate(it.url) } }
    val step = opening.step
    LaunchedEffect(shown, attempt, step) {
        val t = shown ?: return@LaunchedEffect
        when (step) {
            ShortcutStep.SelectSession -> conn?.selectSession(t.session)
            ShortcutStep.SelectTab -> conn?.op("selectWindow", "session" to t.session, "window" to t.tab)
            ShortcutStep.Ready -> leave()
            else -> Unit
        }
    }
    return PaneNotificationGate(opened = false, opening = step.opening, targetIsOpen = { false }, leave = leave) {
        // Named with their titles, as the sidebar names them.
        HomeShortcutNotice(shown, opening, remote, conn?.state, conn?.failure?.text, leave = leave,
            onRetry = {
                if (conn?.connected == false) conn.reconnect()
                attempt++
            },
            onChoose = { choice ->
                shown?.let { target = ShortcutTarget(it.remote, choice.session, choice.tab) }
                attempt++
            })
    }
}

/** The words the notice says for [opening] of [target], naming it by what [state] calls it. */
internal fun shortcutNoticeText(target: ShortcutTarget?, opening: ShortcutOpening, remote: Remote?, state: UiState?): String {
    val remoteName = remote?.label?.ifEmpty { "Remote" } ?: "Remote"
    val session = target?.let { t -> state?.sessions?.firstOrNull { it.id == t.session } }
    val sessionName = session?.label?.ifEmpty { "Session" }
    val tabName = if (state == null || session == null) null else target.tab?.let { id -> session.tabs?.firstOrNull { it.id == id } }
        ?.let { tabName(state, session.id, it) }
    val name = tabName ?: sessionName ?: remoteName
    return when (opening.step) {
        ShortcutStep.Wait, ShortcutStep.SelectSession, ShortcutStep.SelectTab, ShortcutStep.Ready -> "Opening $name…"
        ShortcutStep.Offline -> "$remoteName is not reachable."
        ShortcutStep.Stalled -> "$name did not open."
        ShortcutStep.RemoteGone -> "This shortcut's remote is no longer on this phone."
        ShortcutStep.SessionGone ->
            if (opening.choices.isEmpty()) "This shortcut's session is closed." else "This shortcut's session is closed. Choose another session on $remoteName."
        ShortcutStep.TabGone -> "This shortcut's tab is closed. Choose another tab of ${sessionName ?: "its session"}."
    }
}

/** What a choice of a gone target is called: a tab by its sidebar name, a session by its label. */
internal fun shortcutChoiceLabel(choice: ShortcutChoice, state: UiState?): String {
    val session = state?.sessions?.firstOrNull { it.id == choice.session }
    val tab = choice.tab ?: return session?.label?.ifEmpty { null } ?: "Session"
    if (state == null || session == null) return "Tab"
    return session.tabs?.firstOrNull { it.id == tab }?.let { tabName(state, session.id, it) } ?: "Tab"
}

@Composable
private fun HomeShortcutNotice(
    target: ShortcutTarget?, opening: ShortcutOpening, remote: Remote?, state: UiState?, failure: String?,
    leave: () -> Unit, onRetry: () -> Unit, onChoose: (ShortcutChoice) -> Unit,
) {
    BackHandler(onBack = leave)
    val step = opening.step
    val c = VeloTheme.surface
    // Spaced as the pane notification's notice is ([PaneNotificationNotice]); a long list of choices scrolls.
    Column(Modifier.fillMaxSize().testTag("shortcut-notice").windowInsetsPadding(WindowInsets.screenSafeDrawing)
        .verticalScroll(rememberScrollState()).padding(VeloTheme.sizes.overlayPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.overlayPadding, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        // A screen reader hears each change of step: the opening's words, then why it stopped.
        Text(shortcutNoticeText(target, opening, remote, state), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = c.text, textAlign = TextAlign.Center)
        if (step == ShortcutStep.Offline && failure != null) Text(failure, color = c.secondary, style = VeloTheme.type.caption, textAlign = TextAlign.Center)
        if (step == ShortcutStep.Offline || step == ShortcutStep.Stalled) VeloButton("Try Again", onRetry, kind = ButtonKind.Primary, tag = "shortcut-retry")
        opening.choices.forEachIndexed { i, choice ->
            VeloButton(shortcutChoiceLabel(choice, state), { onChoose(choice) }, tag = "shortcut-choice-$i")
        }
        // Beside choices it is the quiet one; alone it is the notification notice's button.
        VeloButton(if (step.opening) "Cancel" else "Return to workspace", leave,
            kind = if (opening.choices.isEmpty()) ButtonKind.Secondary else ButtonKind.Text, tag = "shortcut-leave")
    }
}
