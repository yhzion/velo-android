package io.github.yhzion.velo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.theme.VeloTheme

internal val LocalDialRoleEdit = staticCompositionLocalOf<(String, DialRole) -> Unit> { { _, _ -> } }

/** Each example adds another dial. Placed dials are edited where they sit on the bar. */
@Composable
internal fun DialPalette(onBar: List<String>, drag: KeyDrag, lifted: String?, add: (String) -> Unit) {
    Text("Dials", Modifier.padding(top = VeloTheme.space.s12).semantics { heading() },
        style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((role, id) in DialRole.entries.zip(DialRole.additions(onBar))) key(id) {
            DisposableEffect(drag, id) { onDispose { drag.withdraw(id) } }
            Column(Modifier.weight(1f).testTag("keyboard-chip-${keyTagId(id)}")
                .onGloballyPositioned { drag.offer(id, it) }
                .clickable(role = Role.Button, onClickLabel = "Add dial") { add(id) }
                .semantics { contentDescription = "Add ${role.label} dial" }
                .alpha(if (lifted == id) 0f else 1f),
                horizontalAlignment = Alignment.CenterHorizontally) {
                KeyFace(id, Modifier.size(VeloTheme.sizes.keyCap))
                Text(role.name, Modifier.clearAndSetSemantics { }, style = VeloTheme.type.caption, color = VeloTheme.surface.text)
            }
        }
    }
}

@Composable
internal fun PlacedKeyFace(
    id: String, modifier: Modifier, remove: (() -> Boolean)?, semantics: SemanticsPropertyReceiver.() -> Unit,
) {
    val role = DialRole.of(id)
    if (role == null) {
        KeyFace(id, modifier.clearAndSetSemantics(semantics))
        return
    }
    val changeRole = LocalDialRoleEdit.current
    var editing by remember(id) { mutableStateOf(false) }
    Box(modifier.clickable(role = Role.Button, onClickLabel = "Change dial role") { editing = true }
        .semantics(properties = semantics)) {
        KeyFace(id, Modifier.fillMaxSize())
        DropdownMenu(expanded = editing, onDismissRequest = { editing = false }) {
            for (choice in DialRole.entries) DropdownMenuItem(text = { Text(choice.label) },
                modifier = Modifier.semantics { selected = choice == role }, onClick = {
                    editing = false
                    changeRole(id, choice)
                })
            if (remove != null) DropdownMenuItem(text = { Text("Remove dial") }, onClick = { editing = false; remove() })
        }
    }
}
