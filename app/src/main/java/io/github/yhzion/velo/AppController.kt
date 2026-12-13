package io.github.yhzion.velo

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings.Global
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.UriHandler
import io.github.yhzion.velo.core.DefaultNetwork
import io.github.yhzion.velo.core.SessionInfo
import io.github.yhzion.velo.core.ConnectionEnds
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.remoteWithUrl
import io.github.yhzion.velo.core.hostKey
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.checkJump
import io.github.yhzion.velo.core.sshHostPort
import io.github.yhzion.velo.ui.CapsuleCorner
import io.github.yhzion.velo.ui.BoldBright
import io.github.yhzion.velo.ui.FUNCTION_KEY_CODES
import io.github.yhzion.velo.ui.JoystickDelay
import io.github.yhzion.velo.ui.JoystickInterval
import io.github.yhzion.velo.ui.JoystickTiming
import io.github.yhzion.velo.ui.KeyFeelPreset
import io.github.yhzion.velo.ui.CursorStyle
import io.github.yhzion.velo.ui.PaneHighlight
import io.github.yhzion.velo.ui.SshKept
import io.github.yhzion.velo.ui.TailnetLogin
import io.github.yhzion.velo.ui.displayName
import io.github.yhzion.velo.ui.forgetTrustedHostKey
import io.github.yhzion.velo.ui.readEndpointsFile
import io.github.yhzion.velo.ui.readSshKept
import io.github.yhzion.velo.ui.rememberedFor
import io.github.yhzion.velo.ui.displayName
import io.github.yhzion.velo.ui.hexOf
import io.github.yhzion.velo.ui.readKeyOrder
import io.github.yhzion.velo.ui.OverviewLayout
import io.github.yhzion.velo.ui.LastTabClose
import io.github.yhzion.velo.ui.UndoCloseLasts
import io.github.yhzion.velo.ui.NativeRailRules
import io.github.yhzion.velo.ui.NativeRailTapJudge
import io.github.yhzion.velo.ui.NativeRailShake
import io.github.yhzion.velo.ui.RailShakeSource
import io.github.yhzion.velo.ui.RailPosition
import io.github.yhzion.velo.ui.RailRules
import io.github.yhzion.velo.ui.RailTapJudge
import io.github.yhzion.velo.ui.RailSwitchAction
import io.github.yhzion.velo.ui.PlaceMemory
import io.github.yhzion.velo.ui.Folds
import io.github.yhzion.velo.ui.SidebarFolds
import io.github.yhzion.velo.ui.theme.UiSize
import kotlinx.serialization.json.Json
import io.github.yhzion.velo.ui.TapKey
import io.github.yhzion.velo.updates.UpdateSettings
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.abs

