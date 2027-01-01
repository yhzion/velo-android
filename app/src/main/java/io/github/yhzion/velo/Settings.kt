package io.github.yhzion.velo

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.yhzion.velo.ui.BoldBright
import io.github.yhzion.velo.ui.CapsuleCorner
import io.github.yhzion.velo.ui.ConfirmClose
import io.github.yhzion.velo.ui.CursorStyle
import io.github.yhzion.velo.ui.FUNCTION_KEY_CODES
import io.github.yhzion.velo.ui.Folds
import io.github.yhzion.velo.ui.JoystickDelay
import io.github.yhzion.velo.ui.JoystickInterval
import io.github.yhzion.velo.ui.JoystickTiming
import io.github.yhzion.velo.ui.KeyFeelPreset
import io.github.yhzion.velo.ui.LastTabClose
import io.github.yhzion.velo.ui.OverviewLayout
import io.github.yhzion.velo.ui.RailPosition
import io.github.yhzion.velo.ui.RailSwitchAction
import io.github.yhzion.velo.ui.SidebarActivity
import io.github.yhzion.velo.ui.SidebarFolds
import io.github.yhzion.velo.ui.TapKey
import io.github.yhzion.velo.ui.UndoCloseLasts
import io.github.yhzion.velo.ui.icon.ShellIconTheme
import io.github.yhzion.velo.ui.icon.TabIconColorMode
import io.github.yhzion.velo.ui.readKeyOrder
import io.github.yhzion.velo.ui.theme.UiSize
import kotlin.math.abs
import kotlinx.serialization.json.Json

