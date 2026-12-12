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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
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
import io.github.yhzion.velo.ui.theme.shownSetting
import kotlinx.coroutines.flow.collectLatest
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

/** Where a page's saying is read: the page sets [speech]; the line beside the page's scroll (SettingsScreen) reads it. */
internal class PageSaying {
    var speech by mutableStateOf<ScrollFocusSpeech?>(null)
}

/** Where the page's saying is held, so the line can be composed outside what the page scrolls (#220 review). */
internal val LocalPageSaying = compositionLocalOf { PageSaying() }

/**
 * Says where a key moved focus to when the page had to scroll the control in first (#220). Compose UI 1.13.0 sends no
 * TYPE_VIEW_FOCUSED for a node wholly outside the page's view when it takes focus — its change-event walk compares
 * each node with the copy it kept at its last check, which runs at most every [ComposeCheckMs] ms, and keeps no copy
 * of a node that was off the screen then — so TalkBack is sent nothing for that move. The page does not guess when
 * Compose's check ran or what it kept: it watches the events Compose really sends, through a View.AccessibilityDelegate
 * on the Compose view's parent — every Compose event reaches the parent by ViewParent.requestSendAccessibilityEvent, so
 * a delegate there sees each one before any service does (#220 review). A move's stop is said once a check and a frame
 * have passed with no TYPE_VIEW_FOCUSED since the focus landed: what Compose said itself is not said again, and a move
 * Compose stays silent on is said here, once, when the scroll has shown the stop. When a Compose update starts sending
 * the event — the canary [io.github.yhzion.velo.OffscreenFocusEventTest] fails with it — the watch sees it and the page
 * goes quiet by itself, and this class is to be removed with the fix.
 */
internal class ScrollFocusSpeech(private val uptimeMillis: () -> Long) {
    /** The words of the announcement out now, or null between announcements. */
    class Announced(val id: Long, val words: String)

    /** One key move to say: the stop's key, the words a screen reader would call it, and when its focus landed. */
    class Move(val key: String, val name: String, val at: Long)

    /** The announcement out now, or null between announcements; the line is composed only while it is not null. */
    var announced by mutableStateOf<Announced?>(null)
        private set
    private var nextId = 1L

    /** The move whose window is open, or null: the next move replaces it, its stop losing focus cancels it. */
    var move by mutableStateOf<Move?>(null)
        private set

    /** When Compose last sent a TYPE_VIEW_FOCUSED of its own, on [uptimeMillis]'s clock; 0 before its first. */
    private var composeSaidAt = 0L

    /** The parent whose delegate watches, with the delegate it set and the one that was there before, for [unwatch]. */
    private var watched: Triple<ViewGroup, View.AccessibilityDelegate, View.AccessibilityDelegate?>? = null

    /** Whether the watch is on: without it the page hears no event of Compose's, so it says nothing, as on main. */
    private var watching = false

    /**
     * Watches [view]'s accessibility events at dispatch time, as the tests' LiveSpeech.attach does: the delegate rides
     * on [view]'s parent and chains to the one that was there, so every watcher sees every event. Where the parent is
     * no ViewGroup the watch stays off and the page keeps main's silence rather than speak over Compose.
     */
    fun watch(view: View) {
        val parent = view.parent as? ViewGroup ?: return
        val previous = parent.accessibilityDelegate
        val own = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent): Boolean {
                if (child === view && event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
                    composeSaidAt = uptimeMillis()
                }
                return previous?.onRequestSendAccessibilityEvent(host, child, event)
                    ?: super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        parent.accessibilityDelegate = own
        watched = Triple(parent, own, previous)
        watching = true
    }

    /** Takes the watch off, restoring the delegate the parent had before, and only if it is still the watch's own. */
    fun unwatch() {
        watched?.let { (parent, own, previous) ->
            if (parent.accessibilityDelegate === own) parent.accessibilityDelegate = previous
        }
        watched = null
        watching = false
    }

    /** The focus stop [key]'s modifier: when the stop takes focus, its move opens the window of a page's saying. */
    @Composable
    fun stop(key: String, name: String): Modifier = remember(key, name) {
        Modifier.onFocusChanged { state ->
            if (state.isFocused) {
                move = Move(key, name, uptimeMillis())
            } else if (move?.key == key) {
                move = null
            }
        }
    }

