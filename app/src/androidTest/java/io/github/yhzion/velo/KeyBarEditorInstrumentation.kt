package io.github.yhzion.velo

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import io.github.yhzion.velo.ui.KeyBarLayout
import io.github.yhzion.velo.ui.KeyStroke
import io.github.yhzion.velo.ui.KeyboardSettings
import io.github.yhzion.velo.ui.SettingsLevel
import io.github.yhzion.velo.ui.LocalSettingsOpen
import io.github.yhzion.velo.ui.SettingsOpen
import io.github.yhzion.velo.ui.SilenceNote
import io.github.yhzion.velo.ui.StartPreviewActivity
import io.github.yhzion.velo.ui.TryHint
import io.github.yhzion.velo.ui.TypingSounds
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme

/**
 * What a screen reader is given by the key bar's editors in Settings › Keyboard (#382, #383, #393), read on a device
 * with no screen reader on and no sound: the page is drawn with the core's rules in a debug build's window, and
 * [android.app.UiAutomation] reads the nodes and runs their actions, as an accessibility service would; where a
 * service is on (an emulator without sound), it hears the page's events too.
 *
 * The one row: a key of the preview is no button and has Move earlier, Move later and Remove as its actions (none
 * past an end); a move saves the row and says the key's new place through a polite live region; Remove takes the key
 * off, says so and sends the focus to the key that came into its place; a key of the list is a checkbox a click
 * ticks; the Layout choices are radio buttons with nothing else to read in their switch; Typing's switches say what
 * they do. The two rows: a key has the moves the grid has a cell for; a move saves the grid, kept on its own from then
 * on, and says the key's new cell; Remove leaves an empty cell that is read by its place, says the key's row and
 * sends the focus to the key before it; a click on a key of the list puts it in the first empty cell; Split one row
 * again forgets the grid, says so and sends the focus to the first key; a removal that empties a column sends the
 * focus to the key that came into the cell.
 *
 * The row is kept in a preferences file of its own, so the app's settings stay as they are. Run on a phone or an
 * emulator with a debug build and its test package installed:
 * `adb shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.KeyBarEditorInstrumentation`
 */
