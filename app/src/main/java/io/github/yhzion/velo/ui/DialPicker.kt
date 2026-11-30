package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.textAt

/** Switch the available-key list in place, preserving the editor's drag-to-place surface. */
@Composable
internal fun DialPickerSwitch(showingDials: Boolean, toggle: () -> Unit) {
    Text(if (showingDials) "Show keys" else "Show dials",
        Modifier.testTag("keyboard-picker-switch").clickable(role = Role.Button, onClick = toggle),
        style = textAt(13f), color = VeloTheme.surface.text)
}

/** A role edit replaces one occupied cell and leaves the rest of this layout in place. */
@Composable
internal fun DialRoleAssignments(keys: List<String>, replace: (String, String) -> Unit) {
    var editing by remember { mutableStateOf<String?>(null) }
    for (id in keys.filter { DialRole.of(it) != null }) key(id) {
        Box {
            Text("Change role · " + spokenKeyName(id), Modifier.fillMaxWidth().testTag("keyboard-dial-role-$id")
                .clickable(role = Role.Button) { editing = id }, style = textAt(14f), color = VeloTheme.surface.text)
            DropdownMenu(expanded = editing == id, onDismissRequest = { editing = null }) {
                for (role in DialRole.entries) DropdownMenuItem(text = { Text(role.label) }, onClick = {
                    editing = null
                    if (DialRole.of(id) != role) replace(id, DialRole.additions(keys).first { DialRole.of(it) == role })
                })
            }
        }
    }
}