/** Client-local appearance and keyboard settings, global to every host, persisted in private SharedPreferences. */
class Settings internal constructor(
    private val prefs: SharedPreferences,
    internal val tailnetControl: TailnetControlSettings,
    findFont: (String?) -> TerminalFont?,
) {
    constructor(prefs: SharedPreferences, findFont: (String?) -> TerminalFont? = { TerminalFont.bundledFor(it) }) :
        this(prefs, TailnetControlSettings(prefs), findFont)

    var keepScreenOn by mutableStateOf(prefs.getBoolean("keepScreenOn", false))
        private set
    var fontSize by mutableStateOf(prefs.getFloat("fontSize", 13f))
        private set
    /**
     * The Line height factor (Appearance › Terminal, #907): the person's multiplier on the font's own line height,
     * one device-wide value like [fontSize]. 1 until they move the slider.
     */
    var lineHeightScale by mutableStateOf(prefs.getFloat("lineHeightScale", 1f))
        private set
    var font by mutableStateOf(findFont(prefs.getString("font", null)) ?: TerminalFont.JETBRAINS)
        private set
    /** Improve text contrast (Appearance → Terminal): text too close to its background in contrast is drawn in a color that reads. On, as in Rex (#653). */
    var textContrast by mutableStateOf(prefs.getBoolean("textContrast", true))
        private set
    var styleFaces by mutableStateOf(buildMap<FontSlot, TerminalFace> {
        for (slot in FontSlot.entries) {
            val id = try { prefs.getString(slot.preference, null) } catch (_: ClassCastException) { null }
            id?.let { restoreFace(it, findFont) }?.let { put(slot, it) }
        }
    })
        private set
    var paneStyle by mutableStateOf(prefs.getString("paneStyle", "comfortable")!!)
        private set
    /** The cursor shape a program that asks for none gets (Appearance › Terminal › Cursor style). */
    var cursorStyle by mutableStateOf(CursorStyle.parse(prefs.getString("cursorStyle", null)))
        private set
    /** Keeps [cursorStyle] when a program asks for another shape (Appearance › Terminal › Force style). */
    var forceCursorStyle by mutableStateOf(prefs.getBoolean("forceCursorStyle", false))
        private set
    /** Which themes draw bold text in their bright colors (Appearance › Terminal, #908); off, as every version before it. */
    var boldBright by mutableStateOf(BoldBright.parse(prefs.getString("boldBright", null)))
        private set
    /**
     * The cursor's thickness as a fraction of its cell (Appearance › Terminal › Thickness, #906): 0 until the person
     * moves the slider, which is the thin bar the cursor always had.
     */
    var cursorThickness by mutableStateOf(prefs.getFloat("cursorThickness", 0f))
        private set
    /** Rounded corners on the cursor's block, bar and underline (Appearance › Terminal, #906). */
    var cursorRounded by mutableStateOf(prefs.getBoolean("cursorRounded", false))
        private set
    /** Whether a cursor that moves between cells glides there (Appearance › Terminal › Smooth movement, #906); off for Reduce Motion. */
    var cursorSmooth by mutableStateOf(prefs.getBoolean("cursorSmooth", true))
        private set
    /** How large the app's own controls and text are; the terminal's text has [fontSize]. */
    var uiSize by mutableStateOf(UiSize.parse(prefs.getString("uiSize", null)))
        private set
    /** How the tab overview lays its cards out (Appearance → Interface → Overview); phone only, not sent with `app.setting`. */
    var overviewLayout by mutableStateOf(OverviewLayout.parse(prefs.getString("overviewLayout", null)))
        private set
    /** What closing a session's last tab does (Workspace → Tabs & splits → Session on last tab closed); phone only, not sent with `app.setting`. */
    var lastTabClose by mutableStateOf(LastTabClose.parse(prefs.getString("lastTabClose", null)))
        private set
    /**
     * How long a close is held for Undo Close (Appearance → Interface → Undo Close lasts, #793): a minute until the
     * person picks another of [UndoCloseLasts], Off asks the core for no hold. Each core hears it
     * (`setting{undoCloseSecs}`) and keeps each close for the time it was sent with.
     */
    var undoCloseLasts by mutableStateOf(UndoCloseLasts.parse(prefs.getString("undoCloseLasts", null)))
        private set
    /**
     * Balance a tab's splits after a split or a close made on this phone (Appearance → Interface, #666). Off until the
     * person turns it on; each core hears it (`setting{autoBalanceSplits}`) and does the balancing.
     */
    var autoBalanceSplits by mutableStateOf(prefs.getBoolean("autoBalanceSplits", false))
        private set
    /** Where the workspace rail sits (Appearance → Interface → Rail position); phone only, not sent with `app.setting`. */
    var railPosition by mutableStateOf(RailPosition.parse(prefs.getString("railPosition", null)))
        private set
    /** What moves the rail in [RailPosition.Dynamic]; kept while a fixed position is chosen, for the next return to Dynamic. */
    var railSwitchAction by mutableStateOf(RailSwitchAction.parse(prefs.getString("railSwitchAction", null)))
        private set
    /** The side the rail was last moved to in [RailPosition.Dynamic], kept across restarts and fixed positions. */
    var railOnLeft by mutableStateOf(prefs.getBoolean("railOnLeft", false))
        private set
    /** The edge of the pane that takes the keys (Appearance → Active pane), with the custom colour kept. */
    var paneHighlight by mutableStateOf(PaneHighlight.read(prefs.getString("paneHighlight", null), prefs.getString("paneHighlightCustom", null)))
        private set
    /** The corner the user chose for minimized-pane capsules; null until they choose, so a changed default reaches them. */
    var capsuleCorner by mutableStateOf(CapsuleCorner.parse(prefs.getString("capsuleCorner", null)))
        private set
    /**
     * The Keyboard settings' switch for the key bar on a surface of its own (#809); null until the person
     * chooses, so the phone's own default stands under it — on for the LG Velvet, off on every other device.
     */
    var keyBarSurface by mutableStateOf(prefs.getString("keyBarSurface", null)?.let { it == "on" })
        private set
    init { forgetDialKeys(prefs) }
    internal var macros by mutableStateOf(readMacros(prefs))
        private set
    var keyBar by mutableStateOf(prefs.getString("keyBar", null)?.let {
        readKeyOrder(it, prefs.getBoolean("keyBarOrdered", false))
    } ?: DEFAULT_KEY_BAR.split(','))
        private set
    /**
     * The key bar's two-row grid as saved (#379): row 1 and row 2 joined by `;`, cells by `,`, an empty cell as an
     * empty field. Null while none is saved: the grid in use is then [keyBar] split in half
     * ([io.github.yhzion.velo.ui.KeyLayoutRules.grid] reads it).
     */
    var keyBarGrid by mutableStateOf(prefs.getString("keyBarGrid", null))
        private set
    /** The bar's width in dp the last time it showed the two-row grid; null until it has. */
    var twoRowWidth by mutableStateOf(if (prefs.contains("twoRowWidth")) prefs.getFloat("twoRowWidth", 0f) else null)
        private set
    var activitySounds by mutableStateOf(prefs.getBoolean("activitySounds", true))
        private set
    var activityNotices by mutableStateOf(prefs.getBoolean("activityNotices", true))
        private set
    var activityVolume by mutableFloatStateOf(prefs.getFloat("activityVolume", 1f))
        private set
    /** Stay connected while the app is off screen, so notifications arrive (Settings → Notifications → Background). */
    var stayConnected by mutableStateOf(prefs.getBoolean("stayConnected", true))
        private set
    /** The first-connection prompt about background running was answered or dismissed. */
    var backgroundAsked by mutableStateOf(prefs.getBoolean("backgroundAsked", false))
        private set
    fun saveStayConnected(on: Boolean) { stayConnected = on; prefs.edit().putBoolean("stayConnected", on).apply() }
    /**
     * A program on a remote may copy to this phone's clipboard, as tmux or Neovim does with OSC 52 (Settings →
     * Remotes → Remote control, #650). Off until the person turns it on; each core hears it (`setting{programCopy}`).
     */
    var programCopy by mutableStateOf(prefs.getBoolean("programCopy", false))
        private set
    fun saveProgramCopy(on: Boolean) { programCopy = on; prefs.edit().putBoolean("programCopy", on).apply() }
    fun saveBackgroundAsked() { backgroundAsked = true; prefs.edit().putBoolean("backgroundAsked", true).apply() }

    fun saveActivitySounds(on: Boolean) { activitySounds = on; prefs.edit().putBoolean("activitySounds", on).apply() }
    fun saveActivityNotices(on: Boolean) { activityNotices = on; prefs.edit().putBoolean("activityNotices", on).apply() }
    fun saveActivityVolume(value: Float) {
        activityVolume = value.coerceIn(0f, 2f)
        prefs.edit().putFloat("activityVolume", activityVolume).apply()
    }

    private var mutedStatuses by mutableStateOf(prefs.getStringSet("mutedActivityStatuses", setOf(PaneAlertKind.Working.name)).orEmpty().toSet())
    private var hiddenStatuses by mutableStateOf(prefs.getStringSet("hiddenActivityStatuses", setOf(PaneAlertKind.Working.name)).orEmpty().toSet())
    // Older installations may already have saved both exclusion sets. A new opt-in needs a positive preference.
    private var terminalSound by mutableStateOf(prefs.getBoolean("terminalSound", false))
    private var terminalNotice by mutableStateOf(prefs.getBoolean("terminalNotice", false))
    internal fun plays(kind: PaneAlertKind) = if (kind == PaneAlertKind.Terminal) terminalSound else kind.name !in mutedStatuses
    internal fun posts(kind: PaneAlertKind) = if (kind == PaneAlertKind.Terminal) terminalNotice else kind.name !in hiddenStatuses
    internal fun savePlays(kind: PaneAlertKind, on: Boolean) {
        if (kind == PaneAlertKind.Terminal) {
            terminalSound = on
            prefs.edit().putBoolean("terminalSound", on).apply()
            return
        }
        mutedStatuses = if (on) mutedStatuses - kind.name else mutedStatuses + kind.name
        prefs.edit().putStringSet("mutedActivityStatuses", mutedStatuses).apply()
    }
    internal fun savePosts(kind: PaneAlertKind, on: Boolean) {
        if (kind == PaneAlertKind.Terminal) {
            terminalNotice = on
            prefs.edit().putBoolean("terminalNotice", on).apply()
            return
        }
        hiddenStatuses = if (on) hiddenStatuses - kind.name else hiddenStatuses + kind.name
        prefs.edit().putStringSet("hiddenActivityStatuses", hiddenStatuses).apply()
    }

    private var activityPresets by mutableStateOf(PaneAlertKind.entries.associateWith { kind ->
        ActivitySound.entries.find { it.name == prefs.getString("activitySound.${kind.name}", null) } ?: kind.defaultSound
    })
    internal fun soundFor(kind: PaneAlertKind) = activityPresets.getValue(kind)
    internal fun saveSound(kind: PaneAlertKind, sound: ActivitySound) {
        activityPresets = activityPresets + (kind to sound)
        prefs.edit().putString("activitySound.${kind.name}", sound.name).apply()
    }

    var haptics by mutableStateOf(prefs.getBoolean("haptics", true))
        private set
    var keepKeyboard by mutableStateOf(prefs.getBoolean("keepKeyboard", false))
        private set
    /** Settings › Keyboard › Typing › Open keyboard from its button only (#654): a tap on a pane only selects it. Off until turned on. */
    var keyboardButtonOnly by mutableStateOf(prefs.getBoolean("keyboardButtonOnly", false))
        private set
    /** Whether a key of the key bar is heard (Settings → Keyboard → Typing → Key sounds, #385): on until turned off. */
    var keySounds by mutableStateOf(prefs.getBoolean("keySounds", true))
        private set
    /** The key feel, which sets the sound and the haptics of every key: hand, water, felt, red, blue or domes. */
    var keySound by mutableStateOf(prefs.getString("keySound", null) ?: DefaultKeySound)
        private set
    /**
     * The key feel preset (Settings › Keyboard › Typing, #401, #402) of [keySound]: how a key of the key bar sounds and
     * feels, Pebbles in hand until one is picked. The one place the key bar's feel takes it from; it follows a change.
     * The sound is the core's `Family` of the same name (`native/src/audio/KeySynth.zig`), which reads a name it does
     * not know as the default's.
     */
    val keyFeelPreset: KeyFeelPreset get() = KeyFeelPreset.ofSetting(keySound)
    /** How loud a key is heard: the stored name of a volume (soft, medium, loud; the core's `Volume`, `KeyMixer.zig`). */
    var keySoundVolume by mutableStateOf(prefs.getString("keySoundVolume", null) ?: DefaultKeySoundVolume)
        private set
    /** Told when a Key sounds setting changed ([saveKeySounds], [saveKeySound], [saveKeySoundVolume]): the app's gate ([KeySounds.settingChanged]). */
    internal var onKeySoundSetting: () -> Unit = {}
    /** Tap gestures on a terminal (Settings → Keyboard → Tap gestures): off until turned on. */
    var tapGestures by mutableStateOf(prefs.getBoolean("tapGestures", false))
        private set
    /** The key a double tap sends while [tapGestures] is on. */
    var doubleTapKey by mutableStateOf(TapKey.parse(prefs.getString("doubleTapKey", null), TapKey.Tab))
        private set
    /** The key a triple tap sends while [tapGestures] is on; [TapKey.None] lets a double tap go at once. */
    var tripleTapKey by mutableStateOf(TapKey.parse(prefs.getString("tripleTapKey", null), TapKey.Enter))
        private set
    /** How long the Arrows key waits before its first arrow (Settings › Keyboard › Joystick, #792): Android's long-press timeout until chosen. */
    var joystickDelay by mutableStateOf(JoystickDelay.parse(prefs.getString("joystickDelay", null)))
        private set
    /** How far apart the Arrows key's sends are toward Up or Down (Settings › Keyboard › Joystick, #792): the bar's 60 ms until chosen. */
    var joystickVerticalInterval by mutableStateOf(JoystickInterval.parse(prefs.getString("joystickVerticalInterval", null)))
        private set
    /** The same toward Left or Right (Settings › Keyboard › Joystick, #792). */
    var joystickHorizontalInterval by mutableStateOf(JoystickInterval.parse(prefs.getString("joystickHorizontalInterval", null)))
        private set
    /**
     * The Arrows key's hold as the core's rule takes it, from the three settings above; [systemDelayMillis] is the
     * phone's own long-press timeout (`ViewConfiguration`), which [JoystickDelay.System] keeps.
     */
    fun joystickTiming(systemDelayMillis: Long) = JoystickTiming(
        joystickDelay.millis ?: systemDelayMillis, joystickVerticalInterval.millis, joystickHorizontalInterval.millis,
    )
    /** Run the app's own Tailscale node and connect through it. */
    var tailnet by mutableStateOf(prefs.getBoolean("tailnet", false))
        private set
    /** The node sends its logs to Tailscale (#787): off until the person turns it on, as a tailnet with network flow logging requires. */
    var tailnetSendLogs by mutableStateOf(prefs.getBoolean("tailnetSendLogs", false))
        private set
    /** The node's name on the tailnet. */
    var tailnetName by mutableStateOf(prefs.getString("tailnetName", DEFAULT_TAILNET_NAME)!!)
        private set
    val tailnetControlUrl get() = tailnetControl.origin
    val tailnetControlLocked get() = tailnetControl.login != null
    /** The MagicDNS suffix the node last reported for its tailnet ("" when it named none), kept while it is off. */
    val tailnetMagicDnsSuffix get() = tailnetControl.magicDnsSuffix
    /** Whether this phone has been on a tailnet at all, which a stopped or logged-out node does not undo (#794). */
    val tailnetEverJoined get() = tailnetControl.joined
    /** The node has run with its login: at a start the connections wait for it ([HostConnection]). */
    var tailnetRan = prefs.getBoolean("tailnetRan", false)
        private set
    /**
     * The open sidebar sits beside the panes where it would cover them but there is room for both
     * (the unfolded screen upright, WsOpenDocked); false keeps it over them. A narrower window ignores it.
     */
    var sidebarDocked by mutableStateOf(prefs.getBoolean("sidebarDocked", false))
        private set
    /**
     * The remotes and sessions folded in the sidebar (#668): read here at start and written on each change, so that they
     * stay folded across the sidebar's closing and a restart until they are unfolded. `foldedSessions` keeps a session
     * as its remote's id and the server's id with a space between them: a remote's id (`remote:` and a UUID) holds none.
     */
    internal val sidebarFolds = SidebarFolds(readSidebarFolds(prefs)) { folds ->
        prefs.edit().putStringSet("foldedRemotes", folds.remotes)
            .putStringSet("foldedSessions", folds.sessions.flatMap { (remote, ids) -> ids.map { "$remote $it" } }.toSet()).apply()
    }
    /** The icon of the This Device row (an id of `native/src/sidebar/RemoteIcon.zig`), chosen on This Device's screen; the phone until then. */
    var deviceIcon by mutableStateOf(prefs.getString("deviceIcon", null) ?: DEFAULT_DEVICE_ICON)
        private set
    fun saveDeviceIcon(v: String) { deviceIcon = v; prefs.edit().putString("deviceIcon", v).apply() }

    fun saveKeepScreenOn(value: Boolean) {
        keepScreenOn = value
        prefs.edit().putBoolean("keepScreenOn", value).apply()
    }

    fun saveFontSize(v: Float) { fontSize = v; prefs.edit().putFloat("fontSize", v).apply() }
    fun saveLineHeightScale(v: Float) { lineHeightScale = v; prefs.edit().putFloat("lineHeightScale", v).apply() }
    fun saveFont(v: TerminalFont) { font = v; prefs.edit().putString("font", v.id).apply() }
    fun saveTextContrast(on: Boolean) { textContrast = on; prefs.edit().putBoolean("textContrast", on).apply() }
    fun saveFace(slot: FontSlot, face: TerminalFace?) {
        styleFaces = if (face == null) styleFaces - slot else styleFaces + (slot to face)
        prefs.edit().putString(slot.preference, face?.id).apply()
    }
    fun savePaneStyle(v: String) { paneStyle = v; prefs.edit().putString("paneStyle", v).apply() }
    fun saveCursorStyle(v: CursorStyle) { cursorStyle = v; prefs.edit().putString("cursorStyle", v.saved).apply() }
    fun saveBoldBright(v: BoldBright) { boldBright = v; prefs.edit().putString("boldBright", v.saved).apply() }
    fun saveForceCursorStyle(v: Boolean) { forceCursorStyle = v; prefs.edit().putBoolean("forceCursorStyle", v).apply() }
    fun saveCursorThickness(v: Float) { cursorThickness = v; prefs.edit().putFloat("cursorThickness", v).apply() }
    fun saveCursorRounded(on: Boolean) { cursorRounded = on; prefs.edit().putBoolean("cursorRounded", on).apply() }
    fun saveCursorSmooth(on: Boolean) { cursorSmooth = on; prefs.edit().putBoolean("cursorSmooth", on).apply() }
    fun saveUiSize(v: UiSize) { uiSize = v; prefs.edit().putString("uiSize", v.saved).apply() }
    fun saveOverviewLayout(v: OverviewLayout) { overviewLayout = v; prefs.edit().putString("overviewLayout", v.saved).apply() }
    fun saveLastTabClose(v: LastTabClose) { lastTabClose = v; prefs.edit().putString("lastTabClose", v.saved).apply() }
    fun saveUndoCloseLasts(v: UndoCloseLasts) { undoCloseLasts = v; prefs.edit().putString("undoCloseLasts", v.saved).apply() }
    fun saveAutoBalanceSplits(on: Boolean) { autoBalanceSplits = on; prefs.edit().putBoolean("autoBalanceSplits", on).apply() }
    fun saveRailPosition(v: RailPosition) { railPosition = v; prefs.edit().putString("railPosition", v.saved).apply() }
    fun saveRailSwitchAction(v: RailSwitchAction) { railSwitchAction = v; prefs.edit().putString("railSwitchAction", v.saved).apply() }
    fun saveRailOnLeft(v: Boolean) { railOnLeft = v; prefs.edit().putBoolean("railOnLeft", v).apply() }
    fun savePaneHighlight(v: PaneHighlight) {
        paneHighlight = v
        val edit = prefs.edit().putString("paneHighlight", v.saved)
        v.custom?.let { edit.putString("paneHighlightCustom", hexOf(it)) }
        edit.apply()
    }
    fun saveSidebarDocked(v: Boolean) { sidebarDocked = v; prefs.edit().putBoolean("sidebarDocked", v).apply() }
    fun saveCapsuleCorner(v: CapsuleCorner) { capsuleCorner = v; prefs.edit().putString("capsuleCorner", v.saved).apply() }
    fun saveKeyBarSurface(v: Boolean) { keyBarSurface = v; prefs.edit().putString("keyBarSurface", if (v) "on" else "off").apply() }
    fun saveKeyBar(v: List<String>) { keyBar = v; prefs.edit().putString("keyBar", v.joinToString(",")).putBoolean("keyBarOrdered", true).apply() }
    /** Saves the two-row grid as an edit gave it; null clears it ("Split one row again"), so it is derived again. */
    fun saveKeyBarGrid(v: String?) {
        keyBarGrid = v
        prefs.edit().apply { if (v == null) remove("keyBarGrid") else putString("keyBarGrid", v) }.apply()
    }

    /** A new definition is not placed on either bar; editing one keeps its existing id and placements. */
    internal fun saveMacro(id: String?, label: String, source: String): Boolean {
        if (!validMacroLabel(label) || parseMacro(source) == null) return false
        val next = if (id == null) {
            if (macros.size >= MAX_MACROS) return false
            macros + KeyMacro(newMacroId(), label, source)
        } else {
            val index = macros.indexOfFirst { it.id == id }
            if (index < 0) return false
            macros.toMutableList().also { it[index] = KeyMacro(id, label, source) }
        }
        prefs.edit().putString(MACROS_PREF, Json.encodeToString(next)).apply()
        macros = next
        return true
    }

    /** Remove the definition and its placements in one prefs edit; never leave the only bar key missing. */
    internal fun deleteMacro(id: String) {
        if (macros.none { it.id == id }) return
        val kept = macros.filterNot { it.id == id }
        val edit = prefs.edit()
        if (kept.isEmpty()) edit.remove(MACROS_PREF) else edit.putString(MACROS_PREF, Json.encodeToString(kept))
        if (id in keyBar) {
            val row = keyBar.filterNot { it == id }
            if (row.isEmpty()) {
                edit.remove("keyBar").remove("keyBarOrdered")
                keyBar = DEFAULT_KEY_BAR.split(',')
            } else {
                edit.putString("keyBar", row.joinToString(",")).putBoolean("keyBarOrdered", true)
                keyBar = row
            }
        }
        keyBarGrid?.let { withoutGridKeys(it) { key -> key == id } }?.let { result ->
            // The last key was this macro: derive the two rows from the surviving one-row layout.
            keyBarGrid = result.takeUnless { it == ";" }
            if (keyBarGrid == null) edit.remove("keyBarGrid") else edit.putString("keyBarGrid", keyBarGrid)
        }
        macros = kept
        edit.apply()
    }

    /** Saves the bar's width in dp while it shows the two-row grid (#380); changed by less than 1 dp, nothing is written. */
    fun saveTwoRowWidth(dp: Float) {
        if (twoRowWidth?.let { abs(it - dp) < 1f } == true) return
        twoRowWidth = dp
        prefs.edit().putFloat("twoRowWidth", dp).apply()
    }
    fun saveHaptics(v: Boolean) { haptics = v; prefs.edit().putBoolean("haptics", v).apply() }
    fun saveKeepKeyboard(v: Boolean) { keepKeyboard = v; prefs.edit().putBoolean("keepKeyboard", v).apply() }
    fun saveKeyboardButtonOnly(v: Boolean) { keyboardButtonOnly = v; prefs.edit().putBoolean("keyboardButtonOnly", v).apply() }
    fun saveKeySounds(v: Boolean) { keySounds = v; prefs.edit().putBoolean("keySounds", v).apply(); onKeySoundSetting() }
    fun saveKeySound(v: String) { keySound = v; prefs.edit().putString("keySound", v).apply(); onKeySoundSetting() }
    fun saveKeySoundVolume(v: String) { keySoundVolume = v; prefs.edit().putString("keySoundVolume", v).apply(); onKeySoundSetting() }
    fun saveTapGestures(v: Boolean) { tapGestures = v; prefs.edit().putBoolean("tapGestures", v).apply() }
    fun saveDoubleTapKey(v: TapKey) { doubleTapKey = v; prefs.edit().putString("doubleTapKey", v.saved).apply() }
    fun saveTripleTapKey(v: TapKey) { tripleTapKey = v; prefs.edit().putString("tripleTapKey", v.saved).apply() }
    fun saveJoystickDelay(v: JoystickDelay) { joystickDelay = v; prefs.edit().putString("joystickDelay", v.saved).apply() }
    fun saveJoystickVerticalInterval(v: JoystickInterval) { joystickVerticalInterval = v; prefs.edit().putString("joystickVerticalInterval", v.saved).apply() }
    fun saveJoystickHorizontalInterval(v: JoystickInterval) { joystickHorizontalInterval = v; prefs.edit().putString("joystickHorizontalInterval", v.saved).apply() }
    fun saveTailnet(v: Boolean) { tailnet = v; prefs.edit().putBoolean("tailnet", v).apply() }
    fun saveTailnetSendLogs(v: Boolean) { tailnetSendLogs = v; prefs.edit().putBoolean("tailnetSendLogs", v).apply() }
    fun saveTailnetName(v: String) { tailnetName = v; prefs.edit().putString("tailnetName", v).apply() }
    fun saveTailnetRan(v: Boolean) { if (v != tailnetRan) { tailnetRan = v; prefs.edit().putBoolean("tailnetRan", v).apply() } }

    companion object {
        val ALL_KEYS = listOf(
            "/", "Esc", "Tab", "BackTab", "Enter", "Ctrl", "Alt", "Shift", "Left", "Down", "Up", "Right",
            "Home", "End", "PgUp", "PgDn", "~", "$", "|", "&", ">", "-", "Space", "Paste", "Backspace", "Delete",
        ) + FUNCTION_KEY_CODES.keys
        const val DEFAULT_KEY_BAR = "/,Ctrl,Esc,Tab,Left,Down,Up,Right,Backspace"
        const val DEFAULT_TAILNET_NAME = "velo"
        const val DEFAULT_DEVICE_ICON = "phone"
    }
}

