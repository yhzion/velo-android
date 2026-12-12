package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    GroupHeader("Macros", Modifier.testTag("keyboard-macros-header"))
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
        save = { name, steps -> s.saveMacro(selected?.id, name, steps) },
        close = { creating = false; editId = null },
        delete = { deleteId = selected?.id; editId = null })
    s.macros.firstOrNull { it.id == deleteId }?.let { macro ->
        ConfirmDialog("Delete ${macro.label} from your macros and key bars?", "Delete", { s.deleteMacro(macro.id) }, { deleteId = null })
    }
}

@Composable
private fun MacroEditor(macro: KeyMacro?, save: (String, String) -> Boolean, close: () -> Unit, delete: () -> Unit) {
    var name by rememberSaveable(macro?.id) { mutableStateOf(macro?.label.orEmpty()) }
    var source by rememberSaveable(macro?.id) { mutableStateOf(macro?.source.orEmpty()) }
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
    VeloDialog(if (macro == null) "Create macro" else "Edit macro", close, "Save", {
        if (save(name, source)) close() else rejected = true
    }, Modifier.imePadding(), confirmEnabled = nameOk && stepsOk, fieldFocus = focus, tagPrefix = "macro-editor") {
        OutlinedTextField(name, { name = it; rejected = false }, Modifier.fillMaxWidth().focusRequester(focus).testTag("macro-name"),
            singleLine = true, label = { Text("Keycap label") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            isError = name.isNotEmpty() && !nameOk, supportingText = { Text("Shown on the key bar, not sent as input (1–$MAX_MACRO_LABEL_LENGTH characters).") })
        Text("Sequence · ${lines.size}/$MAX_MACRO_STEPS", style = VeloTheme.type.caption)
        lines.forEachIndexed { i, line ->
            val literal = line.startsWith("text ")
            val value = line.substringAfter(' ')
            val summary = if (literal) "Text: “$value”" else macroKeyLabel(value)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. $summary", Modifier.weight(1f).clickable(onClickLabel = "Edit step") {
                    textStep = literal; editing = i
                }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                StepAction("↑", "Move step ${i + 1} up", i > 0) { update(lines.toMutableList().apply { add(i - 1, removeAt(i)) }) }
                StepAction("↓", "Move step ${i + 1} down", i < lines.lastIndex) { update(lines.toMutableList().apply { add(i + 1, removeAt(i)) }) }
                StepAction("×", "Remove step ${i + 1}") { update(lines.toMutableList().apply { removeAt(i) }) }
            }
        }
        VeloButton("Add key combination", { textStep = false; editing = lines.size }, enabled = lines.size < MAX_MACRO_STEPS)
        VeloButton("Add text", { textStep = true; editing = lines.size }, enabled = lines.size < MAX_MACRO_STEPS)
        if (lines.isNotEmpty() && !stepsOk) Text("Sequence is too long. Shorten a text step.")
        if (rejected) Text("This macro couldn’t be saved.")
        if (macro != null) VeloButton("Delete macro", delete)
    }
}

@Composable
private fun StepAction(symbol: String, description: String, enabled: Boolean = true, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) { Text(symbol) }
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
    var mask by rememberSaveable { mutableStateOf(modifiers.indices.fold(0) { bits, i ->
        if (parts.dropLast(1).any { it.equals(modifiers[i], true) }) bits or (1 shl i) else bits
    }) }
    var expanded by remember { mutableStateOf(false) }
    val line = if (literal) "text $text" else "key " + buildList {
        modifiers.forEachIndexed { i, mod -> if ((mask and (1 shl i)) != 0) add(mod) }; add(base)
    }.joinToString("+")
    val valid = '\n' !in line && parseMacro(line) != null
    VeloDialog("Step ${index + 1} · " + if (literal) "Text" else "Key combination", cancel, "Apply step", { apply(line) },
        Modifier.imePadding(), confirmEnabled = valid, tagPrefix = "macro-step") {
        if (literal) {
            OutlinedTextField(text, { if ('\n' !in it && '\r' !in it && it.length <= io.github.yhzion.velo.MAX_MACRO_SOURCE_LENGTH) text = it },
                Modifier.fillMaxWidth().testTag("macro-text"), singleLine = true, label = { Text("Literal text") },
                supportingText = { Text("Spaces are preserved. Enter is never added.") })
        } else {
            Row { modifiers.forEachIndexed { i, mod ->
                val bit = 1 shl i
                FilterChip((mask and bit) != 0, { mask = mask xor bit }, enabled = base !in controlKeys, label = { Text(mod) })
            } }
            Box {
                VeloButton(macroKeyLabel(base).ifEmpty { "Select key" }, { expanded = true })
                DropdownMenu(expanded, { expanded = false }) { baseKeys.forEach { key ->
                    DropdownMenuItem({ Text(macroKeyLabel(key)) }, {
                        base = key
                        if (key in controlKeys) mask = 0
                        expanded = false
                    })
                } }
            }
        }
    }
}
