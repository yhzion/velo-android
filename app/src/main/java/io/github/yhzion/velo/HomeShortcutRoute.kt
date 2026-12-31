package io.github.yhzion.velo

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
 * its saved remote becomes the active one, and its session or tab is shown as soon as the remote can show it, or a new
 * tab's shortcut (#671) opens its tab there, once. What to do at each state of the remote is the core's rule
 * ([ShortcutRules.open]); this sends what it says. The opening ends at once when the target shows ([leave]): from
 * there the workspace is as the sidebar would have left it.
 *
 * Until then its notice takes the workspace's place ([HomeShortcutNotice]). A remote that cannot be reached, or a
 * target that does not show in time, offers Try Again; a session or a tab that is gone offers the others of its remote
 * or session, and a choice is opened the same way. The shortcut itself is not changed.
 *
 * Where the opening is ([ShortcutProgress]) outlives a recreated activity: a choice the user made, the attempt, the
 * time it has waited and what a new tab's attempt asked for. An opening that ended is not kept ([leave] drops the
 * address), so it does not open again.
 */
@Composable
internal fun homeShortcutGate(
    app: AppController, address: String, rules: ShortcutRules, leave: () -> Unit,
    /** Try Again's dial: the app's, as the workspace's Reconnect ([AppController.reconnect]); a test records it. */
    reconnect: (HostConnection) -> Unit = app::reconnect,
    /** What the notice calls the target's owner: a shortcut's, or a `rex://tab` link's (#860, [rexTabGate]). */
    whose: String = "shortcut",
): PaneNotificationGate {
    val first = { ShortcutProgress.start(rules.parse(address), SystemClock.elapsedRealtime(), ShortcutProcess.id) }
    var progress by rememberSaveable(address, stateSaver = remember(address) { shortcutProgressSaver(first) }) {
        mutableStateOf(first())
    }
    val shown = progress.target
    val remote = shown?.let { t -> app.saved.firstOrNull { it.id == t.remote } }
    val conn = remote?.let(app::connectionOf)
    // The clock the rule reads: set when an attempt starts and again when it is due to be late.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(progress.attempt, progress.startedAt) {
        now = SystemClock.elapsedRealtime()
        val left = rules.lateMs - (now - progress.startedAt)
        if (left > 0) {
            delay(left)
            now = SystemClock.elapsedRealtime()
        }
    }
    // Read through a derived state: the step changes far less often than the remote's state does. The remote's state
    // without its titles ([HostConnection.steady]) holds every id the rule reads.
    val opening by remember(address) {
        derivedStateOf {
            val p = progress
            val t = p.target ?: return@derivedStateOf ShortcutOpening(ShortcutStep.RemoteGone)
            val c = app.saved.firstOrNull { it.id == t.remote }?.let(app::connectionOf)
            val failureDial = c?.takeIf { it.failure != null }?.failureDial
            rules.open(shortcutInput(t, app.saved, c?.steady, connected = c?.connected == true, failureDial = failureDial,
                progress = p, waitedMs = now - p.startedAt)) ?: ShortcutOpening(ShortcutStep.RemoteGone)
        }
    }
    // Once per target: the remote it names becomes the one the workspace draws.
    LaunchedEffect(shown, remote?.url) { remote?.let { app.activate(it.url) } }
    val step = opening.step
    LaunchedEffect(shown, progress.attempt, step) {
        val t = shown ?: return@LaunchedEffect
        val session = opening.session ?: t.session
        when (step) {
            // A tab's or a new tab's shortcut names where it goes: no waiting tab is opened on the way there.
            ShortcutStep.SelectSession -> session?.let { conn?.selectSession(it, openWaiting = t.tab == null && !t.newTab) }
            ShortcutStep.SelectTab -> conn?.op("selectWindow", "session" to session, "window" to t.tab)
            ShortcutStep.NewTab, ShortcutStep.NewSession -> {
                val c = conn ?: return@LaunchedEffect
                // Kept before it is sent: the rule then waits for its tab and asks no second one in this attempt.
                progress = progress.copy(asked = opening.asked)
                // The request New Tab sends (#671): the session it names is shown first, then the new tab.
                if (step == ShortcutStep.NewTab) c.op("newWindow", "session" to session) else c.op("newSession")
            }
            ShortcutStep.Ready -> leave()
            else -> Unit
        }
    }
    return PaneNotificationGate(opened = false, opening = step.opening, targetIsOpen = { false }, leave = leave) {
        // Named with their titles, as the sidebar names them.
        HomeShortcutNotice(shown, opening, remote, conn?.state, conn?.failure?.text, leave = leave, whose = whose,
            onRetry = {
                val dialing = conn?.takeIf { !it.connected }
                // The attempt's start is set before the dial is asked for: a refusal that comes at once is its answer.
                // A connected remote is not dialed, and its attempt counts on as the one before it ([nextAttempt]).
                progress = progress.nextAttempt(SystemClock.elapsedRealtime(), dialing?.dials)
                // As the workspace's Reconnect: an ssh login gets the keys the Keystore opens again first.
                dialing?.let(reconnect)
            },
            onChoose = { choice ->
                val t = shown ?: return@HomeShortcutNotice
                // A choice asks for no dial. A new tab's choice opens its new tab in the chosen session.
                progress = progress.nextAttempt(SystemClock.elapsedRealtime(), null, t.copy(session = choice.session, tab = choice.tab))
            })
    }
}