/** The sidebar's folds as [Settings.sidebarFolds] writes them; a session's entry without its remote's id is none. */
private fun readSidebarFolds(prefs: SharedPreferences): Folds {
    val sessions = prefs.getStringSet("foldedSessions", null).orEmpty().mapNotNull { entry ->
        entry.indexOf(' ').takeIf { it > 0 }?.let { entry.substring(0, it) to entry.substring(it + 1) }
    }
    return Folds(prefs.getStringSet("foldedRemotes", null).orEmpty().toSet(),
        sessions.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() })
}

/**
 * Takes the keys of the removed KeyBar dials (`Dial.Next.1`, …, #422) off the saved one row and two-row grid: a saved
 * key the app does not know stays on the bar, and a tap on it would type its name. A row left with no key goes back
 * to the default; a grid column left with no key closes up, as when a key is removed from it.
 */
private fun forgetDialKeys(prefs: SharedPreferences) {
    fun dial(key: String) = key.startsWith("Dial.")
    val edit = prefs.edit()
    var changed = false
    prefs.getString("keyBar", null)?.split(',')?.takeIf { keys -> keys.any(::dial) }?.let { keys ->
        val kept = keys.filterNot(::dial)
        if (kept.none { it.isNotBlank() }) edit.remove("keyBar").remove("keyBarOrdered") else edit.putString("keyBar", kept.joinToString(","))
        changed = true
    }
    prefs.getString("keyBarGrid", null)?.let { withoutGridKeys(it, ::dial) }?.let { grid ->
        edit.putString("keyBarGrid", grid)
        changed = true
    }
    if (changed) edit.apply()
}

/** Null for no change. As in KeyLayout.trim, keep holes opposite another key; close only wholly empty columns. */
private fun withoutGridKeys(saved: String, remove: (String) -> Boolean): String? {
    val rows = saved.split(';').map { it.split(',') }
    if (rows.none { row -> row.any(remove) }) return null
    val columns = (0 until rows.maxOf { it.size }).filter { c -> rows.any { row ->
        row.getOrNull(c)?.let { it.isNotBlank() && !remove(it) } == true
    } }
    return rows.joinToString(";") { row -> columns.joinToString(",") { c -> row.getOrNull(c)?.takeUnless(remove).orEmpty() } }
}

/**
 * The app-level owner: the global [Settings], the shared [GlyphRasterizer], the [HostStore],
 * the app's Tailscale node (This Device), the SSH pool's secrets and questions, and one
 * [HostConnection] per remote saved on the phone that the user did not disconnect (#630). One remote
 * is active and drawn by the workspace. Main thread only.
 */
