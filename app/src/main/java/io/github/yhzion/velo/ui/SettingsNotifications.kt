package io.github.yhzion.velo.ui

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.yhzion.velo.ActivitySound
import io.github.yhzion.velo.NotificationAccess
import io.github.yhzion.velo.PaneAlertKind
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.MenuButton
import io.github.yhzion.velo.ui.theme.SelectMenu
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloSlider
import io.github.yhzion.velo.ui.theme.VeloSwitch
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.saidBy
import io.github.yhzion.velo.ui.theme.saidElsewhere
import io.github.yhzion.velo.ui.theme.textAt
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** A kind of alert in test tags, as the boards name it: its label in lower case with dashes ("needs-response" drops "your"). */
internal fun alertTagId(kind: PaneAlertKind): String = when (kind) {
    PaneAlertKind.Blocked -> "needs-response"
    PaneAlertKind.Done -> "work-completed"
    PaneAlertKind.Error -> "work-failed"
    PaneAlertKind.Working -> "work-started"
    PaneAlertKind.Terminal -> "terminal"
}

/** The activity sound volume as the page says it: 0 % to 200 %, 100 % the sound as recorded. */
fun volumeValue(volume: Float): String = "${(volume * 100).roundToInt()}%"

/** How much may pass between Compose's change-event checks, whose kept copy of a stop decides its move's own event (#220). */
private const val ComposeCheckMs = 100L

/**
 * Says where a key moved focus to when the page had to scroll the control in first (#220). Compose keeps the nodes it
 * compares for change events from those on the screen at its last check, which runs at most every [ComposeCheckMs] ms:
 * a node wholly outside the page's view then has no copy when it takes focus, so its focus is never compared and
 * TalkBack is sent no TYPE_VIEW_FOCUSED for the move that scrolls it in. So the page judges a move by what the page
 * showed of the stop one check back, not by what it shows now: each placement of a stop keeps whether the page showed
 * it and when, and the judgment reads those placements backwards to the check's time — a stop in view then is
 * Compose's to say, so nothing is said twice; a stop off then, or never placed in view, is said once the scroll shows
 * it (#220 review). The saying is the page's line's words, which empty again after a while, so the page keeps no
 * speaking stop between moves.
 */
private class ScrollFocusSpeech(private val page: PageScroll?, private val uptimeMillis: () -> Long) {
    /** The words of the announcement out now, or null between announcements. */
    class Announced(val id: Long, val words: String)

    /** One placement of a stop: whether the page showed it, at [at]. */
    private class Seen(val at: Long, val shown: Boolean)

    /** The placements of each stop, oldest first, those older than a few checks dropped as they pile up. */
    private val placed = mutableMapOf<String, MutableList<Seen>>()
    /** The words a screen reader calls each stop, for the announcement of a stop the scroll shows. */
    private val names = mutableMapOf<String, String>()
    /** The stop that took focus off the page's view one check ago, to be said once the scroll shows it. */
    var pending by mutableStateOf<String?>(null)
        private set
    /** The announcement out now, or null between announcements; the page's line empties it after a while. */
    var announced by mutableStateOf<Announced?>(null)
        private set
    private var nextId = 1L

    /** The page's view in the root, or null while it has not been placed. */
    private fun view(): Rect? = page?.view?.boundsInRoot()

    private fun shows(row: Rect?, inView: Rect): Boolean = row != null && row.bottom > inView.top && row.top < inView.bottom

    /**
     * Whether Compose sends the move's own event: the check whose kept copy decides it ran at most [ComposeCheckMs] ms
     * ago, so the question is what the page showed of the stop then, its placements read backwards to that time. A
     * stop with no placement that old was either off the page's view then — the page places what it clips out with no
     * bounds at all, and Compose keeps no copy of it — or is a stop of a page composed within the check, which Compose's
     * check kept as it lies now.
     */
    private fun composeSays(key: String): Boolean {
        val placements = placed[key] ?: return false
        val before = uptimeMillis() - ComposeCheckMs
        for (seen in placements.asReversed()) {
            if (seen.at <= before) return seen.shown
        }
        return placements.last().shown
    }

