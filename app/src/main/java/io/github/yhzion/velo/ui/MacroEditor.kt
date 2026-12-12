package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.SelectMenuItem
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTextField
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import io.github.yhzion.velo.KeyMacro
import io.github.yhzion.velo.MAX_MACROS
import io.github.yhzion.velo.MAX_MACRO_LABEL_LENGTH
import io.github.yhzion.velo.MAX_MACRO_STEPS
import io.github.yhzion.velo.MacroStep
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.parseMacro
import io.github.yhzion.velo.validMacroLabel
import io.github.yhzion.velo.ui.theme.ActionRow
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTheme

/** What the Macros page says under its group once it holds as many macros as it keeps, Create macro then off. */
internal val MacrosLimitNote = "You can save up to $MAX_MACROS macros."

@Composable
internal fun MacroSettings(s: Settings) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var placementFailed by rememberSaveable { mutableStateOf(false) }
    val rules = LocalKeyLayoutRules.current
    GroupHeader("Macros", Modifier.testTag("keyboard-macros-header"), first = true)
    // Rows, as every other group: a saved macro opens its editor (Appearance's Font), Create macro adds one (Remotes'
    // Add Remote…). The rows bring their height and padding; a button placed straight in the group had none (#443).
    val full = s.macros.size >= MAX_MACROS
    GroupCard(Modifier.testTag("keyboard-macros-group")) {
        for (macro in s.macros) {
            // keyTagId already starts with "macro-": the row is `keyboard-macro-<id>-row`.
            NavigationRow(macro.label, { editId = macro.id }, tag = "keyboard-${keyTagId(macro.id)}", contentDescription = "Edit ${macro.label}")
            GroupDivider()
        }
        ActionRow("Create macro", Icons.Default.Add, { creating = true }, enabled = !full, tag = "keyboard-create-macro-row")
    }
    // Under the group, as the Updates page's status line: 4 at the sides, 8 above.
    if (full) Text(MacrosLimitNote,
        Modifier.fillMaxWidth().testTag("keyboard-macros-limit").padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, top = VeloTheme.space.s8),
        style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
    val selected = s.macros.firstOrNull { it.id == editId }
    if (creating || selected != null) MacroEditor(selected,
        save = { name, steps, add ->
            val saved = s.saveMacro(selected?.id, name, steps)
            if (saved) placementFailed = add && !addNewMacro(s, rules, s.macros.last().id)
            saved
        },
        close = { creating = false; editId = null },
        delete = { selected?.let { s.deleteMacro(it.id) }; editId = null })
    if (placementFailed) VeloDialog("Macro saved", { placementFailed = false }, "OK", { placementFailed = false },
        text = "The key bar couldn’t fit this macro. Make room in Key bar and add it there.", tagPrefix = "macro-full")
}

/** Creating appends a fresh id. Ask for both edits before saving either; an unsaved grid follows the row. */
private fun addNewMacro(s: Settings, rules: KeyLayoutRules, id: String): Boolean {
    val row = rules.rowToggle(s.keyBar, id) ?: return false
    val grid = s.keyBarGrid?.let { rules.gridToggle(it, s.keyBar, id) ?: return false }
    s.saveKeyBar(row)
    if (grid != null) s.saveKeyBarGrid(grid)
    return true
}

/** Cancel, Back, Escape and the scrim all use the same dismissal request. */
@Composable
private fun guardedDismiss(dirty: Boolean, close: () -> Unit): (() -> Unit)? {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) {
        VeloDialog("Discard unsaved changes?", { asking = false }, "Discard", close,
            cancelText = "Keep editing", destructive = true, tagPrefix = "macro-discard")
        return null
    }
    val changed by rememberUpdatedState(dirty)
    return { if (changed) asking = true else close() }
}

@Composable
private fun MacroError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = VeloTheme.type.caption, color = VeloTheme.surface.dangerText)
}

@Composable
private fun StepAction(symbol: String, description: String, enabled: Boolean = true, action: () -> Unit) {
    VeloButton(symbol, action, Modifier.size(48.dp), kind = ButtonKind.Text, enabled = enabled, contentDescription = description)
}