class AppController(
    context: Context,
    /** The rail side rules: the core's (`native/src/input/RailSide.zig`); a JVM test, which cannot load the core, passes its own. */
    val railRules: RailRules = NativeRailRules,
    /** Makes the judge of the double tap on the rail's strip: the core's (`native/src/input/DoubleTap.zig`); a JVM test passes its own. */
    val railTaps: () -> RailTapJudge = ::NativeRailTapJudge,
    /** The shake that moves the rail: the core's (`native/src/sys/shake.zig`); a JVM test passes its own. */
    val railShake: RailShakeSource = NativeRailShake,
    /** The key sounds' rule and output stream: the core's (`native/src/audio/`); a JVM test passes its own. */
    keySoundCore: KeySoundCore = NativeKeySoundCore,
    /** The order of every tab of every connected remote (#507): the core's (`native/src/rex/GlobalTabs.zig`); a JVM test passes its own. */
    val globalTabs: io.github.yhzion.velo.ui.GlobalTabRules = io.github.yhzion.velo.ui.NativeGlobalTabRules,
    /** Whether a remote's Rex server is older than the latest Stable (#620): the core's (`native/src/rex/ServerVersion.zig`); a JVM test passes its own. */
    serverVersionRules: ServerVersionRules = NativeServerVersionRules,
    /**
     * The Android device name as it is now, read wherever it is asked, which is never the main thread: the
     * system's settings, which a JVM test stands in for (#640).
     */
    private val deviceName: () -> String? = { runCatching { Global.getString(context.contentResolver, Global.DEVICE_NAME) }.getOrNull() },
    /** The reply rules of a pane notification: the core's (`native/src/rex/PaneReply.zig`); a JVM test passes its own. */
    val replyRules: ReplyRules = NativeReplyRules,
) {
    internal val closeOffers = io.github.yhzion.velo.ui.CloseOffers<HostConnection>()
    private val main = Handler(Looper.getMainLooper())
    // The CA export comes first, on a thread of its own, so it runs beside the rest of start-up;
    // the cores connect once it ends (#253). See [TrustedCas.coreDirs]. What waits for it only
    // queues the read of the device name there (`readDeviceName` in the `init` below), and the
    // gate the cores wait on opens on SystemCalls: off the main thread, which is busy with the
    // first frame by then (HostConnection.dial).
    private val caDir = File(context.noBackupFilesDir, "user-cas")
    private val caLink = File(context.noBackupFilesDir, "system-cas")
    private val exported = TrustedCas.start(caDir, caLink, { it.run() }, last = TrustedCas.LastExport(File(context.noBackupFilesDir, "user-cas.source")) {
        TrustedCas.storeSources(context.applicationInfo.sourceDir)
    })
    /**
     * What the cores wait for before they connect: the export above, and then the device name, read on
     * [SystemCalls] once the export ended ([readDeviceName]). So no hello names the phone before its name is
     * known, and no binder call of the start waits on the main thread (#336, #640).
     */
    private val cas = TrustedCas.Ready { it.run() }
    /** Whether the app's window holds the input focus: off while a dialog, a menu window or a system dialog is up (#809's surface key bar swaps to the in-window bar then). */
    var windowFocused by mutableStateOf(true)
    // The terminal's glyph rasterizer, made as early, with its font files read ahead on a thread of their own: the
    // first connection, made below, asks for the line height at once, and reading the fonts here took a third of the
    // main thread's time before the first frame (#336). Its font is set once the settings are read.
    internal val rasterizer = GlyphRasterizer(context.assets).also { r ->
        prefetchFonts(r) { savedFontAssets(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)) }
    }
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val fonts = TerminalFonts(context.applicationContext)
    val settings = Settings(prefs, Tailnet.controlSettings(prefs), fonts::find)
    /**
     * What the app knows of the sensor a shake is felt with, for the core's rules ([RailRules.activeAction],
     * [RailRules.unselectable]): the code [RailShakeSource.askSensor] answered, or [RailNative.SENSOR_UNKNOWN] until it
     * has. It is asked once, here, but answered on a thread of its own: the first ask in a process is a binder call to
     * the sensor service, and a cold start's main thread does not wait for it, for any rail setting.
     *
     * Nothing flickers while the answer is on its way. The core counts a sensor not yet known as one: a saved Shake is
     * shown, can be picked and moves the rail as saved, so on a device that has a sensor (most) the answer changes
     * nothing. On one without, the answer turns a saved Shake into the double tap: the rail looks the same, and the
     * Switch action row, the only thing that shows it, is in the settings, which nobody opens within the milliseconds
     * the answer takes. Counting the sensor as missing until then would instead make every device with one show a
     * saved Shake as Double tap rail first.
     */
    var shakeSensor by mutableIntStateOf(RailNative.SENSOR_UNKNOWN)
        private set
    init {
        railShake.askSensor { shakeSensor = it }
    }
    val store = HostStore(prefs).also { it.migrate() }
    init {
        // The rankings the removed dials learned (#422) stay on no phone.
        context.deleteSharedPreferences("next-actions")
    }
    internal val paneAlerts = PaneAlertStore(prefs, store)
    /** What each saved remote's Rex server last said, and the latest Stable (#620). */
    val rexServers = RexServers(context.getSharedPreferences("rex_servers", Context.MODE_PRIVATE), serverVersionRules)
    /** Reads the latest Stable when Velo comes to the foreground, as often as and while Velo checks its own update. */
    val rexStable = RexStableCheck(rexServers, automatic = { UpdateSettings.automatic(context.applicationContext) })
    internal val notifications = PaneNotifications(context.applicationContext, store, replyRules)
    internal val background = BackgroundConnection(context.applicationContext)
    private val clipboardContext = context.applicationContext
    /**
     * The key sounds (#385): the stream is open only while an activity is on screen, the Key sounds setting is on, the
     * phone rings, and a key bar is on screen or a sound was tried in the settings a moment ago ([KeySounds.preview]).
     * The key bar tells it each key's strokes ([KeySounds.stroke]).
     */
    internal val keySounds = KeySounds(
        context.applicationContext, keySoundCore,
        enabled = { settings.keySounds }, sound = { settings.keySound }, volume = { settings.keySoundVolume },
    ).also { sounds -> settings.onKeySoundSetting = sounds::settingChanged }
    /** Activities on screen; when it falls to 0 the background service takes over ([updateBackground]). */
    internal var resumedActivities = 0
        set(value) {
            val left = field > 0 && value == 0
            field = value
            // Each core hears it: the rule for a link asked for while Velo was away is the core's (#559).
            if (env.onScreen != (value > 0)) {
                env.onScreen = value > 0
                setting("onScreen", env.onScreen)
            }
            updateBackground()
            // Back on the phone, the leave for the local network may have been given in the settings (#716).
            if (value > 0) for (conn in remotes.all) conn.localNetworkAllowed()
            keySounds.foreground(value > 0)
            // A question asked on screen still waits: off screen the notification says so.
            if (left) for (q in sshQuestions.waiting()) postSshNotice(q.target)
        }

    /**
     * Where a link a Rex user asked this phone to open goes (#546): the workspace on screen sets it and takes it
     * back ([io.github.yhzion.velo.ui.UrlOpens]).
     */
    internal var urlOpenTaker: ((HostConnection, io.github.yhzion.velo.ui.UrlOpenRequest) -> Unit)? = null

    /**
     * Where an action a Rex user asked of this phone goes, other than a link (#803, #804): a session of one of its remotes to show,
     * the keyboard of the terminal on screen to open or close, a tab to mark or mute, a step of the places history, a scroll of the
     * pane on screen, a tab started with a saved shell, a saved host disconnected, or the shells a tab can run, listed. The
     * workspace on screen sets it and takes it back ([io.github.yhzion.velo.ui.RemoteActions]).
     */
    internal var actionTaker: ((HostConnection, io.github.yhzion.velo.ui.ActionRequest) -> Unit)? = null

    /**
     * What a program on [conn]'s shown, focused pane copied (#650): the core decided that, and read the copy to
     * its end. The app looks once more at the switch, at the remote on screen and at Velo being resumed, then writes
     * the phone's clipboard as Velo's own Copy does. Velo writes nothing while the person is not looking at it: a copy
     * that arrives while another app or a system dialog is in front is dropped, not kept for later. Android 13 and
     * later show their own notice of it.
     */
    private fun receiveProgramCopy(conn: HostConnection, text: String) {
        if (settings.programCopy && conn === active && resumedActivities > 0) io.github.yhzion.velo.ui.copyToClipboard(clipboardContext, text)
    }

    /**
     * A link for the phone to open, from [conn]'s core. Off screen nothing opens: Android lets no app behind
     * another start a browser, and nobody would see the forward question. Nor does anything open with the
     * remote's own switch off ([io.github.yhzion.velo.ui.urlOpenStop], #557): the core answers such a request
     * itself, and the app looks once more. The same for the screen: the core hears whether Velo is on it
     * ([resumedActivities]) and hands on no request that came while it was not (#559), and the app looks at
     * this moment's state.
     */
    private fun receiveUrlOpen(conn: HostConnection, request: io.github.yhzion.velo.ui.UrlOpenRequest) {
        val taker = urlOpenTaker
        val stop = io.github.yhzion.velo.ui.urlOpenStop(enabled = conn.openLinks, onScreen = resumedActivities > 0 && taker != null)
        if (stop != null || taker == null) conn.urlOpenLink.urlOpened(request.call, stop ?: io.github.yhzion.velo.ui.UrlOpenOutcome.Away)
        else taker(conn, request)
    }

    /**
     * An action other than a link, from [conn]'s core (#803). As for a link: off screen, with no workspace to perform it in, or with
     * the remote's own switch off, the app answers it itself ([io.github.yhzion.velo.ui.actionStop]); the core hears whether Velo is
     * on the phone's screen ([resumedActivities]) and hands on no request that came while it was not.
     */
    private fun receiveAction(conn: HostConnection, request: io.github.yhzion.velo.ui.ActionRequest) {
        val taker = actionTaker
        val stop = io.github.yhzion.velo.ui.actionStop(enabled = conn.openLinks, onScreen = resumedActivities > 0 && taker != null)
        if (stop != null || taker == null) conn.actionLink.actionPerformed(request.call, stop ?: io.github.yhzion.velo.ui.ActionOutcome.Away)
        else taker(conn, request)
    }

    /** The question a Rex action asks the person (#657), shown over the workspace ([io.github.yhzion.velo.ui.ScriptPromptHost]). */
    internal var scriptPrompt by mutableStateOf<io.github.yhzion.velo.ui.HeldPrompt?>(null)
    /** The workspaces on screen that show questions. */
    internal var promptHosts = 0
    /** The remotes connected now: with more than one, a question names the remote that asks. */
    internal val connectedRemotes: Int get() = remotes.all.count { it.state.status == "connected" }

    /**
     * A question from [conn]'s core, or the end of one ([io.github.yhzion.velo.ui.promptStep]). As for a link: with
     * the remote's own switch off (#557), off screen, or with no workspace to show it in, the app declines it, and
     * the server keeps it on the other devices. The phone shows one question: another remote's is refused as busy.
     * [remote] is the name of [conn]'s remote.
     */
    private fun receivePrompt(conn: HostConnection, prompt: io.github.yhzion.velo.ui.ScriptPrompt, remote: String) {
        val held = scriptPrompt
        when (io.github.yhzion.velo.ui.promptStep(prompt, conn.promptLink, held, conn.openLinks, resumedActivities > 0, promptHosts)) {
            io.github.yhzion.velo.ui.PromptStep.Show -> scriptPrompt = io.github.yhzion.velo.ui.HeldPrompt(conn.promptLink, prompt, remote)
            io.github.yhzion.velo.ui.PromptStep.Decline -> conn.promptLink.declined(prompt.call)
            io.github.yhzion.velo.ui.PromptStep.Busy -> conn.promptLink.declined(prompt.call, busy = true)
            io.github.yhzion.velo.ui.PromptStep.Close -> scriptPrompt = null
            io.github.yhzion.velo.ui.PromptStep.Ignore -> {}
        }
    }

    /** Keep the process, and the connections, alive while the app is off screen ([BackgroundConnection]). */
    internal fun updateBackground() =
        background.update(settings.stayConnected, resumedActivities > 0, remotes.all.size, remotes.all.sumOf { it.state.forwards.size })
    init {
        rasterizer.font = settings.font
        rasterizer.setStyleFaces(settings.styleFaces)
    }
    /** The leave Android 17 asks before the app reaches the phone's local network (#716), read when a remote is dialed. */
    internal val localNetwork = LocalNetworkAccess(context, NativeLocalNetworkRules)
    private val env = CoreEnv(
        // System and user CAs come through AndroidCAStore ([TrustedCas]): it leaves out the system CAs
        // the user turned off, and the app may not read cacerts-added itself. The directory keeps the
        // name it had when it held the user CAs only.
        caDirs = TrustedCas.coreDirs(caDir, caLink),
        cas = cas,
        pxPerSp = pxPerSp(context.resources),
        density = context.resources.displayMetrics.density,
        rasterizer = rasterizer,
        settings = settings,
        store = store,
        fencePrefix = if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            prefs.getString("debugFencePrefix", null).orEmpty() else null,
        logSelections = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        localNetwork = localNetwork,
    )
    private val resolver = context.contentResolver
    /** Set by [destroy], read on [SystemCalls] and the main thread. */
    @Volatile private var destroyed = false
    /**
     * Reads the device name ([deviceName]) on [SystemCalls] and keeps it where a core takes it as it dials
     * ([CoreEnv.deviceName]). Every read runs there, one at a time and in the order asked, and keeps its name there
     * and then: a name read earlier never lands after one read later, whichever of the two is a change's read and
     * whichever the first one. Each core is told once the read differs from what it has (#640), on the main thread,
     * which owns the remotes. [then] runs once the name is kept.
     */
    private fun readDeviceName(then: () -> Unit = {}) = SystemCalls.submit {
        if (destroyed) return@submit
        val name = deviceName()
        val changed = env.deviceName != name
        env.deviceName = name
        if (changed) main.post { if (!destroyed) remotes.all.forEach { it.refreshClientLabel() } }
        then()
    }
    /** The device name changed ([deviceNameObserver]): it is read again. */
    private fun rereadDeviceName() = readDeviceName()
    private val deviceNameObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = rereadDeviceName()
    }
    init {
        // Both on [SystemCalls], in this order, as its calls run one at a time: the registration goes before the
        // unregistration [destroy] queues, and the export's waiter is registered from that thread. The waiter's
        // action only queues the read there, whether the export ended already or ends on a thread of its own: so no
        // read runs on the main thread or on the export's thread, and no read waits on the main thread. The first
        // read goes before any core connects, which waits on [cas]; a connection made meanwhile is told the name
        // again as it dials.
        SystemCalls.submit { resolver.registerContentObserver(Global.getUriFor(Global.DEVICE_NAME), false, deviceNameObserver) }
        SystemCalls.submit {
            exported.whenReady { readDeviceName { cas.open() } }
        }
    }

    /**
     * Android's animator duration scale (#906): the cursor's Smooth movement follows it, so every core hears the cursor
     * setting again when it changes. Read here rather than by the settings screen, since Reduce Motion reaches the panes
     * whether or not Settings is open. The remotes belong to the main thread, so the setting is re-sent there, as
     * [readDeviceName] tells them a new name.
     */
    private fun readAnimatorScale() {
        val scale = Global.getFloat(resolver, Global.ANIMATOR_DURATION_SCALE, 1f)
        if (scale == env.animatorScale) return
        env.animatorScale = scale
        main.post { if (!destroyed) remotes.all.forEach { it.pushCursorSetting() } }
    }
    private val animatorObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = readAnimatorScale()
    }
    init {
        // Both on [SystemCalls], as the device name is (#336): registering an observer on the main thread held the
        // first frame, and the first read is a binder call of its own. Until the read lands a remote is dialed with
        // the animations' default; a scale that differs re-sends the cursor setting to every remote when it arrives,
        // and the observer covers what changes after the registration.
        SystemCalls.submit {
            if (!destroyed) resolver.registerContentObserver(Global.getUriFor(Global.ANIMATOR_DURATION_SCALE), false, animatorObserver)
        }
        SystemCalls.submit { if (!destroyed) readAnimatorScale() }
    }
    private val tailnetDir = File(context.filesDir, "tailscale")
    private val sshDir = File(context.filesDir, "ssh")
    /** The SSH values' own prefs file, which no backup or device transfer takes; an earlier build's values move there once. */
    private val sshPrefs = context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE).also { moveSshPrefs(prefs, it) }

    /**
     * The phone key, imported keys, saved passwords and trusted host keys. A change of the keys
     * (import, remove, replace) goes to the pool at once, on the thread that made it, under
     * [sshSecrets]' lock ([sshKeys]).
     */
    val sshSecrets: SshSecrets = SshSecrets(sshPrefs, KeystoreSealer(), keysChanged = { if (sshInitDone) sshKeys.giveChanged() })

    /**
     * Gives the pool the keys ([SshKeyGiver]), on threads of their own (Keystore work): keys the
     * Keystore could not open are given again on its backoff, and a change of the keys connects
     * again the ssh remotes stopped on `key_refused` ([reconnectKeyRefused]). [destroy] closes it.
     */
    private val sshKeys: SshKeyGiver = SshKeyGiver(sshSecrets, { SshNative.setIdentities(it) },
        main = object : MainQueue {
            override fun post(r: Runnable) { main.post(r) }
            override fun postDelayed(r: Runnable, ms: Long) { main.postDelayed(r, ms) }
            override fun remove(r: Runnable) = main.removeCallbacks(r)
        },
        background = { Thread(it, "ssh-keys").start() },
        clock = SystemClock::elapsedRealtime,
        changed = { reconnectKeyRefused() },
        log = { Log.w(SSH_LOG, it) },
    )
    private val sshNotices = SshQuestionNotices(context.applicationContext)

    /** The SSH pool's questions: answered from [sshSecrets], or [SshQuestions.pending] for the user. */
    val sshQuestions = SshQuestions(NativeSshPool, sshSecrets,
        notices = object : SshQuestions.Notices {
            override fun ask(question: SshQuestion) { if (resumedActivities == 0) postSshNotice(question.target) }
            override fun clear(target: String) = sshNotices.cancel(target)
        },
        log = { Log.i(SSH_LOG, it) },
        reconnect = { target -> (sshConnection(target) ?: routedConnection(target))?.reconnect() },
        through = ::needing,
        remoteOf = { target -> sshRemoteFor(target)?.url },
    )

    /** Reads the pool's questions, one at a time ([SshQuestionReader]); [destroy] shuts it. */
    private val sshReads = Executors.newSingleThreadExecutor { Thread(it, "ssh-questions").apply { isDaemon = true } }
    private val sshQuestionReader = SshQuestionReader(
        pool = NativeSshPool,
        background = { sshReads.execute(it) },
        post = { main.post(it) },
        handle = sshQuestions::handle,
        loginsNow = sshQuestions::loginsNow,
        handleOf = { live, logins -> sshQuestions.handle(live, logins) },
    )

    /** [SshNative.init] succeeded: a change of the keys goes to the pool. Set on the setup thread. */
    @Volatile private var sshInitDone = false
    /**
     * The pool's setup ([startSsh]) is done, with the keys given to it that could be opened. Main
     * thread. Compose state: the SSH details panel reads again what the pool remembers once it
     * runs ([sshPoolReady]).
     */
    private var sshReady by mutableStateOf(false)
    /** Whether the SSH pool's setup is done: from then on [sshKept] asks the pool, and a server socket can be forgotten. */
    val sshPoolReady: Boolean get() = sshReady
    /** [startSsh]'s thread runs. Main thread. */
    private var sshStarting = false
    /** When each ssh remote entered `reconnecting` ([reconnectingSince]), on [SystemClock.elapsedRealtime]. Main thread. */
    private val sshReconnectingSince = HashMap<String, Long>()

    /**
     * The login the user asked for, and whether the browser has its page: one for the process, so the start screen and
     * the settings share it, and leaving a screen or the Activity being made again does not forget a login under way.
     */
    val tailnetLogin = TailnetLogin(startNode = { setTailnet(true) })

    init {
        Tailnet.watchNetwork(context.applicationContext)
        // Before the connections are made: one made while the node starts waits for it.
        if (settings.tailnet && Tailnet.state == TailnetState.Off) startTailnet()
    }

    /**
     * The places the person visited (#634), with what Compose reads of them. The app's own, as [remotes] is: it lives
     * through every reconnect and whoever's workspace is drawn, and is saved nowhere. Before [remotes]: each
     * connection is told of it as it is made.
     */
    internal val places = PlaceMemory()

    /**
     * The ssh logins whose connection the pool is still dropping ([sshLoginClosed]), each with what runs on main once
     * it ended: a remote is not opened again before that, so the drop cannot reach its new login (#630).
     */
    private val sshClosing = HashMap<String, MutableList<() -> Unit>>()

    // A node that never ran (no login yet) is not waited for: the system network is the only way.
    private val remotes = RemoteConnections(store, extraClosed = { url -> if (isSshLocator(url)) sshLoginClosed(url) }) { url, initiallyParked, onConnectivityChanged ->
        val remote = store.remotes().first { it.url == url }
        val activityTargets = PaneAlertTargets(remote.id, paneAlerts)
        // An ssh login's first dial waits for the pool, whose setup runs on its own thread;
        // its first status may be the one it starts with, so the poll is not left to a change.
        if (isSshLocator(url)) {
            startSsh()
            sshQuestions.opened(url, sshHops(url))
            main.post { pollSshQuestions() }
        }
        HostConnection(
            url, env,
            initiallyParked = initiallyParked,
            waitForNode = firstDialWaits(url, nodeStarting(), sshReady),
            onConnectivityChanged = onConnectivityChanged,
            onStatusChanged = ::sshStatusChanged,
            onReconnect = { conn ->
                if (isSshLocator(conn.url)) {
                    sshQuestions.retry(conn.url)
                    pollSshQuestions()
                }
            },
            onForwardsChanged = ::updateBackground,
            onCloseSettled = closeOffers::settled,
            onServerSaid = { state -> rexServers.seen(remote.id, state, System.currentTimeMillis()) },
            updateActivityTargets = update@{ conn, state ->
                val targets = activityTargets.update(state.sessions) ?: return@update
                conn.activityReadState.manual.retain(state.sessions)
                conn.activityReadState.retainTargets(targets)
                conn.watchPanes(targets)
            },
        ).also { conn ->
            conn.placeVisits = places.visits
            conn.receivePaneReport = { c, report ->
                val label = saved.firstOrNull { it.id == remote.id }?.label ?: remote.label
                val alerts = activityTargets.receive(label, c.state.sessions, report)
                c.activityReadState.update(report.target, paneAlerts.records(remote.id, report.target))
                if (c.state.status == "connected") c.noteActivity()
                deliver(alerts, c)
            }
            conn.watchPanes(paneAlerts.forRemote(remote.id).map { sub -> sub.target }.toSet())
            conn.receiveUrlOpen = ::receiveUrlOpen
            conn.receiveAction = ::receiveAction
            conn.receiveProgramCopy = ::receiveProgramCopy
            // The name the pane alerts give this remote.
            conn.receivePrompt = { c, prompt -> receivePrompt(c, prompt, saved.firstOrNull { it.id == remote.id }?.label ?: remote.label) }
        }
    }

    init {
        // Before any sweep can run: the machines of the remotes the user disconnected are not probed (#630).
        Tailnet.quiet(remotes.saved)
    }

    private fun deliver(alerts: List<PaneAlert>, conn: HostConnection) {
        val visible = conn.visibleActivityPanes
        val foreground = resumedActivities > 0
        for (alert in alerts) {
            val sub = alert.subscription
            val enabled = paneAlerts.find(sub.remote, sub.target)?.enabled(alert.kind) ?: settings.posts(alert.kind)
            if (alert.kind == PaneAlertKind.Terminal) {
                notifications.deliverTerminal(alert, settings, enabled, conn.activityReadState.manual,
                    foreground = foreground, visible = sub.target in visible) {
                    paneAlerts.rememberRoute(sub, notifications.activeTokens())
                }
                // Terminal reports arrive individually, never as part of a status baseline.
                return
            }
            if (!foreground && settings.activityNotices && enabled) {
                // A notification that can be answered shows what the pane's screen ends with (#32).
                notifications.post(alert, screen = { lines -> conn.paneScreen(sub.target.session, sub.target.block, lines) }) {
                    paneAlerts.rememberRoute(alert.subscription, notifications.activeTokens())
                }
            }
        }
        if (!settings.activitySounds) return
        val sound = alerts.filter { (!foreground || it.subscription.target !in visible) && settings.plays(it.kind) &&
            (foreground || notifications.access(it.kind) == NotificationAccess.Allowed)
        }.minByOrNull { it.kind.priority } ?: return
        notifications.play(sound.kind, settings.soundFor(sound.kind), settings.activityVolume)
    }

    /** The remotes saved on the phone, in the order saved. */
    val saved: List<Remote> get() = remotes.saved
    /** The sidebar's remote rows: [saved], with the active remote the user removed ([removed]) where it was. */
    val rows: List<Remote> get() = remotes.rows
    /** The active remote after the user removed it; its row stays until they leave it. */
    val removed: Remote? get() = remotes.removed
    /** The connection the workspace draws; null when no remote is saved. */
    val active: HostConnection? get() = remotes.active
    val activeRemote: Remote? get() = remotes.activeRemote

    private val onTailnetState: (TailnetState, TailnetState) -> Unit = { was, now ->
        if (now is TailnetState.Running) settings.saveTailnetRan(true)
        if (now is TailnetState.NeedsLogin || now == TailnetState.LoggedOut) settings.saveTailnetRan(false)
        remotes.all.forEach { it.refreshClientLabel() }
        val redial = redialOn(was, now)
        if (redial != Redial.None) Log.i("velo.tailnet", "redial $redial")
        when (redial) {
            Redial.All -> reconnectAll()
            Redial.Waiting -> remotes.all.forEach { it.dialIfWaiting() }
            Redial.None -> {}
        }
    }

    internal val defaultNetwork = DefaultNetwork(context.applicationContext, ::retryAfterNetworkReturn)

    /** The leave for the phone's local network was asked for (#716): a remote that waited for it dials when it is given. */
    fun localNetworkAnswered() = remotes.all.forEach { it.localNetworkAllowed() }

    init {
        Tailnet.addStateListener(onTailnetState)
    }

    /** Run the app's own Tailscale node (or stop it); the choice persists. Retries a node that failed. */
    fun setTailnet(on: Boolean) {
        settings.saveTailnet(on)
        if (on) {
            // A logged-out node starts again too: only a new start gives it a login page.
            if (Tailnet.state == TailnetState.Off || Tailnet.state == TailnetState.LoggedOut || Tailnet.state is TailnetState.Error) startTailnet()
        } else if (Tailnet.state != TailnetState.Off) {
            Tailnet.stop()
            reconnectAll()
        }
    }

    /**
     * The node sends its logs to Tailscale, or does not (#787); the choice persists. The node reads it when it
     * starts, so turning the switch on starts the node again, as renaming it does, and its sign-in stays; turning it
     * off changes nothing until the next start. A node that was off is switched on when the switch is turned on, as
     * by a log in: the switch is under the node's own, and turning it on means running it. Turning it off while the
     * node is off leaves it off.
     */
    fun setTailnetSendLogs(on: Boolean) {
        settings.saveTailnetSendLogs(on)
        when {
            settings.tailnet -> {
                startTailnet()
                reconnectAll()
            }
            on -> setTailnet(true)
            else -> {}
        }
    }

    /** Rename the node; a running node restarts under the new name. */
    fun setTailnetName(name: String) {
        val clean = name.trim()
        if (clean.isEmpty() || clean == settings.tailnetName) return
        settings.saveTailnetName(clean)
        if (settings.tailnet) {
            startTailnet()
            reconnectAll()
        }
    }

    /** A changed origin needs a fresh start; never open the old node's outstanding login page. */
    fun logInToTailnet(uri: UriHandler, input: String) {
        val origin = controlOrigin(input) ?: return
        val state = Tailnet.state
        if (origin != settings.tailnetControlUrl) {
            if (settings.tailnetControlLocked || state is TailnetState.Running || state == TailnetState.Starting || state is TailnetState.LockedOut) return
            settings.tailnetControl.select(origin)
            settings.saveTailnet(true)
            tailnetLogin.start(::startTailnet)
        } else if (state is TailnetState.NeedsLogin) {
            tailnetLogin.open(uri, state.url)
        } else {
            tailnetLogin.start()
        }
    }

    /** Reopen only the page the node still has. Never select a server or start a new login from a stale tap. */
    fun reopenTailnetPage(uri: UriHandler) {
        val page = Tailnet.state as? TailnetState.NeedsLogin ?: return
        tailnetLogin.open(uri, page.url)
    }

    /** Log out through the node without changing the switch, or the logs switch. */
    fun logoutTailnet() {
        if (!settings.tailnetControlLocked) return
        Tailnet.logout(tailnetDir, settings.tailnetName, settings.tailnetControlUrl, settings.tailnet, settings.tailnetSendLogs)
        if (settings.tailnet) reconnectAll()
    }

    private fun startTailnet() = Tailnet.start(tailnetDir, settings.tailnetName, settings.tailnetControlUrl, settings.tailnetSendLogs)

    /** The connection of the row [remote]: a saved remote's, the removed active one's, or that of the saved remote through which the same server is connected (#855). */
    fun connectionOf(remote: Remote): HostConnection? = remotes.connectionOf(remote)

    /** The connection [remote] has of its own, not the one another saved remote keeps for the same server (#855): for a list with each connection once. */
    fun ownConnection(remote: Remote): HostConnection? = remotes.ownConnection(remote)

    /** The saved remote whose connection reaches the server [remote]'s address reaches, when [remote] is the extra one of the two (#855); else null. */
    fun sameServerAs(remote: Remote): Remote? = remotes.sameServerAs(remote)

    /** The connection of the saved remote [id], for an answer from a notification ([PaneReplyService]); null when it is not saved, or is disconnected (#630). */
    internal fun savedConnection(id: String): HostConnection? = saved.firstOrNull { it.id == id }?.let(::connectionOf)

    /**
     * Make the saved remote at [url] the one the workspace draws. One the user disconnected is not opened for that:
     * [connectOffer] asks instead (#630), so nothing is sent to it until the person connects it.
     */
    fun activate(url: String) {
        val remote = remoteWithUrl(saved, url)
        if (remote?.disconnected == true) {
            connectOffer = remote
            return
        }
        val before = activeRemote
        remotes.activate(url)
        // Another remote became the one drawn: the person went to it, and the place it shows is a visit when it shows (#634).
        if (activeRemote != before) places.visits.wentToRemote(hostKey(activeRemote?.url ?: url))
    }

    /** Move the saved remote [id] just before the row [before], or to the end for null (#317). No server is told. */
    fun moveRemote(id: String, before: String?) = remotes.move(id, before)

    /**
     * Save a remote on the phone and connect to it: a server found on the tailnet, a typed
     * URL or a scanned QR code. [route] is what its Advanced rows hold for an ssh login (#886),
     * kept on the phone before the remote's connection opens, as that dials by it (#887).
     * Returns the label of the saved remote that already has [url] (nothing changes, the route
     * it keeps included), else null. No server is told.
     */
    fun addRemote(label: String, url: String, route: SshRouteDraft = SshRouteDraft()): String? {
        // Kept first, and only for an address no saved remote has: the connection opens inside the add, with the pool
        // already given the kept route.
        if (remoteWithUrl(saved, url) == null) saveSshRoute(url, route)
        val taken = remotes.add(label, url)
        // It became the active remote: the person is at its place (#634).
        if (taken == null && activeRemote?.let { hostKey(it.url) == hostKey(url) } == true) places.visits.wentToRemote(hostKey(url))
        return taken
    }

    /**
     * Keep what the Advanced rows hold for the ssh login [url] (#886, [HostStore.saveSshRoute]) and give it to the
     * SSH pool, which keeps routes in memory and dials a login by the one it was last given (#887). A connection open
     * meanwhile goes on as it was; its next login takes the new route. Returns what the store does. Main thread.
     */
    fun saveSshRoute(url: String, draft: SshRouteDraft): Boolean {
        val kept = store.saveSshRoute(url, draft)
        if (kept) pushSshRoute(url)
        return kept
    }

    /** The remote just saved by an address form, while its first connection or login finishes. */
    var pairingRemoteId by mutableStateOf(prefs.getString("pairingRemoteId", null))
        private set

    fun pairRemote(label: String, url: String, route: SshRouteDraft = SshRouteDraft()): String? {
        val existing = addRemote(label, url, route)
        if (existing == null && !url.startsWith("/")) {
            setPairingRemote(remoteWithUrl(saved, url)?.id)
        }
        return existing
    }

    private fun setPairingRemote(id: String?) {
        pairingRemoteId = id
        prefs.edit().putString("pairingRemoteId", id).apply()
    }

    fun finishPairing() {
        setPairingRemote(null)
        tailnetLogin.done()
        tailnetLogin.cancel()
    }

    /**
     * The ssh remote Add Remote in Settings just saved, whose details (jump hosts, proxy) Settings offer next. It is kept here, in
     * memory, and not in the settings' page: saving the remote opens its first connection, whose screen takes the place of the
     * settings until it ends, and the settings are made again after it. It is of one remote, by its id, and of the opening of the
     * settings that added it ([AddedRemoteOffer.opening]).
     */
    var addedRemoteOffer by mutableStateOf<AddedRemoteOffer?>(null)
        private set

    /**
     * Add Remote in the settings opened as the [opening]th ([SettingsSession.generation]): saves the remote as [pairRemote] does and
     * makes the offer of its details when it is an ssh login. Every remote saved this way replaces the offer, an ssh login with its own
     * and any other address with none; an address that was saved already leaves it as it is. Gives the label of the remote that has the
     * address, else null.
     */
    fun addRemoteInSettings(label: String, url: String, route: SshRouteDraft, opening: Int): String? {
        val taken = pairRemote(label, url, route)
        if (taken == null) {
            addedRemoteOffer = if (isSshLocator(url)) remoteWithUrl(saved, url)?.let { AddedRemoteOffer(it.id, opening) } else null
        }
        return taken
    }

    fun clearAddedRemoteOffer() { addedRemoteOffer = null }

    /** Rename the saved remote [id] on this phone; a blank [label] changes nothing. No server is told. */
    fun renameRemote(id: String, label: String) = remotes.rename(id, label)

    /** Give the saved remote [id] the icon [icon] (its id) on this phone. No server is told. */
    fun setRemoteIcon(id: String, icon: String) = remotes.setIcon(id, icon)

    /**
     * Forget the remote [id]: it leaves the phone with its reconnect token and last session,
     * and its connection is destroyed. An ssh remote also forgets the host key trusted for its
     * computer when no other saved remote reaches it (#795), so the next login there shows the
     * key and waits for Trust again. No server is told.
     */
    fun removeRemote(id: String) {
        if (pairingRemoteId == id) finishPairing()
        val url = saved.firstOrNull { it.id == id }?.url
        if (id == addedRemoteOffer?.remoteId) clearAddedRemoteOffer()
        // Read before the remote goes, as its record goes with it (#886).
        val hops = if (url != null && isSshLocator(url)) sshHops(url) else emptyList()
        remotes.remove(id)
        Tailnet.quiet(remotes.saved)
        for (token in paneAlerts.postedTokens(id)) for (kind in PaneAlertKind.entries) notifications.cancel(token, kind)
        paneAlerts.removeRemote(id)
        rexServers.forget(id)
        // The remote left [saved] already, so a key kept there keeps this one's too: another remote's to the same
        // computer, and the jump host of another remote's route (#887), which goes on being logged in to for it.
        val forgotten = url?.let { forgottenHostPort(it, saved, ::sshHops) }
        if (url != null) ConnectionEnds.forget(url)
        if (url != null && isSshLocator(url)) {
            // After the connection: its core no longer dials. This frees a dial waiting on a
            // question. On a thread of its own: closing the connection and writing
            // host-endpoints.json (fsync) is disk and network work. Its route goes with the
            // remote, so the pool is told that too (#887).
            if (sshInitDone) Thread({ pushSshRoute(url); SshNative.forget(url) }, "ssh-forget").start()
            // Its saved password stays while a saved remote still uses its login: the login itself, or the jump host of a
            // saved remote's route, whose chain is asked for nothing the person answered for it already.
            sshQuestions.removed(url, hops, forgetPassword = forgetsSavedPassword(url, saved, ::sshHops))
            sshReconnectingSince.remove(url)
        }
        forgotten?.let(sshSecrets::forgetHostKey)
        // The jump hosts of its route that no saved remote reaches any more go with it as a remote of their own would
        // (#887, R74.11): the key of each computer nobody reaches any more, and the password of each hop login nobody
        // uses any more, even when another user's remote to the same computer keeps the computer's key.
        for (hop in hops) {
            forgottenHostPort(hop, saved, ::sshHops)?.let(sshSecrets::forgetHostKey)
            if (forgetsSavedPassword(hop, saved, ::sshHops)) sshQuestions.forgetPassword(hop)
        }
    }

    /**
     * The saved remote that is disconnected and was asked for (#630): its row was tapped, or the palette named it.
     * While it is set the offer to connect it is on screen ([io.github.yhzion.velo.ui.ConnectRemoteDialog]);
     * "Not now" clears it ([dismissConnectOffer]). Nothing is sent to the remote meanwhile.
     */
    var connectOffer by mutableStateOf<Remote?>(null)
        private set

    fun dismissConnectOffer() {
        connectOffer = null
    }

    /**
     * Close the connection of the saved remote [id] and keep it on this phone (#630): its row, its name and icon, its
     * reconnect token, its last session and what the phone remembers for its SSH login stay, and Velo sends nothing to
     * it until [connectRemote]. It asks nothing, as it loses nothing. An ssh remote's login under way goes with its
     * questions. Was it the remote the workspace draws, another one is, or the start screen shows. An unknown [id],
     * or a remote already disconnected, changes nothing: its login is not dropped a second time. No server is told.
     */
    fun disconnectRemote(id: String) {
        val remote = saved.firstOrNull { it.id == id && !it.disconnected } ?: return
        if (pairingRemoteId == id) finishPairing()
        if (connectOffer?.id == id) connectOffer = null
        remotes.disconnect(id)
        Tailnet.quiet(remotes.saved)
        if (isSshLocator(remote.url)) sshLoginClosed(remote.url)
        updateBackground()
    }

    /**
     * Open the saved remote [id] again after a Disconnect, with the token the phone kept for it (#630). It becomes
     * the remote the workspace draws when [makeActive] (the person chose Connect in the offer, or on the start
     * screen), or when no other remote is drawn. An unknown [id], or one that is not disconnected, changes nothing.
     * No server is told.
     */
    fun connectRemote(id: String, makeActive: Boolean = false) {
        if (connectOffer?.id == id) connectOffer = null
        val url = saved.firstOrNull { it.id == id }?.url ?: return
        val closing = sshClosing[url]
        if (closing != null) {
            // The pool is still dropping the login Disconnect closed (#630): the remote opens once that ended, so the
            // drop cannot reach the new login, and never before.
            closing += { connectRemote(id, makeActive) }
            return
        }
        remotes.connect(id, makeActive)
        Tailnet.quiet(remotes.saved)
        updateBackground()
    }

    /**
     * The connection of the ssh remote [url] was closed on purpose ([disconnectRemote]): the pool drops its login
     * under way, with the questions it asked, and its remembered socket, which the next login probes again. A list of
     * the pool's questions read before now is not that login's ([SshQuestions.disconnected]), and it installs no phone
     * key. What the phone remembers for the login stays: its trusted host key and a saved password.
     */
    private fun sshLoginClosed(url: String) {
        sshQuestions.disconnected(url, sshHops(url))
        sshReconnectingSince.remove(url)
        pollSshQuestions()
        // No pool ran when this remote's connection was made, so it holds no login of it.
        if (!sshInitDone) return
        // On a thread of its own: closing the pool's connection and writing host-endpoints.json (fsync) is disk and
        // network work. What waits for it runs on main once it ended.
        sshClosing.getOrPut(url) { mutableListOf() }
        Thread({
            try { SshNative.forget(url) } finally { main.post { sshClosing.remove(url)?.forEach { it() } } }
        }, "ssh-forget").start()
    }

    /**
     * What the phone remembers for the login of the ssh remote [url] ([io.github.yhzion.velo.ui.RemoteDetailsPanel]): the
     * host key trusted for its `host:port`, the pool's server socket and refusal, and whether a
     * password is saved. Null for a remote that is not an ssh login. Nothing is opened (no
     * Keystore work), but the pool is asked, or before it starts its file is read
     * ([rememberedFor]): call it off the main thread.
     */
    internal fun sshKept(url: String): SshKept? {
        val runs = sshInitDone
        return readSshKept(url, sshSecrets, poolRuns = runs) {
            rememberedFor(it, runs, pool = { login -> SshNative.remembered(login) }, file = { readEndpointsFile(sshDir) }, now = System.currentTimeMillis() / 1000)
        }
    }

    /**
     * Forget the host key trusted for the ssh remote [url]'s `host:port` (every login to it): the
     * next login shows the key and waits for the user's Trust, as for a host the phone never met.
     * The passwords saved for the logins to it go too (#29), so that login asks for the password.
     * A connection already logged in carries on. Prefs only: any thread.
     */
    fun forgetHostKey(url: String) = forgetTrustedHostKey(sshSecrets, url)

    /**
     * Forget the server socket the pool remembers for the ssh remote [url], and a refusal of its
     * forward: the next login probes again. The open connection stays. The pool writes
     * `host-endpoints.json` (fsync): call it off the main thread. 0, or the pool's error
     * ([SshNative.forgetSocket]); 0 when there is no pool yet, which forgets nothing (the SSH
     * details panel offers no Forget then: [SshKept.poolRuns]).
     */
    fun forgetServerSocket(url: String): Int {
        if (!isSshLocator(url) || !sshInitDone) return 0
        return SshNative.forgetSocket(url).also { if (it != 0) Log.w(SSH_LOG, "forget socket: $it") }
    }

    /** Forget the password saved for the ssh remote [url]: the next login that needs one asks for it. Main thread ([SshQuestions]). */
    fun forgetPassword(url: String) {
        if (isSshLocator(url)) sshQuestions.forgetPassword(url)
    }

    /** The notification of an SSH question was tapped: show the remote whose login waits ([SshQuestions.pending] holds the question). */
    internal fun openSshQuestion(target: String) {
        sshRemoteFor(target)?.let { activate(it.url) }
    }

    /** The app's node is starting and has run before: a first dial waits for it ([HostConnection]). */
    private fun nodeStarting() = Tailnet.state == TailnetState.Starting && settings.tailnetRan

    /**
     * Make the SSH pool, which keeps its server sockets in `files/ssh`, and give it the keys (the
     * phone key made on first use), on a thread of its own: the native library and the Keystore
     * stay off the main thread. It runs once, when the first ssh connection is made; a process
     * without ssh remotes never loads it. Meanwhile the ssh connections wait ([firstDialWaits]);
     * then they dial ([dialsWhenSshReady]). One that dials first anyway reads `ssh_not_ready`,
     * which the core retries. After an init that failed, the native side remembers it, and a dial
     * reads `ssh_unavailable` instead, which stops the core until Reconnect. A setup that throws
     * counts as failed too ([setUpSshPool]), and the app stays up.
     */
    private fun startSsh() {
        if (sshReady || sshStarting) return
        sshStarting = true
        Thread({
            val ok = setUpSsh()
            main.post {
                sshStarting = false
                sshReady = ok
                // The pool is made: every saved ssh remote's route is its own before one dials (#887).
                if (ok) for (remote in saved) if (isSshLocator(remote.url)) pushSshRoute(remote.url)
                // A failed setup does not hold the dials: the core says why it cannot connect.
                for (remote in saved) if (dialsWhenSshReady(remote.url, nodeStarting() && ok)) connectionOf(remote)?.dialIfWaiting()
                pollSshQuestions()
            }
        }, "ssh-setup").start()
    }

    /** [startSsh]'s thread: false when the pool could not be made. */
    private fun setUpSsh(): Boolean = setUpSshPool(
        init = {
            sshDir.mkdirs()
            SshNative.init(sshDir.path)
        },
        giveKeys = {
            sshInitDone = true
            sshKeys.give()
        },
        log = { Log.w(SSH_LOG, it) },
    )

    /**
     * The keys the pool offers changed ([SshKeyGiver]): each ssh remote stopped on `key_refused`
     * connects again, once ([reconnectsAfterKeysChange]); the key its host wants may be there now.
     * A remote whose Reconnect waits for the keys ([reconnect]) dials then instead. This is the
     * one way a stopped remote is redialled without a tap, and its failure is shown as the core's
     * own retries are, not as the answer to a tap ([HostConnection.reconnect], #292). Main thread.
     */
    private fun reconnectKeyRefused() {
        val conns = saved.mapNotNull(::ownConnection).distinct()
        val urls = reconnectsAfterKeysChange(conns.map { SshDialState(it.url, it.state.status, it.stoppedOn) }, sshKeys.waiting).toSet()
        for (conn in conns) if (conn.url in urls) conn.reconnect(byUser = false)
    }

    /**
     * The app came to the foreground (#801): a core that is waiting between two tries dials now, so
     * opening the app starts its tries over from the first gap as a new process's do, also while
     * [BackgroundConnection] kept the process, and its cores, alive. The core wakes only that wait:
     * a dial in progress, a connected remote, a login stopped on a failure retrying cannot fix, a
     * waiting SSH question and a stream's own wait are left as they are, and nothing is replaced or
     * cleared — a wake that comes while a dial is in progress is only remembered for the failure
     * that dial ends in ([HostConnection.wakeBetweenTries]). Main thread.
     */
    fun retryOnForeground() {
        for (conn in remotes.all) conn.wakeBetweenTries()
    }

    /** Wake only a core in retry backoff. A first dial, an SSH question or a stopped login has no wait to shorten. */
    private fun retryAfterNetworkReturn() {
        // The node that is not connected counts its 15 seconds from the network's return (#788).
        Tailnet.networkReturned()
        for (conn in remotes.all) {
            if (!conn.retryOnNetworkReturn || conn.url in sshQuestions.needsAnswer.value || conn.url in sshKeys.waiting) continue
            conn.reconnect(byUser = false)
        }
    }

    /**
     * The user's Reconnect of [conn] (the rail, the empty pane area, the palette). An ssh login
     * while a key the Keystore could not open is left out first gives the pool the keys again,
     * then dials ([SshKeyGiver.reconnect]): a key that opens now goes with this login. Main thread.
     */
    fun reconnect(conn: HostConnection) {
        if (isSshLocator(conn.url)) sshKeys.reconnect(conn.url) { conn.reconnect() } else conn.reconnect()
    }

    private fun sshConnection(target: String): HostConnection? =
        saved.firstOrNull { hostKey(it.url) == hostKey(target) }?.let(::connectionOf)

    /** The connection of the first saved remote not disconnected that is reached through the jump host [target] (#887). */
    private fun routedConnection(target: String): HostConnection? = routedThrough(target).firstNotNullOfOrNull(::connectionOf)

    /** The saved remote a login's question is for ([remoteOfLogin]): its own, or for a jump host, one reached through it, a remote with a connection open first (#887). */
    private fun sshRemoteFor(target: String): Remote? = remoteOfLogin(target, saved, ::sshHops) { ownConnection(it) != null }

    private fun postSshNotice(target: String) {
        sshRemoteFor(target)?.let { sshNotices.post(target, it.label) }
    }

    /** The jump hosts of the ssh remote [url]'s kept route (#887), as the pool names a login: none for a remote reached by its own address. */
    private fun sshHops(url: String): List<String> = store.sshRoute(url)?.jumps.orEmpty().mapNotNull { checkJump(it).url }

    /** The saved remotes whose kept route reaches them through the jump host [hop] (#887), in the order saved. */
    private fun routedThrough(hop: String): List<Remote> = saved.filter { remote -> sshHops(remote.url).any { hostKey(it) == hostKey(hop) } }

    /**
     * The saved remotes, by URL, with a connection open, whose login needs the login [target]'s (#887): the remote at that
     * address, and those reached through it as a jump host. The pool logs in to a jump host for them, and that login is theirs.
     */
    private fun needing(target: String): List<String> {
        val key = hostKey(target)
        return saved.filter { remote -> ownConnection(remote) != null && (hostKey(remote.url) == key || sshHops(remote.url).any { hostKey(it) == key }) }
            .map { it.url }
    }

    /**
     * Hand the pool the route kept for the ssh login [locator], as the store keeps it ([HostStore.sshRouteJson]; ""
     * where nothing is kept: the login by its own address). The pool keeps routes in memory only, and dials a login by
     * the route it was last given (#887): so a route kept, changed or gone is given at once ([saveSshRoute],
     * [removeRemote]), and the pool is given every saved remote's as it is made ([startSsh]), which covers all that
     * was kept while there was no pool. Nothing is written; any thread.
     */
    private fun pushSshRoute(locator: String) {
        if (!sshInitDone) return
        val json = store.sshRouteJson(locator).orEmpty()
        SshNative.setRoute(locator, json)
    }

    private fun sshStatusChanged(conn: HostConnection) {
        if (!isSshLocator(conn.url)) return
        // A try the backoff planned while the phone slept (the handler's clock stops then).
        sshKeys.tryIfDue()
        val since = reconnectingSince(sshReconnectingSince[conn.url], conn.state.status, SystemClock.elapsedRealtime())
        if (since == null) sshReconnectingSince.remove(conn.url) else sshReconnectingSince[conn.url] = since
        // Through its jump hosts, it logged in to each on the way (#887): a failure at one is no longer what stopped it.
        if (conn.connected) {
            ConnectionEnds.reached(conn.url)
            sshQuestions.connected(conn.url, sshHops(conn.url))
        }
        pollSshQuestions()
    }

    /** The delay the next read of the pool's questions was scheduled with; null when none is. */
    private var sshPollDelay: Long? = null
    private val sshPoll = object : Runnable {
        override fun run() {
            // One read after the last reason to poll ends: a question the pool dropped leaves the screen.
            sshQuestionReader.poll()
            val next = sshPollMs()
            sshPollDelay = next
            if (next != null) main.postDelayed(this, next)
        }
    }

    private fun sshPollMs(): Long? = if (!sshReady) null else questionPollMs(
        saved.mapNotNull { remote ->
            ownConnection(remote)?.let { conn ->
                SshDialState(conn.url, conn.state.status, conn.stoppedOn, conn.waitingToDial, sshReconnectingSince[conn.url])
            }
        }.distinct(),
        sshQuestions.asking,
        SystemClock.elapsedRealtime(),
    )

    /**
     * Read the pool's questions as often as [questionPollMs] says: often while an ssh remote
     * dials or a question waits, seldom while they only retry, not at all otherwise. A reason to
     * read sooner than the read already scheduled reads now. The read itself runs off the main
     * thread ([SshQuestionReader]).
     */
    private fun pollSshQuestions() {
        val wanted = sshPollMs() ?: return
        val scheduled = sshPollDelay
        if (scheduled != null && scheduled <= wanted) return
        main.removeCallbacks(sshPoll)
        sshPollDelay = wanted
        main.post(sshPoll)
    }

    internal fun inheritPaneAlerts(remote: Remote, target: PaneAddress, label: String, inherit: Boolean) {
        val conn = connectionOf(remote) ?: return
        if (remote !in saved || !target.isPresent(conn.state)) return
        if (inherit) {
            paneAlerts.find(remote.id, target)?.let { sub ->
                for (kind in PaneAlertKind.entries) if (!settings.posts(kind)) notifications.cancel(sub.token, kind)
            }
            paneAlerts.inherit(remote.id, target)
        } else paneAlerts.customize(remote.id, target, label, settings::posts)
    }

    internal fun setPaneAlert(remote: Remote, target: PaneAddress, label: String, kind: PaneAlertKind, on: Boolean) {
        val conn = connectionOf(remote) ?: return
        if (remote !in saved || !target.isPresent(conn.state)) return
        val old = paneAlerts.find(remote.id, target)
        paneAlerts.set(remote.id, target, label, kind, on)
        if (!on && old != null) notifications.cancel(old.token, kind)
    }

    /**
     * The panes [visible] of [remote] are on screen, so what their notifications said is seen:
     * they leave the shade, and the launcher's badge counts only what is still unseen. Only
     * notifications Android still shows are cancelled, so a pane on screen costs nothing.
     */
    internal fun clearSeenNotifications(remote: Remote, visible: Set<PaneAddress>) {
        val posted = notifications.activeTokens()
        if (posted.isEmpty()) return
        for (target in visible) for (token in paneAlerts.tokensFor(remote.id, target))
            if (token in posted) for (kind in PaneAlertKind.entries) notifications.cancel(token, kind)
    }

    // Terminal metrics are global. The interface appearance never goes to a core.
    fun setting(key: String, value: Any) = remotes.all.forEach { it.setting(key, value) }

    /** Switches the rasterizer to the chosen font, then has every core redraw with its line height. */
    fun pushFont() {
        val font = settings.font
        if (rasterizer.font != font) {
            rasterizer.font = font
            prefetchFonts(rasterizer) { font.assets }
        }
        rasterizer.setStyleFaces(settings.styleFaces)
        // setFont in every native pane invalidates its glyphs even when the regular metrics are identical.
        remotes.all.forEach { it.pushLineHeight() }
    }

    /** The pane style changed the padding: every core fits its panes to it ([HostConnection.pushDisplay]). */
    fun pushDisplay() = remotes.all.forEach { it.pushDisplay() }

    /**
     * The activity's configuration changed. The manifest has the activity handle a `density`
     * change (Display size) itself, so nothing is made again: a new display size or font scale
     * reaches the terminals here. Each core draws its text and pane margins at the new scale.
     */
    fun displayChanged(resources: Resources) {
        val scale = pxPerSp(resources)
        val density = resources.displayMetrics.density
        if (scale == env.pxPerSp && density == env.density) return
        env.pxPerSp = scale
        env.density = density
        pushDisplay()
    }

    private fun pxPerSp(resources: Resources) = resources.displayMetrics.density * resources.configuration.fontScale

    fun destroy() {
        destroyed = true
        background.update(enabled = false, foreground = false, remotes = 0)
        rexServers.close()
        Tailnet.removeStateListener(onTailnetState)
        // Queued after their registrations, so they take back what was registered even when that still waited.
        SystemCalls.submit { resolver.unregisterContentObserver(deviceNameObserver) }
        SystemCalls.submit { resolver.unregisterContentObserver(animatorObserver) }
        defaultNetwork.close()
        main.removeCallbacks(sshPoll)
        // No key try of this controller runs later: the next one's pool gets its own keys.
        // No remote is opened again by a cleanup of this controller: what waited for it is dropped with the controller.
        sshClosing.clear()
        sshKeys.close()
        // Nor a read of its questions, and no list it read is given later.
        sshQuestionReader.close()
        sshReads.shutdown()
        sshPollDelay = null
        remotes.destroy()
        notifications.release()
        keySounds.release()
    }

    /** Another network: every remote dials again, except one stopped until the user's Reconnect ([HostConnection.redial]). */
    private fun reconnectAll() = remotes.all.forEach { it.redial() }

    private companion object {
        /** The app's preferences file: [Settings], [HostStore] and the saved remotes. */
        const val PREFS = "velo"
        const val SSH_LOG = "velo.ssh"
    }
}