    /** The focus stop [key]'s modifier: a screen reader would call that stop [name]. */
    fun stop(key: String, name: String): Modifier {
        names[key] = name
        return Modifier.onGloballyPositioned { coords ->
            // What the page shows of the stop now: one the page clips out is placed with no bounds at all. The
            // one-check-back judgment reads these placements backwards, and a stop placed in view with [pending] on
            // it is the stop the scroll has just shown: said.
            val bounds = coords.boundsInRoot()
            val inView = view()
            val shown = coords.isAttached && !bounds.isEmpty && inView != null && shows(bounds, inView)
            placed.getOrPut(key) { mutableListOf() }.apply {
                val at = uptimeMillis()
                add(Seen(at, shown))
                removeAll { it.at < at - 6 * ComposeCheckMs }
            }
            if (shown && pending == key) say(names.getValue(key))
        }.onFocusChanged { state ->
            if (!state.isFocused) {
                if (pending == key) pending = null
            } else {
                pending = if (composeSays(key)) null else key
            }
        }
    }

    private fun say(name: String) {
        pending = null
        announced = Announced(nextId++, name)
    }

    /**
     * Says [pending] once a check's time has passed with no scroll to show it first: a stop already in view when its
     * move lands is the page's to say, and no placement of it will come to say it.
     */
    suspend fun sayPendedAfterACheck() {
        val key = pending ?: return
        delay(ComposeCheckMs)
        val placements = placed[key] ?: return
        if (pending == key && placements.last().shown) say(names.getValue(key))
    }

    /** Empties the announcement out; the page's line calls this once its while is over. */
    fun clear() {
        announced = null
    }
}

/**
 * Notifications (canvas SetNotifications block): whether program activity shows notifications and
 * plays sounds, at what volume; staying connected in the background and the battery it needs; and
 * for each kind of alert its notification and its sound. Turning notifications on where Android
 * holds them back offers to allow them, or opens Android's settings. A key move the page has to
 * scroll for is said by [ScrollFocusSpeech]'s line (#220).
 */