@Composable
private fun MacroEditor(macro: KeyMacro?, save: (String, String, Boolean) -> Boolean, close: () -> Unit, delete: () -> Unit) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    var add by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable(macro?.id) { mutableStateOf(macro?.label.orEmpty()) }
    var source by rememberSaveable(macro?.id) { mutableStateOf(macro?.source.orEmpty()) }
    if (deleting && macro != null) {
        VeloDialog("Delete ${macro.label} from your macros and key bars?", { deleting = false }, "Delete", delete,
            text = "Unsaved changes will also be lost.", destructive = true, tagPrefix = "macro-delete")
        return
    }
    val lines = remember(source) { if (source.isEmpty()) emptyList() else source.lines() }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var textStep by rememberSaveable { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    fun update(next: List<String>) { source = next.joinToString("\n"); rejected = false }
    editing?.let { index ->
        StepEditor(index, textStep, lines.getOrNull(index), { editing = null }) { line ->
            update(lines.toMutableList().apply { if (index == size) add(line) else set(index, line) })
            editing = null
        }
        return
    }
    val nameOk = validMacroLabel(name)
    val stepsOk = remember(source) { parseMacro(source) != null }
    val focus = remember { FocusRequester() }
    val dismiss = guardedDismiss(name != macro?.label.orEmpty() || source != macro?.source.orEmpty() || add, close) ?: return
    VeloDialog(if (macro == null) "Create macro" else "Edit macro", dismiss, "Save", {
        if (save(name, source, add)) close() else rejected = true
    }, Modifier.imePadding(), confirmEnabled = nameOk && stepsOk, fieldFocus = focus, tagPrefix = "macro-editor", scrimTag = "macro-editor-scrim") {
        VeloTextField(name, { name = it; rejected = false }, Modifier.fillMaxWidth().focusRequester(focus),
            label = "Keycap label", keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), tagPrefix = "macro-name",
            error = if (name.isNotEmpty() && !nameOk) "Use 1–$MAX_MACRO_LABEL_LENGTH printable characters, not just spaces." else null,
            help = "Shown on the key bar, not sent as input (1–$MAX_MACRO_LABEL_LENGTH characters).")
        if (macro == null) SelectMenuItem("Add to key bar", add, { add = !add }, checkbox = true)
        Text("Sequence · ${lines.size}/$MAX_MACRO_STEPS", style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
        lines.forEachIndexed { i, line ->
            val literal = line.startsWith("text ")
            val value = line.substringAfter(' ')
            val summary = if (literal) "Text: “$value”" else macroKeyLabel(value)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).testTag("macro-edit-$i").heightIn(min = 48.dp).clickable(onClickLabel = "Edit step") {
                    textStep = literal; editing = i
                }, contentAlignment = Alignment.CenterStart) {
                    Text("${i + 1}. $summary", maxLines = 1, overflow = TextOverflow.Ellipsis, color = VeloTheme.surface.text)
                }
                StepAction("↑", "Move step ${i + 1} up", i > 0) { update(lines.toMutableList().apply { add(i - 1, removeAt(i)) }) }
                StepAction("↓", "Move step ${i + 1} down", i < lines.lastIndex) { update(lines.toMutableList().apply { add(i + 1, removeAt(i)) }) }
                StepAction("×", "Remove step ${i + 1}") { update(lines.toMutableList().apply { removeAt(i) }) }
            }
        }
        VeloButton("Add key combination", { textStep = false; editing = lines.size }, enabled = lines.size < MAX_MACRO_STEPS)
        VeloButton("Add text", { textStep = true; editing = lines.size }, enabled = lines.size < MAX_MACRO_STEPS)
        if (lines.isNotEmpty() && !stepsOk) MacroError("Sequence is too long. Shorten a text step.")
        if (rejected) MacroError("This macro couldn’t be saved.")
        if (macro != null) VeloButton("Delete macro", { deleting = true }, kind = ButtonKind.Destructive)
    }
}

