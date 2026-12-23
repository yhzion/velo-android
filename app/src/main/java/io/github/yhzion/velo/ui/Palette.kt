package io.github.yhzion.velo.ui

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.theme.PaletteRow
import io.github.yhzion.velo.ui.theme.VeloPalette
import io.github.yhzion.velo.ui.theme.VeloTheme

/**
 * One entry of the command palette. `enabled` false keeps it listed but greyed out, and a `note` says why, under the
 * title; a `description` is a line about the command itself, drawn whether it is enabled or not (#800).
 */
data class PaletteCommand(
    val title: String, val enabled: Boolean = true, val note: String? = null, val description: String? = null, val run: () -> Unit,
)

private sealed interface PaletteEntry {
    val title: String
    val enabled: Boolean
    val note: String?
    val description: String?

    data class Command(val command: PaletteCommand) : PaletteEntry {
        override val title: String get() = command.title
        override val enabled: Boolean get() = command.enabled
        override val note: String? get() = command.note
        override val description: String? get() = command.description
    }

    data object PickNewSessionRemote : PaletteEntry {
        override val title: String get() = NewSessionOnCommand
        override val enabled: Boolean get() = true
        override val note: String? get() = null
        override val description: String? get() = null
    }
}

/**
 * The command palette: type to filter, tap or press Enter to run the first match; typed words match in any order
 * ([PaletteQuery]). With text typed it also lists the sessions and tabs of every connected remote, and
 * [NewSessionOnCommand] opens a second step listing the remotes (#645). One [VeloPalette] surface serves both steps,
 * so the focus and the keyboard stay steady.
 */
@Composable
internal fun CommandPalette(
    query: String,
    onQueryChange: (String) -> Unit,
    commands: List<PaletteCommand>,
    connectedRemotes: List<PaletteRemote>,
    onNewSessionOn: (Remote) -> Unit,
    onDismiss: () -> Unit,
) {
    var choosingRemote by retain { mutableStateOf(false) }
    var remoteQuery by retain { mutableStateOf("") }
    val orderedRemotes = orderedConnectedRemotes(connectedRemotes)
    val search = PaletteQuery(query)

    val mainMatches: List<PaletteEntry> = if (choosingRemote) emptyList() else search.filterRanked(buildList {
        val base = commands.filter { search.matches(it.title) }
        val showPicker = !search.isBlank && orderedRemotes.isNotEmpty() && search.matches(NewSessionOnCommand)
        val firstDirect = if (showPicker) base.indexOfFirst { it.title.startsWith(NewSessionOnPrefix) } else -1
        if (showPicker && firstDirect >= 0) {
            base.take(firstDirect).forEach { add(PaletteEntry.Command(it)) }
            add(PaletteEntry.PickNewSessionRemote)
            base.drop(firstDirect).forEach { add(PaletteEntry.Command(it)) }
        } else {
            base.forEach { add(PaletteEntry.Command(it)) }
            if (showPicker) add(PaletteEntry.PickNewSessionRemote)
        }
    }) { it.title }
    val remoteMatches = if (choosingRemote) newSessionOnRemotes(orderedRemotes, remoteQuery) else emptyList()

    fun runEntry(entry: PaletteEntry) {
        when (entry) {
            is PaletteEntry.Command -> if (entry.command.enabled) {
                onDismiss()
                entry.command.run()
            }
            PaletteEntry.PickNewSessionRemote -> {
                remoteQuery = ""
                choosingRemote = true
            }
        }
    }

    fun pickRemote(remote: Remote) {
        onDismiss()
        onNewSessionOn(remote)
    }

    VeloPalette(
        query = if (choosingRemote) remoteQuery else query,
        onQueryChange = { text -> if (choosingRemote) remoteQuery = text else onQueryChange(text) },
        onGo = {
            if (choosingRemote) remoteMatches.firstOrNull()?.let { pickRemote(it.action.remote) }
            else mainMatches.firstOrNull { it.enabled }?.let(::runEntry)
        },
        onDismissRequest = onDismiss,
        placeholder = if (choosingRemote) NewSessionOnCommand else "Command Palette",
    ) {
        if (choosingRemote) {
            // Remote labels can repeat: no title keys.
            items(remoteMatches) { item ->
                PaletteRow(item.label, onClick = { pickRemote(item.action.remote) }, enabled = item.enabled, note = item.note)
            }
            if (remoteMatches.isEmpty()) item {
                Text(
                    if (orderedRemotes.isEmpty()) "No connected remote" else "No matching remote",
                    Modifier.padding(VeloTheme.sizes.menuPadding),
                    style = VeloTheme.type.body,
                    color = VeloTheme.surface.secondary,
                )
            }
        } else {
            // Titles repeat (two tabs named "zsh", two hosts with one label): no title keys.
            items(mainMatches) { entry ->
                PaletteRow(entry.title, onClick = { runEntry(entry) }, enabled = entry.enabled, note = entry.note,
                    description = entry.description)
            }
            if (mainMatches.isEmpty()) item {
                Text(
                    "No matching command",
                    Modifier.padding(VeloTheme.sizes.menuPadding),
                    style = VeloTheme.type.body,
                    color = VeloTheme.surface.secondary,
                )
            }
        }
    }
}