@Composable
internal fun NotificationSettings(host: SettingsHost, uptimeMillis: () -> Long = SystemClock::uptimeMillis) {
    val settings = host.settings
    val context = LocalContext.current
    val system = host.notifications
    val space = VeloTheme.space
    val page = LocalPageScroll.current
    val speech = remember(page) { ScrollFocusSpeech(page, uptimeMillis) }
    // A stop already in view when its move lands is said once a check has passed, with no scroll to show it first.
    LaunchedEffect(speech.pending) { speech.sayPendedAfterACheck() }
    // The announcement empties after its while, so the page keeps no speaking stop between moves.
    val announced = speech.announced
    LaunchedEffect(announced) {
        if (announced != null) {
            delay(MOVED_NOTE_MS)
            speech.clear()
        }
    }
    var blocked by remember { mutableStateOf(emptyList<PaneAlertKind>()) }
    fun refresh() {
        system.createChannels()
        blocked = PaneAlertKind.entries.filter { system.access(it) != NotificationAccess.Allowed }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(Unit) { refresh(); onPauseOrDispose { } }
    Box(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().testTag("notifications-content").padding(bottom = space.s24)) {
            GroupHeader("Program activity", Modifier.testTag("notifications-activity-header"), first = true)
            GroupCard(Modifier.testTag("notifications-activity-group")) {
                SwitchRow("Show background notifications", settings.activityNotices, settings::saveActivityNotices, tag = "notifications-background",
                    modifier = speech.stop("notifications-background", "Show background notifications"))
                if (settings.activityNotices && blocked.isNotEmpty()) {
                    val kind = blocked.first()
                    Column(Modifier.padding(end = space.s4, bottom = space.s12), verticalArrangement = Arrangement.spacedBy(space.s8)) {
                        if (Build.VERSION.SDK_INT >= 33 && system.access(kind) == NotificationAccess.RequestPermission) {
                            VeloButton("Allow notifications", { permission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                                Modifier.fillMaxWidth().then(speech.stop("notifications-allow", "Allow notifications")), row = true, tag = "notifications-allow")
                        }
                        VeloButton("Open Android settings", { context.startActivity(system.settingsIntent(kind)) },
                            Modifier.fillMaxWidth().then(speech.stop("notifications-android-settings", "Open Android settings")), row = true,
                            tag = "notifications-android-settings")
                    }
                }
                GroupDivider()
                SwitchRow("Play activity sounds", settings.activitySounds, settings::saveActivitySounds, tag = "notifications-sounds",
                    modifier = speech.stop("notifications-sounds", "Play activity sounds"))
                if (settings.activitySounds) {
                    GroupDivider()
                    VolumeSetting(settings.activityVolume, settings::saveActivityVolume, speech.stop("notifications-volume", VolumeName))
                }
            }
            GroupHeader("Background", Modifier.testTag("notifications-connection-header"))
            GroupCard(Modifier.testTag("notifications-connection-group")) {
                BackgroundSettings(host,
                    speech.stop("notifications-stay-connected", "Stay connected in the background"),
                    speech.stop("notifications-battery-row", "Allow background running"))
            }
            GroupHeader("Alerts", Modifier.testTag("notifications-alerts-header"))
            Column(Modifier.fillMaxWidth().testTag("notifications-alerts"), verticalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp))) {
                for (kind in PaneAlertKind.entries) AlertSettings(host, kind, speech)
            }
        }
        // Pinned to the page's view by the page's scroll, so its change is not dropped as off the screen. Of the least
        // size, so it covers no row and takes no touch, and empty between announcements, so it is no stop of its own
        // then; its words empty again after their while.
        Text(
            announced?.words ?: "",
            Modifier.align(Alignment.TopStart).offset { IntOffset(0, page?.state?.value ?: 0) }.width(1.dp)
                .testTag("notifications-focus-speech").alpha(0f)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = VeloTheme.type.caption,
            maxLines = 1,
        )
    }
}

/**
 * The activity sounds' volume: its value beside its name, and a slider as wide as the row's words under them.
 * The slider says the name and the value, so a screen reader stops on it alone and hears them once (#200).
 */
