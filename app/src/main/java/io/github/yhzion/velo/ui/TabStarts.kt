package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.TabStart
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.shownSetting

/** The name of the remote details' list of shells and commands (#672), as the tab menu names the item that offers them. */
internal const val TAB_STARTS_TITLE = "New Tab with"

/** What the value's field says while only spaces are typed: nothing is added for it. */
internal const val TAB_START_BLANK = "Enter a shell or a command."

/** What the list is for, under its name. */
internal const val TAB_STARTS_NOTE = "Shells and commands that New Tab with… in a tab's menu and the palette starts on this remote. Kept on this phone."

/** The words of a [TabStart.Kind], on its choice and as its field's label. */
internal fun tabStartKindLabel(kind: TabStart.Kind): String = when (kind) {
    TabStart.Kind.Shell -> "Shell"
    TabStart.Kind.Command -> "Command"
}

/**
 * The remote details' shells and commands (#672): each saved entry, its name over what it runs, with Move Up, Move Down
 * and Remove, then the fields that add one at the end. They are [store]'s for [remote], kept on this phone.
 */
@Composable
internal fun TabStartsEditor(store: HostStore, remote: Remote) {
    val s = VeloTheme.sizes
    val c = VeloTheme.surface
    var list by remember(remote.id) { mutableStateOf(store.tabStarts(remote.id)) }
    var kind by rememberSaveable { mutableStateOf(TabStart.Kind.Shell) }
    var name by rememberSaveable { mutableStateOf("") }
    var value by rememberSaveable { mutableStateOf("") }
    var taken by remember { mutableStateOf(false) }
    fun reread() {
        list = store.tabStarts(remote.id)
    }
    GroupDivider()
    Column(Modifier.fillMaxWidth().shownSetting("remote-details-tab-starts").padding(vertical = s.cellInset).semantics(mergeDescendants = true) {}) {
        Text(TAB_STARTS_TITLE, style = VeloTheme.type.bodyStrong, color = c.text)
        Text(TAB_STARTS_NOTE, style = VeloTheme.type.caption, color = c.secondary)
    }
    list.forEachIndexed { i, start ->
        Row(Modifier.fillMaxWidth().heightIn(min = s.row).testTag("tab-start-$i"), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(s.cellInset)) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(start.name, style = VeloTheme.type.body, color = c.text)
                Text("${tabStartKindLabel(start.kind)} · ${start.value}", style = VeloTheme.type.caption.copy(fontFamily = FontFamily.Monospace),
                    color = c.secondary)
            }
            RowIconButton(Icons.Default.ArrowUpward, "Move ${start.name} Up", { store.moveTabStart(remote.id, i, up = true); reread() }, enabled = i > 0)
            RowIconButton(Icons.Default.ArrowDownward, "Move ${start.name} Down", { store.moveTabStart(remote.id, i, up = false); reread() },
                enabled = i < list.lastIndex)
            RowIconButton(Icons.Default.Close, "Remove ${start.name}", { store.removeTabStart(remote.id, i); reread() })
        }
    }
    VeloSegmented(TabStart.Kind.entries, kind, ::tabStartKindLabel, optionTag = { "tab-start-kind-${it.name.lowercase()}" }) {
        kind = it
        taken = false
    }
    VeloTextField(value, { value = it; taken = false }, Modifier.fillMaxWidth(), label = tabStartKindLabel(kind),
        placeholder = if (kind == TabStart.Kind.Shell) "fish" else "npm run dev", mono = true, tagPrefix = "tab-start-value",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        error = if (taken) "Already added" else if (value.isNotEmpty() && value.isBlank()) TAB_START_BLANK else null)
    VeloTextField(name, { name = it }, Modifier.fillMaxWidth(), label = "Name", placeholder = value.trim(), tagPrefix = "tab-start-name")
    VeloButton("Add", {
        if (store.addTabStart(remote.id, TabStart(name, kind, value))) {
            name = ""
            value = ""
            reread()
        } else taken = true
    }, enabled = value.isNotBlank(), tag = "tab-start-add")
}
