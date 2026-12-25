package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.github.yhzion.velo.ui.theme.MenuDivider
import io.github.yhzion.velo.ui.theme.MenuItem
import io.github.yhzion.velo.ui.theme.VeloMenu
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * One thing a person can do with a block now, as the core lists it (`rex/BlockActions.zig`, #1388): what it is called,
 * and the method that does it with its [args], or the character to type into the block instead ([press]), which opens a
 * text field there. [checked] says that what it turns on is on; [disabledReason], why it cannot be done now.
 */
@Serializable
internal data class BlockAction(
    val title: String = "", val method: String = "", val args: JsonObject? = null, val press: String? = null,
    val checked: Boolean = false, val disabledReason: String? = null,
)

/** The core's answer to `blockActions`: the [actions] with the [status] `ok`, or why there are none ([code], and [message], the server's words). */
@Serializable
internal data class BlockActionsAnswer(val status: String = "error", val actions: List<BlockAction> = emptyList(), val code: String = "", val message: String = "") {
    /** What the menu says in place of a list it has not. */
    val failure: String get() = when (code) {
        "not_found", "UnknownBlock" -> "This pane is gone."
        "NotConnected" -> "The remote is not connected."
        "Unavailable" -> PaneUnavailableText
        else -> message.ifBlank { BlockActionsFailedText }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): BlockActionsAnswer =
            text?.let { runCatching { json.decodeFromString<BlockActionsAnswer>(it) }.getOrNull() } ?: BlockActionsAnswer()
    }
}

/** One look at what a block can do: [answer] is null until the server has said it. */
internal class BlockActionsAsked {
    var answer by mutableStateOf<BlockActionsAnswer?>(null)
}

/** The menu's title: its command's words, as a title has no ellipsis. */
internal const val BlockActionsTitle = "Block Actions"
internal const val NoBlockActionsText = "This block offers no actions."
internal const val BlockActionsFailedText = "The remote did not answer."

/**
 * What a person can do with a pane's block now (#1388), in the pane menu's place once **Block Actions…** is tapped. The
 * list is the block's own and of the moment it was [asked] for, so the menu closes with the action it runs ([onRun]).
 */
@Composable
internal fun BlockActionsMenu(expanded: Boolean, asked: BlockActionsAsked?, enabled: Boolean, keyboard: Boolean, onDismiss: () -> Unit, onRun: (BlockAction) -> Unit) {
    VeloMenu(expanded && asked != null, onDismissRequest = onDismiss, anchor = if (keyboard) ({ null }) else null, keepImeTarget = true,
        modifier = if (keyboard) Modifier.dismissWithEscape(onDismiss) else Modifier,
    ) {
        val words = Modifier.padding(horizontal = VeloTheme.sizes.rowPadding, vertical = VeloTheme.sizes.menuPadding)
        Text(BlockActionsTitle, words.semantics { heading() }, color = VeloTheme.surface.secondary, style = VeloTheme.type.body)
        MenuDivider()
        val answer = asked?.answer
        val instead = when {
            answer == null -> "Loading…"
            answer.status != "ok" -> answer.failure
            answer.actions.isEmpty() -> NoBlockActionsText
            else -> null
        }
        if (instead != null || answer == null) {
            Text(instead.orEmpty(), words, color = VeloTheme.surface.secondary, style = VeloTheme.type.body)
            return@VeloMenu
        }
        val first = remember { FocusRequester() }
        val start = answer.actions.indexOfFirst { it.disabledReason == null }
        for ((index, action) in answer.actions.withIndex()) {
            // The words of a command, but a plugin gave them and they can be of any length.
            MenuItem(action.title, { onRun(action) }, lines = 2, modifier = if (index == start) Modifier.focusRequester(first) else Modifier,
                enabled = enabled && action.disabledReason == null, note = listOfNotNull("On".takeIf { action.checked }, action.disabledReason).joinToString(" · ").ifEmpty { null })
        }
        if (keyboard && start >= 0) LaunchedEffect(answer) { first.requestFocus() }
    }
}