class KeyBarEditorInstrumentation : Instrumentation() {
    private val report = StringBuilder()
    private val events = mutableListOf<String>()
    private lateinit var settings: Settings
    /** Read beside any screen reader that is on, not in its place: Compose sends its events only while a service is on. */
    private val ui: UiAutomation by lazy { getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    /** Whether an accessibility service is on, so that the page's events can be heard here. */
    private val heardHere: Boolean by lazy {
        targetContext.getSystemService(AccessibilityManager::class.java).getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).isNotEmpty()
    }

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            val prefs = targetContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit().clear().commit()
            settings = Settings(prefs)
            runOnMainSync { settings.saveKeyBar(ROW) }
            ui.setOnAccessibilityEventListener { event -> synchronized(events) { events += describe(event) } }
            try {
                page(KeyBarLayout.OneRow) { check() }
                runOnMainSync {
                    settings.saveKeyBar(ROW)
                    settings.saveKeyBarGrid(null)
                    settings.saveTwoRowWidth(GRID_WIDTH)
                }
                page(KeyBarLayout.TwoRows) { checkGrid() }
            } finally {
                ui.setOnAccessibilityEventListener(null)
                targetContext.deleteSharedPreferences(PREFS)
            }
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", (result.exceptionOrNull()?.let { "FAILED\n${it.stackTraceToString()}\n" } ?: "Key bar editor: every check passed\n") + report)
        })
    }

    /** The Keyboard page open on [layout], in a debug build's window, while [checks] run. */
    private fun page(layout: KeyBarLayout, checks: () -> Unit) {
        val activity = startActivitySync(Intent(targetContext, StartPreviewActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            runOnMainSync {
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        CompositionLocalProvider(LocalSettingsOpen provides SettingsOpen(keyBarLayout = layout)) {
                            VeloTheme(UiSize.Medium) {
                                Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) { KeyboardSettings(settings, NoTypingSounds, SettingsLevel.KeyBar) }
                            }
                        }
                    }
                })
            }
            settle()
            checks()
        } finally {
            runOnMainSync { activity.finish() }
            settle()
        }
    }

    private fun check() {
        // T1: a key of the preview is said by its name and is no button.
        val tab = previewKey("Tab")
        note("T1 preview key Tab: class=${tab.className} clickable=${tab.isClickable} focusable=${tab.isFocusable} " +
            "screenReaderFocusable=${tab.isScreenReaderFocusable} important=${tab.isImportantForAccessibility} description=${tab.contentDescription}")
        check(!tab.isClickable && !tab.isCheckable) { "a key of the preview takes a click" }
        check(tab.className?.toString()?.endsWith("Button") != true && tab.under().none { it.className?.toString()?.endsWith("Button") == true }) {
            "a key of the preview is a button"
        }
        check(tab.said() == listOf("Tab")) { "Tab on the preview says ${tab.said()}" }

        // T2, T3: its actions, none past an end.
        expectActions("Tab", listOf("Move earlier", "Move later", "Remove"))
        expectActions("Slash", listOf("Move later", "Remove"))
        expectActions("Backspace", listOf("Move earlier", "Remove"))
        expectActions("Control", listOf("Move earlier", "Move later", "Remove"))

        // T4: Move later saves the row and says the new place.
        var mark = heard()
        act("Tab", "Move later")
        expectRow("T4", ROW.swapped(3, 4))
        expectSaid("T4", "Tab, position 5 of 12", mark)

        // T5: Move earlier puts it back and says so.
        mark = heard()
        act("Tab", "Move earlier")
        expectRow("T5", ROW)
        expectSaid("T5", "Tab, position 4 of 12", mark)
        // The words leave once they were said: the next same move is said again by a new node.
        Thread.sleep(2_500)
        check(announcements().isEmpty()) { "the note stays after it was said: ${announcements()}" }
        note("T5 the note is gone 2.5 s after the move")

        // T6: Remove takes the key off the bar, and the list's key is ticked off.
        check(listKey("Escape").isChecked) { "Escape is on the bar and its key of the list is not ticked" }
        mark = heard()
        act("Escape", "Remove")
        expectRow("T6", ROW - "Esc")
        // The removal is said, and the focus is on the key that came into its place (#393).
        expectSaid("T6", "Escape removed", mark)
        expectFocus("T6", "Tab")
        check(nodes().none { it.isPreviewKey("Escape") }) { "Escape is still on the preview" }
        val escape = listKey("Escape")
        note("T6 list key Escape after Remove: checked=${escape.isChecked} state=${escape.stateDescription}")
        check(!escape.isChecked)

        // T7: a key of the list is a checkbox, said once with its state; a click puts it on the bar.
        val alt = listKey("Alt")
        note("T7 list key Alt: checkable=${alt.isCheckable} checked=${alt.isChecked} state=${alt.stateDescription} clickable=${alt.isClickable} said=${alt.said()}")
        check(alt.isCheckable && !alt.isChecked && alt.isClickable)
        check(alt.said() == listOf("Alt")) { "Alt in the list says ${alt.said()}" }
        check(alt.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        settle()
        note("T7 row after a click on Alt: ${settings.keyBar.joinToString(",")}")
        check("Alt" in settings.keyBar) { "the click did not put Alt on the bar" }
        check(listKey("Alt").isChecked)
        // On the preview too, where the bar scrolls to it.
        previewKey("Alt")

        // T8: the Layout choices are radio buttons, and their switch holds nothing else to read.
        val one = control("One row", "RadioButton")
        val two = control("Two rows", "RadioButton")
        note("T8 One row: checked=${one.isChecked} state=${one.stateDescription} said=${one.said()}; " +
            "Two rows: checked=${two.isChecked} state=${two.stateDescription} said=${two.said()}")
        check(one.isChecked && !two.isChecked) { "One row is not the chosen layout" }
        // The dot that marks the layout this screen uses says nothing: each choice says its name alone.
        check(one.said() == listOf("One row") && two.said() == listOf("Two rows")) { "a choice says more than its name" }
        val switch = one.parent?.said().orEmpty()
        note("T8 the switch says: $switch")
        check(switch == listOf("One row", "Two rows")) { "the switch says more than its two choices: $switch" }
        val caption = nodes().filter { it.text?.toString()?.startsWith("This screen uses") == true }
        note("T8 caption: ${caption.map { it.text }}")
        check(caption.size == 1)

        // T9: Typing's switches say their names, what they do, and whether they are on.
        for ((name, words) in listOf("Haptic feedback" to "Each key clicks as it goes down and comes back up.",
            "Key sounds" to "Only while your phone's sound is on.")) {
            val row = nodes().first { it.isCheckable && it.said().contains(name) }
            note("T9 $name: class=${row.className} checked=${row.isChecked} state=${row.stateDescription} said=${row.said()}")
            check(row.isChecked && row.said().containsAll(listOf(name, words))) { "$name says ${row.said()}" }
        }
    }

    private fun checkGrid() {
        // The one row split in half: row 1 is / Ctrl Esc Tab Left Down, row 2 is Up Right Enter Shift Space Backspace.
        check(settings.keyBarGrid == null) { "the grid is kept before any edit: ${settings.keyBarGrid}" }
        note("G1 the grid is derived; hint: ${nodes().mapNotNull { it.text?.toString() }.filter { it.startsWith("Starts as") || it.startsWith("As on your") }}")
        check(nodes().none { it.said() == listOf("Split one row again") }) { "a derived grid offers to split again" }

        // G1: a key's moves, those the grid has a cell for.
        expectActions("Tab", listOf("Move down", "Move left", "Move right", "Remove"))
        expectActions("Slash", listOf("Move down", "Move right", "Remove"))
        expectActions("Backspace", listOf("Move up", "Move left", "Remove"))
        val tab = previewKey("Tab")
        note("G1 Tab: class=${tab.className} clickable=${tab.isClickable} item=${tab.collectionItemInfo?.let { "row ${it.rowIndex}, column ${it.columnIndex}" }}")
        check(!tab.isClickable && tab.collectionItemInfo?.let { it.rowIndex == 0 && it.columnIndex == 3 } == true) { "Tab is not at row 0, column 3 of the grid" }

        // G2: Move down swaps it with Shift, saves the grid and says the new cell.
        var mark = heard()
        act("Tab", "Move down")
        note("G2 grid: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == "/,Ctrl,Esc,Shift,Left,Down;Up,Right,Enter,Tab,Space,Backspace") { "G2: the grid is ${settings.keyBarGrid}" }
        expectSaid("G2", "Tab, row 2, column 4", mark)
        check(nodes().any { it.said() == listOf("Split one row again") }) { "a grid kept on its own does not offer to split again" }

        // G3: Remove empties its cell, says so with its row, and the focus goes to the key before it.
        mark = heard()
        act("Tab", "Remove")
        note("G3 grid: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == "/,Ctrl,Esc,Shift,Left,Down;Up,Right,Enter,,Space,Backspace") { "G3: the grid is ${settings.keyBarGrid}" }
        expectSaid("G3", "Tab removed, row 2", mark)
        expectFocus("G3", "Enter")
        val empty = nodes().filter { it.contentDescription?.toString()?.startsWith("Empty, ") == true }
        note("G3 empty cells: ${empty.map { it.contentDescription }}")
        check(empty.map { it.contentDescription.toString() } == listOf("Empty, row 2, column 4")) { "the emptied cell is not read by its place" }

        // G4: a click on the list's key puts it into the first empty cell.
        val key = listKey("Tab")
        check(!key.isChecked && key.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        settle()
        note("G4 grid after a click on Tab in the list: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == "/,Ctrl,Esc,Shift,Left,Down;Up,Right,Enter,Tab,Space,Backspace") { "G4: the grid is ${settings.keyBarGrid}" }
        check(listKey("Tab").isChecked)

        // G5: Split one row again forgets the grid.
        val again = nodes().first { it.isClickable && it.said() == listOf("Split one row again") }
        mark = heard()
        check(again.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        settle()
        note("G5 grid after Split one row again: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == null)
        // The button is gone: a note says what happened, and the focus is on the first key of the two rows.
        expectSaid("G5", "Two rows follow the one-row order again", mark)
        expectFocus("G5", "Slash")
        expectActions("Tab", listOf("Move down", "Move left", "Move right", "Remove"))

        // G6: a removal that empties a column. Escape leaves its cell empty over Enter; without Enter the column is
        // trimmed, Shift comes into row 2, column 3, and the focus is on it, not on Right before it.
        act("Escape", "Remove")
        note("G6 grid after Escape: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == "/,Ctrl,,Tab,Left,Down;Up,Right,Enter,Shift,Space,Backspace") { "G6: the grid is ${settings.keyBarGrid}" }
        expectFocus("G6", "Control")
        mark = heard()
        act("Enter", "Remove")
        note("G6 grid after Enter: ${settings.keyBarGrid}")
        check(settings.keyBarGrid == "/,Ctrl,Tab,Left,Down;Up,Right,Shift,Space,Backspace") { "G6: the grid is ${settings.keyBarGrid}" }
        expectSaid("G6", "Enter removed, row 2", mark)
        expectFocus("G6", "Shift")
    }

    /** The key [name] of the preview has the keyboard's focus, which a screen reader's follows. */
    private fun expectFocus(step: String, name: String) {
        val focused = nodes().filter { it.isFocused }.map { it.contentDescription ?: it.text ?: it.className }
        note("$step focused: $focused")
        check(previewKey(name).isFocused) { "$step: the focus is on $focused, not on $name" }
    }

    private fun note(line: String) {
        report.append(line).append('\n')
    }

    /** Lets the page compose, lay out and send its events. */
    private fun settle() {
        waitForIdleSync()
        Thread.sleep(700)
        waitForIdleSync()
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        // Read anew each time: the nodes kept from an earlier read do not follow a scroll of the bar.
        if (Build.VERSION.SDK_INT >= 34) ui.clearCache()
        val root = ui.rootInActiveWindow ?: error("no window to read")
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo) {
            all += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::walk)
        }
        walk(root)
        return all
    }

    /** A key's name as a screen reader says it. */
    private fun spoken(key: String) = io.github.yhzion.velo.ui.spokenKeyName(key)

    // The tree read here is the one a screen reader starts from, before it merges a control with the nodes under it: a
    // checkbox or a radio button is a checkable node, its name a node under it, and its role one more node of that class.

    private fun AccessibilityNodeInfo.labels() = actionList.mapNotNull { it.label?.toString() }

    /** A key of the preview: named, with the editor's actions on it. A key of the list has none. */
    private fun AccessibilityNodeInfo.isPreviewKey(name: String) = contentDescription?.toString() == name && "Remove" in labels()

    private fun describeAll(all: List<AccessibilityNodeInfo>) = all.joinToString("\n") {
        "  ${it.className} description=${it.contentDescription} text=${it.text} checkable=${it.isCheckable} clickable=${it.isClickable} " +
            "important=${it.isImportantForAccessibility} actions=${it.labels()}"
    }

    /**
     * The key [name] of the preview. Compose gives a screen reader only the keys in view, so a key the bar has scrolled
     * away is found as a screen reader finds it: by scrolling the bar, toward its end and then back toward its start.
     */
    private fun previewKey(name: String): AccessibilityNodeInfo {
        for (scroll in listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            repeat(8) {
                val all = nodes()
                val found = all.filter { it.isPreviewKey(name) }
                check(found.size <= 1) { "more than one key $name on the preview:\n${describeAll(all)}" }
                found.singleOrNull()?.let { return it }
                val bar = all.firstOrNull { it.className?.toString() == "android.widget.HorizontalScrollView" } ?: error("no bar to scroll:\n${describeAll(all)}")
                val scrolled = bar.performAction(scroll)
                settle()
                note("  scrolling the bar for $name (${if (scroll == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) "forward" else "backward"}): $scrolled, " +
                    "actions ${bar.actionList.map { it.id }}, in view ${nodes().filter { "Remove" in it.labels() }.map { it.contentDescription }}")
                if (!scrolled) return@repeat
            }
        }
        val all = nodes()
        error("no key $name on the preview among ${all.size} nodes:\n${describeAll(all)}")
    }

    private fun AccessibilityNodeInfo.under(): List<AccessibilityNodeInfo> = (0 until childCount).mapNotNull(::getChild).flatMap { listOf(it) + it.under() }

    /** The checkable control that says [name] and has the role [role] (a class name's end) under it. */
    private fun control(name: String, role: String): AccessibilityNodeInfo {
        val all = nodes()
        return all.singleOrNull { it.isCheckable && name in it.said() && it.under().any { under -> under.className?.toString()?.endsWith(role) == true } }
            ?: error("no $role that says $name, or more than one, among ${all.size} nodes:\n${describeAll(all)}")
    }

    private fun listKey(name: String) = control(name, "CheckBox")

    /** What a node says: its own words, then those of the nodes under it that a screen reader is given. */
    private fun AccessibilityNodeInfo.said(): List<String> {
        val own = if (isImportantForAccessibility) listOfNotNull(contentDescription?.toString() ?: text?.toString()) else emptyList()
        return own + (0 until childCount).mapNotNull(::getChild).flatMap { it.said() }
    }

    private fun expectActions(name: String, want: List<String>) {
        val have = previewKey(name).labels().filter { it in MOVES || it.startsWith("Move ") }
        note("T2/T3 actions of $name: $have")
        // By name: a service is given them in the order of their ids, which Compose keeps for a node it has given them before.
        check(have.sorted() == want.sorted()) { "$name has the actions $have, not $want" }
    }

    private fun act(name: String, label: String) {
        val key = previewKey(name)
        val action = key.actionList.firstOrNull { it.label?.toString() == label } ?: error("$name has no action $label")
        check(key.performAction(action.id)) { "$label on $name was refused" }
        settle()
    }

    private fun expectRow(step: String, want: List<String>) {
        note("$step row: ${settings.keyBar.joinToString(",")}")
        check(settings.keyBar == want) { "$step: the row is ${settings.keyBar}, not $want" }
        // The preview shows the saved row, from its start.
        val shown = nodes().filter { it.contentDescription != null && "Remove" in it.labels() }
        val left = android.graphics.Rect()
        val order = shown.sortedBy { it.getBoundsInScreen(left); left.left }.map { it.contentDescription.toString() }
        note("$step preview: $order")
        // The keys in view, in the row's order.
        check(order.isNotEmpty() && java.util.Collections.indexOfSubList(want.map(::spoken), order) >= 0) { "$step: the preview shows $order" }
    }

    private fun heard(): Int = synchronized(events) { events.size }

    private fun liveNodes() = nodes().filter { it.liveRegion != View.ACCESSIBILITY_LIVE_REGION_NONE }.map { "${it.liveRegion}:${it.contentDescription ?: it.text}" }

    /**
     * The live regions that are an announcement: Typing's standing lines, the note under Key sounds and the line under
     * the Try your key feel bar (#402), are polite live regions too, and they stay on the page.
     */
    private fun announcements() = liveNodes().filterNot { live -> TypingLines.any { live.endsWith(":$it") } }

    /** [words] were said after [mark]: a polite live region holds them now, and an event told of it. */
    private fun expectSaid(step: String, words: String, mark: Int) {
        val live = liveNodes()
        val told = synchronized(events) { events.drop(mark) }
        note("$step live regions: $live")
        check("${View.ACCESSIBILITY_LIVE_REGION_POLITE}:$words" in live) { "$step: no polite live region says \"$words\": $live" }
        if (!heardHere) return note("$step events: none to hear, since no accessibility service is on (Compose sends none then)")
        note("$step events: ${told.size}; about the words: ${told.filter { words in it }}")
        check(told.any { words in it }) { "$step: no accessibility event carried \"$words\": $told" }
    }

    private fun describe(event: AccessibilityEvent): String {
        val source = runCatching { event.source }.getOrNull()
        return "${AccessibilityEvent.eventTypeToString(event.eventType)} change=${event.contentChangeTypes} live=${source?.liveRegion} " +
            "source=${source?.contentDescription ?: source?.text} text=${event.text}"
    }

    private fun <T> List<T>.swapped(a: Int, b: Int): List<T> = toMutableList().also { val x = it[a]; it[a] = it[b]; it[b] = x }

    private companion object {
        const val PREFS = "key-bar-editor-check"
        /** The width the two-row preview is drawn at, dp: wide enough for six columns. */
        const val GRID_WIDTH = 300f
        val ROW = listOf("/", "Ctrl", "Esc", "Tab", "Left", "Down", "Up", "Right", "Enter", "Shift", "Space", "Backspace")
        val MOVES = setOf("Move earlier", "Move later", "Remove")
    }
}

/** What Typing's two standing lines can say, whatever the phone's state. */
private val TypingLines = TryHint.entries.map { it.words } + SilenceNote.entries.mapNotNull { it.words }

/** No key sounds: this instrumentation is about the key bar's editor, and the phone it runs on stays silent. */
private object NoTypingSounds : TypingSounds {
    override val ringerMode: Int get() = KeySoundNative.RINGER_UNKNOWN
    override val outputSlow: Boolean get() = false
    override fun preview(preset: String, volume: String) {}
    override fun stroke(stroke: KeyStroke, barPosition: Float) {}
    override fun barShown(owner: Any, shown: Boolean) {}
}
