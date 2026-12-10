package io.github.yhzion.velo

import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * Where the tab of a `rex://tab/<window id>` link is (#860): [window] is the id as the link spells it. The tab is found
 * on the first of the [saved] remotes whose connection is up and lists it among a session's tabs, in the session that
 * lists it. Only what Velo is connected to is looked at: a link holds no server address, so nothing is asked of a
 * remote Velo is not connected to, and a tab on one is not found.
 */
internal fun rexTabPlace(window: String, saved: List<Remote>, connectionOf: (Remote) -> HostConnection?): ShortcutTarget? {
    val id = if (window.startsWith("window:")) window else "window:$window"
    for (remote in saved) {
        // A remote the user disconnected is not opened for a link (#630).
        if (remote.disconnected) continue
        val conn = connectionOf(remote) ?: continue
        if (!conn.connected) continue
        val session = conn.steady.sessions.firstOrNull { s -> s.tabs?.any { it.id == id } == true } ?: continue
        return ShortcutTarget(remote.id, session.id, id)
    }
    return null
}

/** What the notice of a tab's link says when no remote Velo is connected to lists the tab. */
internal const val REX_TAB_NOT_FOUND = "No remote Velo is connected to has this tab."

/**
 * Opens the tab a `rex://tab/<window id>` link names (#860) the way a home-screen shortcut opens its tab
 * ([homeShortcutGate]). Once a remote Velo is connected to lists the window ([rexTabPlace]), the tab is that gate's
 * target, by the remote's, the session's and the tab's ids, and the rest is the shortcut's opening. Until then the
 * notice takes the workspace's place and waits, as an opening does: a link that arrives as Velo starts waits for its
 * remotes to connect. When none lists the tab by [ShortcutRules.lateMs] nothing is opened, and the notice says so.
 * From a link nothing else is done: no remote is connected, nothing is typed and nothing is run.
 */
@Composable
internal fun rexTabGate(
    app: AppController, window: String, rules: ShortcutRules, leave: () -> Unit,
    /** Try Again's dial: the app's, as a shortcut's opening ([homeShortcutGate]); a test records it. */
    reconnect: (HostConnection) -> Unit = app::reconnect,
): PaneNotificationGate {
    // The shortcut's address once a connected remote lists the window. It stays for the rest of the opening, also when
    // that remote drops: from there the shortcut's own rule says what to do.
    val address by produceState<String?>(null, window) {
        snapshotFlow { rexTabPlace(window, app.saved, app::connectionOf) }.filterNotNull().first()?.let { target ->
            value = rules.address(target)
        }
    }
    val found = address
    return if (found != null) homeShortcutGate(app, found, rules, leave, reconnect, whose = "link") else {
        var late by remember(window) { mutableStateOf(false) }
        LaunchedEffect(window) { delay(rules.lateMs); late = true }
        PaneNotificationGate(opened = false, opening = !late, targetIsOpen = { false }, leave = leave) {
            BackHandler(onBack = leave)
            LaunchNotice("rex-tab-notice") {
                // A screen reader hears the wait end.
                Text(if (late) REX_TAB_NOT_FOUND else "Opening the tab…", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = VeloTheme.surface.text, textAlign = TextAlign.Center)
                VeloButton(if (late) "Return to workspace" else "Cancel", leave, kind = ButtonKind.Secondary, tag = "rex-tab-leave")
            }
        }
    }
}
