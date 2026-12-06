package io.github.yhzion.velo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.DisconnectedRemoteNotice

/** The saved remote a launch names by [remoteId], as a shortcut's rules or the alerts' routes gave it; null for none. */
internal fun launchRemote(saved: List<Remote>, remoteId: String?): Remote? = saved.firstOrNull { it.id == remoteId }

/**
 * What a reply from a pane notification says when the remote it is for has no connection to write through
 * ([AppController.savedConnection] null): the remote is saved but the user disconnected it (#630), so nothing is
 * written until they connect it again; or it is no longer on this phone.
 */
internal fun replyWithoutConnection(saved: List<Remote>, remote: String): String =
    if (saved.any { it.id == remote }) "Not sent: the remote is disconnected. Open Velo to connect it."
    else "Not sent: the remote is no longer saved on this phone."

/**
 * A home-screen shortcut's [address] or a pane notification's [token] that names a saved remote the user disconnected
 * (#630): a gate whose notice takes the workspace's place and offers Connect, as [homeShortcutGate] and
 * [paneNotificationGate] show theirs. Nothing is sent to the remote: it has no connection, and neither of those
 * gates is built for it. Connect opens it again ([AppController.connectRemote]); the launch goes on to that gate
 * then, which shows the shortcut's or the notification's target as before. Not now ends the launch ([leave]).
 *
 * Null for a target whose remote is not one the user disconnected: the caller opens it as before.
 */
@Composable
internal fun disconnectedLaunchGate(
    app: AppController, token: String, shortcut: Boolean, rules: ShortcutRules, leave: () -> Unit,
): PaneNotificationGate? {
    // The id the launch names is read once; the remote is looked up as the saved list stands now, so that the remote
    // being connected again recomposes the launch into its own gate.
    val remoteId = remember(token, shortcut) {
        // A shortcut's address names its remote's id; a notification's token is looked up in the alerts' routes.
        if (shortcut) rules.parse(token)?.remote else app.paneAlerts.byToken(token)?.remote
    }
    val remote = launchRemote(app.saved, remoteId)?.takeIf { it.disconnected } ?: return null
    return PaneNotificationGate(opened = false, opening = false, targetIsOpen = { false }, leave = leave) {
        DisconnectedRemoteNotice(remote, connect = { app.connectRemote(remote.id, makeActive = true) }, leave = leave)
    }
}