/**
 * [AppController]'s pool setup, on its own thread: [init] makes the pool (0, else an errno),
 * then [giveKeys] gives it the keys. False when the pool could not be made: [init] failed or
 * threw anything (not only a library that cannot load), which is logged, never let out of the
 * thread (that would end the app). Keys that cannot be given leave the pool made: logins then
 * ask for a password. Logs only class names and return codes.
 */
internal fun setUpSshPool(init: () -> Int, giveKeys: () -> Unit, log: (String) -> Unit): Boolean {
    val rc = try {
        init()
    } catch (e: Exception) {
        log("init: ${e.javaClass.simpleName}")
        return false
    } catch (e: LinkageError) {
        log("init: ${e.javaClass.simpleName}")
        return false
    }
    if (rc != 0) {
        log("init: $rc")
        return false
    }
    try {
        giveKeys()
    } catch (e: Exception) {
        log("keys: ${e.javaClass.simpleName}")
    } catch (e: LinkageError) {
        log("keys: ${e.javaClass.simpleName}")
    }
    return true
}

/** How long the keys wait after a giving left a key out ([SshKeyGiver]), by the givings in a row that did. */
private val KEY_RETRY_MS = longArrayOf(30_000, 120_000, 300_000, 600_000)

/**
 * How long after the [tries]th giving in a row that left a key out ([SshSecrets.keysMissing])
 * the pool gets the keys again: 30 s, 2 min, 5 min, then every 10 min.
 */