/** Client-local appearance and keyboard settings, global to every host, persisted in private SharedPreferences. */
class Settings internal constructor(
    private val prefs: SharedPreferences,
    internal val tailnetControl: TailnetControlSettings,
    findFont: (String?) -> TerminalFont?,
) {
    constructor(prefs: SharedPreferences, findFont: (String?) -> TerminalFont? = { TerminalFont.bundledFor(it) }) :
        this(prefs, TailnetControlSettings(prefs), findFont)

    internal var terminalPalettes by mutableStateOf(TerminalPalettes.read(prefs))
        private set

    internal fun saveTerminalPalette(palette: TerminalPalette, editing: TerminalPalette? = null) =
        changePalettes(terminalPalettes.saving(palette, editing))

    internal fun applyTerminalPalette(slot: PaletteSlot, palette: TerminalPalette) =
        changePalettes(terminalPalettes.applying(slot, palette))

    internal fun undoTerminalPalette(slot: PaletteSlot) = changePalettes(terminalPalettes.undoing(slot))

    internal fun renameTerminalPalette(palette: TerminalPalette, name: String) =
        changePalettes(terminalPalettes.renaming(palette, name))

    internal fun deleteTerminalPalette(palette: TerminalPalette) =
        changePalettes(terminalPalettes.deleting(palette))

    internal fun restoreTerminalPalette(palette: TerminalPalette, index: Int) =
        changePalettes(terminalPalettes.restoring(palette, index))

    private fun changePalettes(next: TerminalPalettes?): Boolean {
        if (next == null || !next.write(prefs)) return false
        terminalPalettes = next
        return true
    }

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
    /**
     * The folder a session made on this phone starts in (Terminal → New Sessions → Default folder, #1335), on every remote:
     * "" until the person types one, which leaves it to the server. Each core hears it (`setting{newSessionFolder}`).
     */
    var newSessionFolder by mutableStateOf(prefs.getString("newSessionFolder", "")!!)
        private set
    /** How large the app's own controls and text are; the terminal's text has [fontSize]. */
    var uiSize by mutableStateOf(UiSize.parse(prefs.getString("uiSize", null)))
        private set
    /** The local choice, independent of the system's current appearance and terminal colors. */
    internal val appColorScheme get() = AppColorScheme.read(prefs)
    internal val savedAppColorScheme get() = AppColorScheme.savedChoice(prefs)
    /**
     * Tint with theme (Interface › Appearance, #1115): the workspace and Settings use the current appearance's
     * terminal look. It is on unless the person saved a choice to turn it off.
     */
    var tintWithTheme by mutableStateOf(prefs.getBoolean("tintWithTheme", true))
        private set
    /** Program icons belong to this installation. They never change a remote's settings. */
    var tabIconColorMode by mutableStateOf(TabIconColorMode.parse(prefs.getString("tabIconColorMode", null)))
        private set
    var shellIconTheme by mutableStateOf(ShellIconTheme.parse(prefs.getString("shellIconTheme", null)))
        private set
    /** How the tab overview lays its cards out (Interface → Overview); phone only, not sent with `app.setting`. */
    var overviewLayout by mutableStateOf(OverviewLayout.parse(prefs.getString("overviewLayout", null)))
        private set
    /** Whether the tab overview shows the New Tab card (Interface → Overview); phone only, not sent with `app.setting`. */
    var overviewNewTabCard by mutableStateOf(prefs.getBoolean("overviewNewTabCard", false))
        private set
    /** Whether the tab overview shows the New Session chip (Interface → Overview); phone only, not sent with `app.setting`. */
    var overviewNewSessionChip by mutableStateOf(prefs.getBoolean("overviewNewSessionChip", false))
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
    /** Whether a close asks first (Interface → Closing → Confirm before closing, #1333); phone only, not sent with `app.setting`. */
    var confirmClose by mutableStateOf(ConfirmClose.parse(prefs.getString("confirmClose", null)))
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
    // Leave the retired paneHighlight and paneHighlightCustom preferences untouched for older versions.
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
    /**
     * Programs on a remote may play sound on this phone: while Velo is on screen the phone is the remote's Rex
     * Speaker, and Velo asks before it plays (Settings → Remote Hosts → Permissions, #1289). Off until the person
     * turns it on. The phone alone decides it, so no core hears it.
     */
    var offerSpeaker by mutableStateOf(prefs.getBoolean("offerSpeaker", false))
        private set
    fun saveOfferSpeaker(on: Boolean) {
        offerSpeaker = on
        if (!on) speakerDeclined.clear()
        prefs.edit().putBoolean("offerSpeaker", on).apply()
    }
    /**
     * The ids of the sessions in which the person answered no to a program's sound. Velo does not ask there again until
     * they start the speaker by hand in that session, or turn the switch off, which forgets every no. It is here so
     * that a no outlives the workspace it was given in, and it is not saved: it holds while Velo runs. Rex never uses
     * a session's id again, so the sessions of all remotes share one set.
     */
    internal val speakerDeclined: MutableSet<String> = mutableSetOf()
    /**
     * Programs on a remote may use this phone's microphone: while Velo is on screen the phone is the remote's Rex
     * Microphone, and Velo asks before it sends what the microphone hears (Settings → Remote Hosts → Permissions,
     * #1289). Off until the person turns it on. The phone alone decides it, so no core hears it.
     */
    var offerMicrophone by mutableStateOf(prefs.getBoolean("offerMicrophone", false))
        private set
    fun saveOfferMicrophone(on: Boolean) {
        offerMicrophone = on
        if (!on) microphoneDeclined.clear()
        prefs.edit().putBoolean("offerMicrophone", on).apply()
    }
    /** The ids of the sessions in which the person answered no to sending the microphone, kept as [speakerDeclined]. */
    internal val microphoneDeclined: MutableSet<String> = mutableSetOf()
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
    var fullScreenKeyboard by mutableStateOf(prefs.getBoolean("fullScreenKeyboard", false))
        private set
    var fourFingerFullScreen by mutableStateOf(prefs.getBoolean("fourFingerFullScreen", true))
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
    internal val sidebarActivity = SidebarActivity(prefs.getBoolean("sidebarActivity", false)) { on ->
        prefs.edit().putBoolean("sidebarActivity", on).apply()
    }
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
    /** [path] without the spaces a keyboard leaves around it: a server finds no folder by a path that ends in one. */
    fun saveNewSessionFolder(path: String) {
        newSessionFolder = path.trim()
        prefs.edit().putString("newSessionFolder", newSessionFolder).apply()
    }
    fun saveTabIconColorMode(value: TabIconColorMode) {
        tabIconColorMode = value
        prefs.edit().putString("tabIconColorMode", value.saved).apply()
    }
    fun saveShellIconTheme(value: ShellIconTheme) {
        shellIconTheme = value
        prefs.edit().putString("shellIconTheme", value.saved).apply()
    }
    fun saveUiSize(v: UiSize) { uiSize = v; prefs.edit().putString("uiSize", v.saved).apply() }
    /** Commits synchronously. On failure the previous choice remains in effect. */
    internal fun saveAppColorScheme(value: AppColorScheme): Boolean = AppColorScheme.save(prefs, value)
    fun saveTintWithTheme(on: Boolean) { tintWithTheme = on; prefs.edit().putBoolean("tintWithTheme", on).apply() }
    fun saveOverviewLayout(v: OverviewLayout) { overviewLayout = v; prefs.edit().putString("overviewLayout", v.saved).apply() }
    fun saveOverviewNewTabCard(on: Boolean) { overviewNewTabCard = on; prefs.edit().putBoolean("overviewNewTabCard", on).apply() }
    fun saveOverviewNewSessionChip(on: Boolean) { overviewNewSessionChip = on; prefs.edit().putBoolean("overviewNewSessionChip", on).apply() }
    fun saveLastTabClose(v: LastTabClose) { lastTabClose = v; prefs.edit().putString("lastTabClose", v.saved).apply() }
    fun saveUndoCloseLasts(v: UndoCloseLasts) { undoCloseLasts = v; prefs.edit().putString("undoCloseLasts", v.saved).apply() }
    fun saveConfirmClose(v: ConfirmClose) { confirmClose = v; prefs.edit().putString("confirmClose", v.saved).apply() }
    fun saveAutoBalanceSplits(on: Boolean) { autoBalanceSplits = on; prefs.edit().putBoolean("autoBalanceSplits", on).apply() }
    fun saveRailPosition(v: RailPosition) { railPosition = v; prefs.edit().putString("railPosition", v.saved).apply() }
    fun saveRailSwitchAction(v: RailSwitchAction) { railSwitchAction = v; prefs.edit().putString("railSwitchAction", v.saved).apply() }
    fun saveRailOnLeft(v: Boolean) { railOnLeft = v; prefs.edit().putBoolean("railOnLeft", v).apply() }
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
    fun saveFullScreenKeyboard(v: Boolean) { fullScreenKeyboard = v; prefs.edit().putBoolean("fullScreenKeyboard", v).apply() }
    fun saveFourFingerFullScreen(v: Boolean) { fourFingerFullScreen = v; prefs.edit().putBoolean("fourFingerFullScreen", v).apply() }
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
