package io.github.yhzion.velo.ui

import android.os.SystemClock
import androidx.compose.runtime.mutableIntStateOf
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.PaneNotificationGate
import io.github.yhzion.velo.core.Place
import io.github.yhzion.velo.core.PlaceBeing
import io.github.yhzion.velo.core.PlaceVisits
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.hostKey

/**
 * How long the app waits for a place gone to before it gives the navigation up ([PlaceVisits.giveUp]): steps are
 * offered again, and the history stays as it was. A session's view comes in that time on a slow link.
 */
internal const val PlaceWaitMillis = 3_000L

/**
 * How long a navigation given up that asked nothing of a remote is kept ([PlaceVisits.forget]): another remote's row,
 * which no request answers. After that a place that shows there is the remote's own, and writes nothing. One that
 * asked lands whenever its place shows.
 */
internal const val PlaceOwedMillis = 30_000L

/**
 * The controller's [visits] with what Compose reads of them. [changes] moves whenever the history or the intent on
 * its way does, so what depends on it is read again; [waits] when an intent is made, so that each is timed from
 * its own.
 */
internal class PlaceMemory {
    val changes = mutableIntStateOf(0)
    val waits = mutableIntStateOf(0)
    val visits = PlaceVisits(onChange = ::changed, now = SystemClock::elapsedRealtime)

    private fun changed() {
        changes.intValue++
        waits.intValue = visits.waitId
    }
}

/** Whether Previous place ([back]) and Next place ([forward]) can go now ([PlaceVisits.canStep]). */
internal data class PlaceWays(val back: Boolean, val forward: Boolean)

/**
 * The place the remote [remote] shows in its [state], or null while it shows none: the remote is connected and
 * shows a session, and the state names a tab it draws ([shownTabId]). A session whose tabs are known and empty is
 * shown as itself. While a session's tabs are not known, or its view has not arrived (it has tabs and draws none),
 * nothing is shown yet.
 */
internal fun shownPlace(remote: String, state: UiState): Place? {
    if (state.status != "connected") return null
    val session = state.session ?: return null
    val tab = shownTabId(state)?.takeIf { id -> state.windows.any { it.id == id } }
        ?: return if (state.sessions.firstOrNull { it.id == session }?.tabs?.isEmpty() == true) Place(remote, session) else null
    return Place(remote, session, tab)
}

/** The place the workspace shows now: that of the active remote, while it is saved ([shownPlace]). */
internal fun shownPlace(app: AppController): Place? {
    val remote = app.activeRemote ?: return null
    if (remote == app.removed) return null
    val conn = app.connectionOf(remote) ?: return null
    return shownPlace(hostKey(remote.url), conn.steady)
}

/**
 * Whether [place] is still there in the remote's [state] ([PlaceBeing]). A remote that is down does not know what
 * it has; one that is up lists its sessions, and each session its tabs or none (`tabs` null until they arrive).
 * The shown session's tabs are also read from what it draws while its own list is not known.
 */
internal fun placeInState(place: Place, state: UiState): PlaceBeing {
    if (state.status != "connected") return PlaceBeing.Unknown
    val session = state.sessions.firstOrNull { it.id == place.session } ?: return PlaceBeing.Gone
    val tab = place.tab ?: return PlaceBeing.There
    val tabs = session.tabs?.map { it.id } ?: if (place.session == state.session) state.windows.map { it.id }.takeIf { it.isNotEmpty() } else null
    return when {
        tabs == null -> PlaceBeing.Unknown
        tab in tabs -> PlaceBeing.There
        else -> PlaceBeing.Gone
    }
}

/**
 * Whether each place is still there, for the app's remotes as they are now: one that is [PlaceBeing.Gone] is a
 * remote removed from the phone, or one the remote that is up does not list.
 */
internal fun placeBeing(app: AppController): (Place) -> PlaceBeing {
    val states = HashMap<String, UiState>()
    for (remote in app.saved) app.ownConnection(remote)?.let { states[hostKey(remote.url)] = it.steady }
    return { place -> states[place.remote]?.let { placeInState(place, it) } ?: PlaceBeing.Gone }
}

/** What showing a place asks of the app, in this order ([placeSteps]). */
internal data class PlaceSteps(
    /** Leave the pane a notification opened: another place is to be shown. */
    val leavePane: Boolean,
    /** Make the place's remote the active one. */
    val activate: Boolean,
    /** Select the place's session: a place without a tab. */
    val selectSession: Boolean,
    /** Select the place's tab, which selects its session too, as the sidebar's tab row does. */
    val selectWindow: Boolean,
)

/**
 * What shows [place] of the remote whose state is [state] from here ([here]: the remote is the active one), as the
 * sidebar shows a remote's session and tab. Nothing is sent for what is shown already, unless [inFlight]: a
 * navigation of the person's may still move the screen ([PlaceVisits.inFlight]), so the place is asked for again, to
 * be the last one asked. A session that is shown without its view (it draws no tab, whether its tabs are not known
 * yet or are listed), and a tab it lists but does not draw, are selected again: the core then asks for that view.
 */
internal fun placeSteps(here: Boolean, state: UiState, place: Place, inFlight: Boolean = false): PlaceSteps {
    val shownTab = shownTabId(state)
    val tab = place.tab
    // The shown session has tabs, or none are known yet, and draws none: its view has not arrived.
    val viewMissing = state.windows.isEmpty() && state.sessions.firstOrNull { it.id == state.session }?.tabs?.isEmpty() != true
    return PlaceSteps(
        leavePane = !here || state.session != place.session || tab != null && shownTab != tab,
        activate = !here,
        selectSession = tab == null && (inFlight || state.session != place.session || viewMissing),
        selectWindow = tab != null && (inFlight || state.session != place.session || shownTab != tab || state.windows.none { it.id == tab }),
    )
}

/**
 * Shows [place] as the sidebar shows a remote's session and tab ([placeSteps]). Run inside [PlaceVisits.own]: the
 * history's own showing of a place is no navigation of the person's. [PlaceBeing.There] said so a moment ago, so
 * the place is not looked for again. [inFlight] is read before the step's own intent is ([PlaceVisits.inFlight]).
 * False, and nothing shown, when the phone no longer holds the place's remote or its connection: an action Rex
 * asked for ([RemoteActions]) answers its caller then.
 */
internal fun goToPlace(app: AppController, notification: PaneNotificationGate?, place: Place, inFlight: Boolean = false): Boolean {
    val remote = app.saved.firstOrNull { hostKey(it.url) == place.remote } ?: return false
    val conn = app.connectionOf(remote) ?: return false
    val steps = placeSteps(here = remote == app.activeRemote, conn.state, place, inFlight)
    if (steps.leavePane) notification?.leave?.invoke()
    if (steps.activate) app.activate(remote.url)
    // A place names where it goes, and a remote action or a step through history is no switch to a session.
    if (steps.selectSession) conn.selectSession(place.session, openWaiting = false)
    if (steps.selectWindow) conn.op("selectWindow", "session" to place.session, "window" to place.tab)
    return true
}