    /**
     * Says [move]'s stop once a check and a frame have passed with no TYPE_VIEW_FOCUSED since the focus landed: a move
     * Compose stayed silent on is the page's to say. A second move within the window replaces this one, and a move
     * Compose spoke cancels the saying. Unwatched, the page says nothing, as on main.
     */
    suspend fun sayWhenComposeStaysQuiet() {
        if (!watching) return
        val m = move ?: return
        delay(ComposeCheckMs)
        withFrameNanos { }
        if (move != m || composeSaidAt >= m.at) return
        announced = Announced(nextId++, m.name)
        move = null
    }

    /** Empties the announcement [said] out, and only while it is the one out now; the page's line calls this. */
    fun clear(said: Announced) {
        if (announced === said) announced = null
    }
}

/**
 * Notifications (canvas SetNotifications block): whether program activity shows notifications and
 * plays sounds, at what volume; staying connected in the background and the battery it needs; and
 * for each kind of alert its notification and its sound. Turning notifications on where Android
 * holds them back offers to allow them, or opens Android's settings. A key move the page has to
 * scroll for is said by [ScrollFocusSpeech]'s line ([PageSayingLine]), which SettingsScreen hosts
 * beside the page's scroll (#220).
 */
@Composable
internal fun NotificationSettings(host: SettingsHost, uptimeMillis: () -> Long = SystemClock::uptimeMillis) {
    val settings = host.settings
    val context = LocalContext.current
    val system = host.notifications
    val space = VeloTheme.space
    val speech = remember(uptimeMillis) { ScrollFocusSpeech(uptimeMillis) }
    // The line reads the saying from outside the page's scroll, where Compose sends a node's coming to itself (#220).
    val saying = LocalPageSaying.current
    DisposableEffect(speech, saying) {
        saying.speech = speech
        onDispose { saying.speech = null }
    }
    // The watch rides on the Compose view's parent while the page is composed: it sees every event Compose sends.
    val view = LocalView.current
    DisposableEffect(speech, view) {
        speech.watch(view)
        onDispose { speech.unwatch() }
    }
    // A move's stop is said once a check and a frame have passed with no focus event from Compose. The watching is
    // collected here rather than read in the body, so a key move does not recompose the page (#220 review).
    LaunchedEffect(speech) {
        snapshotFlow { speech.move }.collectLatest { speech.sayWhenComposeStaysQuiet() }
    }
    var blocked by remember { mutableStateOf(emptyList<PaneAlertKind>()) }
    fun refresh() {
        system.createChannels()
        blocked = PaneAlertKind.entries.filter { system.access(it) != NotificationAccess.Allowed }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(Unit) { refresh(); onPauseOrDispose { } }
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
}

/**
 * The page's spoken line (#220): there only while an announcement is out, a new node per announcement
 * ([key], as the rail's moved note is), of the least size at the page's view's top-left corner, where it covers no
 * row and takes no touch. It is composed here, beside the page's scroll and not inside it: Compose sends a node's
 * coming as a change of its nearest semantics parent, and a parent inside the scroll is no live region, so a line
 * inside the scroll would come in unheard (probe, #220 review); a scroll of the page cannot re-place it here, so
 * no scroll says its old words again while they are still out.
 */
@Composable
internal fun PageSayingLine() {
    val speech = LocalPageSaying.current.speech ?: return
    val said = speech.announced ?: return
    LaunchedEffect(said) {
        delay(MOVED_NOTE_MS)
        speech.clear(said)
    }
    DisposableEffect(Unit) { onDispose { speech.clear(said) } }
    key(said.id) {
        Box(
            Modifier.size(1.dp).testTag("notifications-focus-speech")
                .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = said.words },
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
        Modifier.groupBleed().shownSetting("notifications-volume").testTag("notifications-volume-row").fillMaxWidth().groupInset().padding(end = space.s4, top = VeloTheme.medium(14.dp)),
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
            Modifier.groupBleed().shownSetting("alert-$id").testTag("alert-$id-title").fillMaxWidth().heightIn(min = VeloTheme.medium(48.dp))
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
 * the description, to hide the row's words under it ([saidBy]). A page opened at the row's setting
 * (`alert-<tag>` without `-row`, [shownSetting]) brings it into view and marks it.
 */
@Composable
private fun AlertRow(
    tag: String, checked: Boolean, onChange: (Boolean) -> Unit, description: String, speech: Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.(description: String) -> Unit,
) = Row(
    Modifier.groupBleed().shownSetting("alert-${tag.removeSuffix("-row")}").then(speech).testTag("alert-$tag").fillMaxWidth().heightIn(min = VeloTheme.medium(56.dp))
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