internal fun keyRetryDelayMs(tries: Int): Long = KEY_RETRY_MS[(tries - 1).coerceIn(0, KEY_RETRY_MS.lastIndex)]

/**
 * The ssh remotes to connect again when the keys the pool offers changed: those stopped on
 * `key_refused`, whose host may take a key the pool has now, except those [waiting] for the keys
 * before the user's Reconnect dials them ([SshKeyGiver.reconnect]). [SshKeyGiver] asks once per
 * change, so a remote whose host refuses the keys again stays stopped until the next change or
 * the user's Reconnect.
 */
internal fun reconnectsAfterKeysChange(remotes: List<SshDialState>, waiting: Set<String> = emptySet()): List<String> =
    remotes.filter { isSshLocator(it.url) && it.stoppedOn == "key_refused" && it.url !in waiting }.map { it.url }

/**
 * The `host:port` whose trusted host key the removal of the ssh remote [url] forgets (#795), or null
 * when the key stays. The key is kept by `host:port` and shared by every login to that computer, so
 * it goes only with the last saved remote that would land there (Rex R74.11): while [saved] holds
 * another remote to it, the next login must not ask to trust the key again. A remote reached
 * through it lands there too: while another saved remote's route names it as a jump host ([hopsOf]
 * names a remote's jump hosts as the pool names a login; #887), the chains through it go on using
 * the key, and the password saved for that login. [url] is no ssh login, or one whose `host:port`
 * no question names ([sshHostPort]), nothing is forgotten either: no key is kept under a name the
 * app cannot compute.
 */