@Composable
private fun VolumeSetting(volume: Float, onChange: (Float) -> Unit, speech: Modifier) {
    val space = VeloTheme.space
    val value = volumeValue(volume)
    Row(
        Modifier.groupBleed().testTag("notifications-volume-row").fillMaxWidth().groupInset().padding(end = space.s4, top = VeloTheme.medium(14.dp)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val label = "Sound volume"
        Text(label, Modifier.testTag("notifications-volume-label").saidElsewhere(label), style = VeloTheme.type.body, color = VeloTheme.surface.text)
        Text(value, Modifier.testTag("notifications-volume-value").saidElsewhere(value), style = VeloTheme.type.value, color = VeloTheme.surface.secondary)
    }
    VeloSlider(
        volume, onChange,
        Modifier.fillMaxWidth().then(speech).padding(end = space.s4, bottom = space.s4).testTag("notifications-volume-slider").semantics {
            contentDescription = VolumeName
            stateDescription = value
        },
        valueRange = 0f..2f,
    )
}

/** What the volume slider is called: the label's "Sound volume", of the activity sounds. */
private const val VolumeName = "Activity sound volume"

/**
 * One kind of alert: its name with its colour, whether it posts a notification in the background,
 * and whether it plays a sound, which one (a menu; a pick plays it).
 */
@Composable
private fun AlertSettings(host: SettingsHost, kind: PaneAlertKind, speech: ScrollFocusSpeech) {
    val settings = host.settings
    val c = VeloTheme.surface
    val id = alertTagId(kind)
    val words = textAt(15f)
    val ink = VeloTheme.colors.textOnRaised
    GroupCard(Modifier.testTag("alert-$id")) {
        Row(
            // The heading's node takes the row's bounds: set before the row's inset.
            Modifier.groupBleed().testTag("alert-$id-title").fillMaxWidth().heightIn(min = VeloTheme.medium(48.dp))
                .semantics(mergeDescendants = true) { heading() }.groupInset(),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp)),
        ) {
            Box(Modifier.size(VeloTheme.space.s8).clip(Capsule).background(alertColour(kind)))
            Text(kind.label, style = VeloTheme.type.body, fontWeight = FontWeight.Medium, color = c.text)
        }
        GroupDivider()
        val noticeLabel = if (kind == PaneAlertKind.Terminal) "Notification" else "Background notification"
        val noticeDescription = if (kind == PaneAlertKind.Terminal) kind.label else "$noticeLabel, ${kind.label}"
        AlertRow("$id-notification-row", settings.posts(kind), { settings.savePosts(kind, it) }, noticeDescription,
            speech.stop("alert-$id-notification", noticeDescription)) { description ->
            Text(noticeLabel, Modifier.weight(1f).saidBy(description), style = words, color = ink)
            VeloSwitch(settings.posts(kind), Modifier.testTag("alert-$id-notification-switch"))
        }
        GroupDivider()
        val soundDescription = "Activity sound, ${kind.label}"
        AlertRow("$id-sound-row", settings.plays(kind), { settings.savePlays(kind, it) }, soundDescription,
            speech.stop("alert-$id-sound", soundDescription)) { description ->
            Text("Activity sound", Modifier.weight(1f).saidBy(description), style = words, color = ink)
            if (settings.plays(kind)) {
                var choosing by remember { mutableStateOf(false) }
                val sound = settings.soundFor(kind)
                Box {
                    MenuButton(sound.name, { choosing = true }, Modifier.then(speech.stop("alert-$id-menu", "Sound: ${sound.name}")),
                        contentDescription = "Sound: ${sound.name}", tag = "alert-$id-sound-menu", small = true)
                    SelectMenu(choosing, { choosing = false }, ActivitySound.entries, sound, { it.name }, onPick = {
                        settings.saveSound(kind, it)
                        if (settings.activitySounds) host.notifications.play(kind, it, settings.activityVolume)
                    })
                }
            }
            VeloSwitch(settings.plays(kind), Modifier.testTag("alert-$id-sound-switch"))
        }
    }
}

/**
 * A row of an alert, 56 high, its words and controls 10 apart: a tap anywhere but on a menu in it
 * turns its switch; a screen reader says [description], which names the kind. [content] is given
 * the description, to hide the row's words under it ([saidBy]).
 */
@Composable
private fun AlertRow(
    tag: String, checked: Boolean, onChange: (Boolean) -> Unit, description: String, speech: Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.(description: String) -> Unit,
) = Row(
    Modifier.groupBleed().then(speech).testTag("alert-$tag").fillMaxWidth().heightIn(min = VeloTheme.medium(56.dp))
        .toggleable(checked, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = description }
        .groupInset().padding(vertical = VeloTheme.space.s4).padding(end = VeloTheme.space.s4),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(10.dp)),
) { content(description) }

/** The colour that marks a kind of alert, as Rex for Mac's badges do. */
@Composable
private fun alertColour(kind: PaneAlertKind): Color {
    val c = VeloTheme.surface
    return when (kind) {
        PaneAlertKind.Blocked -> c.warning
        PaneAlertKind.Done -> c.ok
        PaneAlertKind.Error -> c.danger
        PaneAlertKind.Working, PaneAlertKind.Terminal -> c.accent
    }
}