/**
 * Saves a [ShortcutProgress] as its JSON; a restored one goes on as [ShortcutProgress.restoredIn] says. Text it cannot
 * read (one an older build wrote) restores [first], the opening's start, and not a null the gate would fail on.
 */
internal fun shortcutProgressSaver(first: () -> ShortcutProgress) = Saver<ShortcutProgress, String>(
    save = { ShortcutProgress.encode(it) },
    restore = { text -> ShortcutProgress.decode(text)?.restoredIn(ShortcutProcess.id, SystemClock.elapsedRealtime()) ?: first() },
)

/**
 * The words the notice says for [opening] of [target], naming it by what [state] calls it. A new tab's (#671) says where
 * it opens: in its session once one is known (the shortcut's, or the one its rule names), else on its remote.
 */
internal fun shortcutNoticeText(target: ShortcutTarget?, opening: ShortcutOpening, remote: Remote?, state: UiState?, whose: String = "shortcut"): String {
    val remoteName = remote?.label?.ifEmpty { "Remote" } ?: "Remote"
    val session = target?.let { t -> (t.session ?: opening.session)?.let { id -> state?.sessions?.firstOrNull { it.id == id } } }
    val sessionName = session?.label?.ifEmpty { "Session" }
    val tabName = if (state == null || session == null) null else target.tab?.let { id -> session.tabs?.firstOrNull { it.id == id } }
        ?.let { tabName(state, session.id, it) }
    val newTab = if (target?.newTab == true) "new tab " + (sessionName?.let { "in $it" } ?: "on $remoteName") else null
    val name = newTab?.let { "a $it" } ?: tabName ?: sessionName ?: remoteName
    return when (opening.step) {
        ShortcutStep.Wait, ShortcutStep.SelectSession, ShortcutStep.SelectTab, ShortcutStep.NewTab, ShortcutStep.NewSession,
        ShortcutStep.Ready -> "Opening $name…"
        ShortcutStep.Offline -> "$remoteName is not reachable."
        ShortcutStep.Stalled -> "${newTab?.let { "The $it" } ?: name} did not open."
        ShortcutStep.RemoteGone -> "This $whose's remote is no longer on this phone."
        ShortcutStep.SessionGone ->
            if (opening.choices.isEmpty()) "This $whose's session is closed." else "This $whose's session is closed. Choose another session on $remoteName."
        ShortcutStep.TabGone ->
            // A session with no tab left offers itself, not another tab.
            if (opening.choices.all { it.tab == null }) "This $whose's tab is closed, and ${sessionName ?: "its session"} has no other tab. Open the session instead."
            else "This $whose's tab is closed. Choose another tab of ${sessionName ?: "its session"}."
    }
}

/** What a choice of a gone target is called: a tab by its sidebar name, a session by its label. */
internal fun shortcutChoiceLabel(choice: ShortcutChoice, state: UiState?): String {
    val session = state?.sessions?.firstOrNull { it.id == choice.session }
    val tab = choice.tab ?: return session?.label?.ifEmpty { null } ?: "Session"
    if (state == null || session == null) return "Tab"
    return session.tabs?.firstOrNull { it.id == tab }?.let { tabName(state, session.id, it) } ?: "Tab"
}

/**
 * The column a launch's notice is ([HomeShortcutNotice], [rexTabGate]): what it says centred, its buttons under it,
 * and a long list of choices scrolling. Spaced as the pane notification's notice is ([PaneNotificationNotice]).
 */
@Composable
internal fun LaunchNotice(tag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().testTag(tag).windowInsetsPadding(WindowInsets.screenSafeDrawing)
        .verticalScroll(rememberScrollState()).padding(VeloTheme.sizes.overlayPadding),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.overlayPadding, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

@Composable
private fun HomeShortcutNotice(
    target: ShortcutTarget?, opening: ShortcutOpening, remote: Remote?, state: UiState?, failure: String?,
    leave: () -> Unit, onRetry: () -> Unit, onChoose: (ShortcutChoice) -> Unit, whose: String,
) {
    BackHandler(onBack = leave)
    val step = opening.step
    val c = VeloTheme.surface
    LaunchNotice("shortcut-notice") {
        // A screen reader hears each change of step: the opening's words, then why it stopped.
        Text(shortcutNoticeText(target, opening, remote, state, whose), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