private val controlKeys = MacroStep.Control.entries.map { it.name }
private val baseKeys = controlKeys + ('A'..'Z').map(Char::toString) + ('0'..'9').map(Char::toString) + KEY_CODES.keys
private fun macroKeyLabel(key: String) = when (key) {
    "LF" -> "Line feed (LF)"
    "CR" -> "Return (CR)"
    else -> key
}
private val modifiers = listOf("Ctrl", "Alt", "Shift")

@Composable
private fun StepEditor(index: Int, literal: Boolean, initial: String?, cancel: () -> Unit, apply: (String) -> Unit) {
    val parts = remember(initial) { initial?.removePrefix("key ")?.split('+').orEmpty() }
    var text by rememberSaveable { mutableStateOf(initial?.removePrefix("text ").orEmpty()) }
    var base by rememberSaveable { mutableStateOf(parts.lastOrNull().orEmpty()) }
    val initialMask = remember(parts) {
        modifiers.indices.fold(0) { bits, i ->
            if (parts.dropLast(1).any { it.equals(modifiers[i], true) }) bits or (1 shl i) else bits
        }
    }
    var mask by rememberSaveable { mutableStateOf(initialMask) }
    var picking by rememberSaveable { mutableStateOf(false) }
    if (picking) {
        KeyPicker(base, { picking = false }) {
            base = it
            if (it in controlKeys) mask = 0
            picking = false
        }
        return
    }
    val line = if (literal) "text $text" else "key " + buildList {
        modifiers.forEachIndexed { i, mod -> if ((mask and (1 shl i)) != 0) add(mod) }; add(base)
    }.joinToString("+")
    val valid = '\n' !in line && parseMacro(line) != null
    val dirty = if (literal) text != initial?.removePrefix("text ").orEmpty()
        else base != parts.lastOrNull().orEmpty() || mask != initialMask
    val dismiss = guardedDismiss(dirty, cancel) ?: return
    VeloDialog("Step ${index + 1} · " + if (literal) "Text" else "Key combination", dismiss, "Apply step", { apply(line) },
        Modifier.imePadding(), confirmEnabled = valid, tagPrefix = "macro-step", scrimTag = "macro-step-scrim") {
        if (literal) {
            VeloTextField(text, { if ('\n' !in it && '\r' !in it && it.length <= io.github.yhzion.velo.MAX_MACRO_SOURCE_LENGTH) text = it },
                label = "Literal text", tagPrefix = "macro-text", help = "Spaces are preserved. Enter is never added.",
                error = if (text.isNotEmpty() && !valid) "Shorten the text or remove control characters." else null)
        } else {
            VeloButton(macroKeyLabel(base).ifEmpty { "Select key" }, { picking = true }, tag = "macro-base")
            // Modifiers combine independently. LF and CR are literal bytes, not physical keys.
            modifiers.forEachIndexed { i, mod ->
                val bit = 1 shl i
                SelectMenuItem(mod, (mask and bit) != 0, { mask = mask xor bit }, enabled = base !in controlKeys, checkbox = true)
            }
        }
    }
}

@Composable
private fun KeyPicker(base: String, cancel: () -> Unit, pick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("All") }
    val matches = remember(query, group) {
        baseKeys.filter { key ->
            val named = key.length > 1
            (group == "All" || named == (group == "Named")) &&
                (macroKeyLabel(key).contains(query.trim(), true) || spokenKeyName(key).contains(query.trim(), true))
        }
    }
    val focus = remember { FocusRequester() }
    VeloDialog("Select key", cancel, "Use key", { matches.singleOrNull()?.let(pick) }, Modifier.imePadding(),
        fieldFocus = focus, confirmEnabled = matches.size == 1, tagPrefix = "macro-picker") {
        VeloTextField(query, { query = it }, Modifier.focusRequester(focus), placeholder = "Search keys", tagPrefix = "macro-search")
        VeloSegmented(listOf("All", "A–Z, 0–9", "Named"), group, { it }, stretch = true) { group = it }
        if (matches.isEmpty()) Text("No matching keys", color = VeloTheme.surface.secondary)
        for (key in matches) SelectMenuItem(macroKeyLabel(key), key == base, { pick(key) }, Modifier.testTag("macro-pick-$key"))
    }
}