internal fun forgottenHostPort(url: String, saved: List<Remote>, hopsOf: (url: String) -> List<String> = { emptyList() }): String? {
    val hostPort = sshHostPort(url) ?: return null
    fun reaches(login: String): Boolean = sshHostPort(if (login.startsWith("ssh://", ignoreCase = true)) login else "ssh://$login") == hostPort
    return hostPort.takeIf { saved.none { remote -> reaches(remote.url) || hopsOf(remote.url).any(::reaches) } }
}

/**
 * Whether removing the ssh remote [url] forgets the password saved for its login. It is kept only while a saved
 * remote still uses that login: the login itself ([saved] holds it), or a jump host of a saved remote's route
 * ([hopsOf] names a remote's jump hosts as the pool names a login; #887), whose chains through it go on using the
 * password. A password is saved per login, user included: a remote of the same computer under another name is another
 * login, and keeps the key of that computer ([forgottenHostPort]), not this password.
 */
internal fun forgetsSavedPassword(url: String, saved: List<Remote>, hopsOf: (url: String) -> List<String>): Boolean {
    val login = hostKey(url)
    return saved.none { remote -> hostKey(remote.url) == login || hopsOf(remote.url).any { hostKey(it) == login } }
}

/** The main thread's queue as [SshKeyGiver] uses it ([Handler] in the app; the JVM tests run their own). */
internal interface MainQueue {
    fun post(r: Runnable)
    fun postDelayed(r: Runnable, ms: Long)
    fun remove(r: Runnable)
}

/**
 * Gives the SSH pool the keys to offer, in order ([SshSecrets.identityPems] to [setIdentities],
 * [SshNative.setIdentities] in the app): Keystore work, so never on the main thread. Under the
 * secrets' lock: a key imported meanwhile reaches the pool after this list, not before.
 *
 * Keys the Keystore could not open now ([SshSecrets.keysMissing]) are given again after
 * [keyRetryDelayMs], not on every dial: the try is planned on [main] and due on [clock]
 * (`elapsedRealtime`, which runs on in deep sleep, when the handler's clock stops), so a dial
 * after the due time tries at once ([tryIfDue]). The user's Reconnect gives the keys first
 * ([reconnect]). A change of the keys gives them too, without counting as a try of the backoff
 * ([giveChanged]). [changed] runs on [main] when the pool took keys other than those it had: an
 * import, a remove, a replace, or a key that opened at last (the first keys are a change from
 * none). A giving the pool refused (the keys stay as they were) is no change.
 *
 * [close] (the controller is destroyed) stops it for good: no try, change or dial of it runs
 * later, and no list it read reaches the pool, which is one per process and may already belong
 * to the next controller. Nothing of a key stays here but a digest of the list; [log] gets codes
 * and class names only.
 */
internal class SshKeyGiver(
    private val secrets: SshSecrets,
    private val setIdentities: (Array<String>) -> Int,
    private val main: MainQueue,
    private val background: (Runnable) -> Unit,
    private val clock: () -> Long,
    private val changed: () -> Unit,
    private val log: (String) -> Unit,
) {
    /** [close] was called: nothing of this giver runs any more. */
    @Volatile var closed = false
        private set
    /** The pool got keys from this giver once ([give] ran after the pool's init). */
    @Volatile private var started = false
    /** When the planned try is due, on [clock]; null when none is. */
    @Volatile private var dueAt: Long? = null
    /** The givings in a row that left a key out. Under the secrets' lock. */
    private var tries = 0
    /** The digest of the keys the pool has ([digestOf]). Under the secrets' lock. */
    private var given = digestOf(emptyList())
    /** The planned try, posted on [main]. */
    private val retry = Runnable { tryIfDue() }

    /** The remotes whose user's Reconnect waits for the keys ([reconnect]). Main thread. */
    val waiting: Set<String> get() = waitingFor
    private val waitingFor = HashSet<String>()

    /** The pool lacks a key the Keystore could not open when it last got the keys. */
    val keysMissing: Boolean get() = started && !closed && secrets.keysMissing

    /**
     * The keys changed (an import, a remove, a replace): the pool gets them now. That is no try of
     * the backoff (#292: three imports while a key was missing put the next try 10 min away). While
     * a key is still missing the planned try stays where it is; a change that finds one missing for
     * the first time plans the first try.
     */
    fun giveChanged() = give(aTry = false)

    /** The pool gets the keys, as a try of the backoff: the pool's setup, the planned try, the user's Reconnect. */
    fun give() = give(aTry = true)

    private fun give(aTry: Boolean) {
        if (closed) return
        synchronized(secrets) {
            if (closed) return
            started = true
            val taken = try {
                val pems = secrets.identityPems()
                // The pool is the process's: a giver closed meanwhile does not set it.
                val rc = synchronized(POOL) { if (closed) return else setIdentities(pems.toTypedArray()) }
                identitiesLog(rc)?.let(log)
                // A key left out (1000+N) leaves the others set; any other failure, the keys as they were.
                if (rc == 0 || rc > SSH_KEY_LEFT_OUT) digestOf(pems) else null
            } catch (e: Exception) {
                // Keystore or key trouble: logins go without the keys and ask for a password.
                log("keys: ${e.javaClass.simpleName}")
                null
            } catch (e: LinkageError) {
                log("keys: ${e.javaClass.simpleName}")
                null
            }
            // What the backoff plans now ([replan] false: the planned try stays as it is).
            val replan: Boolean
            val delay: Long?
            if (!secrets.keysMissing) {
                tries = 0
                delay = null
                replan = true
            } else if (aTry || tries == 0 || dueAt == null) {
                // A try counts; so does the first giving that finds a key missing. A change of the
                // keys while the planned try is already on its way (no due time) plans one again.
                if (aTry || tries == 0) tries++
                delay = keyRetryDelayMs(tries)
                replan = true
            } else {
                delay = null
                replan = false
            }
            if (replan) dueAt = delay?.let { clock() + it }
            val change = taken != null && !taken.contentEquals(given)
            if (taken != null) given = taken
            // Posted under the lock, so in the order of the givings.
            main.post {
                if (closed) return@post
                if (replan) {
                    main.remove(retry)
                    if (delay != null) main.postDelayed(retry, delay)
                }
                if (change) changed()
            }
        }
    }

    /**
     * The planned try, if it is due on [clock]: on [background]. Main thread: the planned try
     * itself, and every status change of an ssh remote (a dial after a deep sleep, when the
     * planned try did not run in time). A try already made moved the due time on.
     */
    fun tryIfDue() {
        val due = dueAt ?: return
        if (closed || clock() < due) return
        dueAt = null
        background(Runnable { give() })
    }

    /**
     * The user's Reconnect of the ssh remote [url] ([dial]): while a key is missing, the pool
     * gets the keys first, on [background], and [dial] runs on [main] after them (a dial first
     * would log in without the key). The key change does not dial it as well ([waiting]).
     * Otherwise [dial] runs at once. However the giving ends, the remote stops waiting and its
     * dial runs: a login without the keys asks for a password. Main thread.
     */
    fun reconnect(url: String, dial: () -> Unit) {
        // A tap while the keys are on their way: that giving and dial serve it (one try counted, one
        // dial). Asked first: another giving may have opened the missing key meanwhile, and the
        // tap would dial at once, with the dial that waits still to come (#292).
        if (url in waitingFor) return
        if (!keysMissing) return dial()
        waitingFor += url
        background(Runnable {
            try {
                give()
            } finally {
                // Also when the giving threw (only an Error leaves it): a remote left in the
                // waiting set would ignore every later Reconnect (#292).
                main.post {
                    waitingFor -= url
                    if (!closed) dial()
                }
            }
        })
    }

    /** Stop for good ([AppController.destroy]); main thread. */
    fun close() {
        closed = true
        dueAt = null
        main.remove(retry)
    }

    private companion object {
        /** One pool per process: two givers (one closing) never set it at once. */
        val POOL = Any()
    }
}

/** A SHA-256 of the keys [pems] in their order: it tells one list from another and keeps nothing of a key. */
private fun digestOf(pems: List<String>): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    for (pem in pems) {
        val bytes = pem.toByteArray(Charsets.UTF_8)
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
        bytes.fill(0)
    }
    return digest.digest()
}

/** The panes to watch of one session: only its id and, once its tabs are known, each tab's id and terminal blocks. */
internal data class SessionPanes(val id: String, val tabsKnown: Boolean, val tabs: List<Pair<String, List<String>>>)

/** The panes to watch of a remote's sessions. Titles and reports change many times a second; this does not. */
internal data class PaneStructure(val sessions: List<SessionPanes>)

/** The panes a remote's session list watches, as the structure alone says them, so a title change does not rebuild them. */
internal fun paneStructure(sessions: List<SessionInfo>): PaneStructure =
    PaneStructure(sessions.map { s -> SessionPanes(s.id, s.tabs != null, s.tabs.orEmpty().map { t -> t.id to t.terminalBlocks }) })

/** Per connection. Only sessions with unknown tabs may borrow names and addresses from an older state. */
internal class PaneAlertTargets(private val remoteId: String, private val store: PaneAlertStore) {
    private var structure: PaneStructure? = null
    private var latestSessions = emptyList<SessionInfo>()
    private data class TabName(val session: String, val title: String)
    private val remembered = mutableMapOf<PaneAddress, TabName>()

    /** Null means the watch list need not be updated. A title-only update still replaces the last known names. */
    fun update(sessions: List<SessionInfo>): Set<PaneAddress>? {
        val previous = latestSessions
        latestSessions = sessions
        if (sessions === previous && structure != null) return null
        val next = paneStructure(sessions)
        if (structure == next) return null
        structure = next

        val unknown = sessions.filter { it.tabs == null }.mapTo(mutableSetOf()) { it.id }
        remembered.keys.removeAll { it.session !in unknown }
        for (session in previous) {
            if (session.id !in unknown) continue
            for (tab in session.tabs.orEmpty()) {
                if (tab.terminalBlocks.isEmpty()) continue
                val name = TabName(session.label, tab.displayName(session.id))
                for (block in tab.terminalBlocks) remembered[PaneAddress(session.id, tab.id, block)] = name
            }
        }
        val targets = buildSet {
            addAll(remembered.keys)
            for (session in sessions) for (tab in session.tabs.orEmpty()) {
                for (block in tab.terminalBlocks) add(PaneAddress(session.id, tab.id, block))
            }
            store.forRemote(remoteId).mapTo(this) { it.target }
        }
        store.retainTargets(remoteId, targets)
        return targets
    }

    fun receive(remoteLabel: String, sessions: List<SessionInfo>, report: PaneReport): List<PaneAlert> {
        val label = label(remoteLabel, sessions, report.target)
        // The core can resolve a terminal report before Android receives the same view.
        val activityLabel = label ?: remoteLabel.takeIf { report.terminal != null }
        val alerts = store.receive(remoteId, report, activityLabel)
        // A batch belongs to one pane. Explicit subscriptions keep their saved label in the store,
        // but their notifications, like automatic ones, should show the current location.
        return if (label != null && alerts.isNotEmpty() && alerts.first().location != label) {
            alerts.map { it.copy(location = label) }
        } else alerts
    }

    private fun label(remote: String, sessions: List<SessionInfo>, target: PaneAddress): String? {
        val session = sessions.firstOrNull { it.id == target.session } ?: return null
        val tabs = session.tabs
        val name = if (tabs == null) remembered[target] ?: return null else {
            val tab = tabs.firstOrNull { it.id == target.window } ?: return null
            if (target.block !in tab.terminalBlocks) return null
            TabName(session.label, tab.displayName(session.id))
        }
        return listOf(remote, session.label.ifBlank { name.session }, name.title).filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/**
 * The details of the ssh remote [remoteId] that Add Remote in the settings opened as the [opening]th ([SettingsSession.generation]) just
 * saved, which Settings offer where it was added ([AppController.addedRemoteOffer]). Only the settings of that opening are made again at
 * it: a link that came after it is the newer request.
 */
class AddedRemoteOffer(val remoteId: String, val opening: Int)
