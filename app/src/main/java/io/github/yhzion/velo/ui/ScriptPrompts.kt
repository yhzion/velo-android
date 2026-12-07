package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ui.theme.PaletteRow
import io.github.yhzion.velo.ui.theme.SelectMenuItem
import io.github.yhzion.velo.ui.theme.VeloPalette
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A question a Rex action asks the person on the phone (#657): an action in the server's configuration file that
 * calls `rex.ui.input` (a line of text) or `rex.ui.pick` (a choice from [items]). The core hands it on once its
 * rules let it through (`Prompt.read` in `rex/Prompt.zig`): Links and questions from Rex is on for this remote and
 * Velo was on the phone's screen. [ended] is the core saying that the question [call] ended without this phone's answer, as when another
 * device answered it first or the server stopped waiting for it: the app closes it.
 */
@Serializable
internal data class ScriptPrompt(
    val call: String,
    val ended: Boolean = false,
    val action: String? = null,
    val kind: String = "",
    val title: String = "",
    val placeholder: String? = null,
    val value: String? = null,
    val confirm: String? = null,
    val multiple: Boolean = false,
    val allowOther: Boolean = false,
    val items: List<Item> = emptyList(),
) {
    @Serializable
    data class Item(
        val id: String, val title: String, val subtitle: String? = null, val icon: String? = null, val detail: String? = null,
        val selected: Boolean = false,
    )

    /** A line of text, not a choice. */
    val input: Boolean get() = kind == "input"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): ScriptPrompt? = text?.let { runCatching { json.decodeFromString<ScriptPrompt>(it) }.getOrNull() }
    }
}

/** The person's answer, as the `promptAnswered` op carries it: the core checks it against the question (`Prompt.reply`). */
internal sealed interface PromptAnswer {
    data class Text(val text: String) : PromptAnswer
    data class Ids(val ids: List<String>) : PromptAnswer
    data object Cancelled : PromptAnswer

    fun json(): JsonObject = JsonObject(
        when (this) {
            is Text -> mapOf("text" to JsonPrimitive(text))
            is Ids -> mapOf("ids" to JsonArray(ids.map(::JsonPrimitive)))
            Cancelled -> mapOf("cancelled" to JsonPrimitive(true))
        },
    )
}

/** The remote a question came from: [io.github.yhzion.velo.HostConnection.promptLink] in the app. */
internal interface PromptLink {
    /** The remote is still there to answer. */
    val live: Boolean
    fun answered(call: String, answer: PromptAnswer)
    /**
     * This phone does not show the question: the core answers it `not_supported`, and the other devices keep it.
     * [busy]: another remote's question is on the phone, and a new one does not replace it.
     */
    fun declined(call: String, busy: Boolean = false)
}

/** A question on the phone, with the remote that asked it and that remote's name ([remote]). */
internal class HeldPrompt(val link: PromptLink, val prompt: ScriptPrompt, val remote: String)

/** What the app does with a question, or the end of one, from a remote ([promptStep]). */
internal enum class PromptStep {
    /** Shows it: the phone shows no other remote's question. */
    Show,
    /** Declines it: the switch is off, Velo is not on the phone's screen, or no workspace there shows questions. */
    Decline,
    /** Declines it as busy: another remote's question is on the phone, where the person may be about to answer it. */
    Busy,
    /** Closes the question on the phone: it ended. */
    Close,
    /** Nothing: the end of a question the phone does not show. */
    Ignore,
}

/**
 * What the app does with [prompt] from [link] ([io.github.yhzion.velo.AppController.receivePrompt]), as
 * [urlOpenStop] decides for a link. [enabled] is the person's switch, [resumed] that Velo is on the phone's screen,
 * [hosts] the workspaces there that show questions, and [held] the question on the phone now. A question is never
 * swapped for another remote's while the person may be about to answer it, as [UrlOpens] keeps a link question;
 * one remote asks one question at a time, so its newer one takes the place of its older one.
 */
internal fun promptStep(prompt: ScriptPrompt, link: PromptLink, held: HeldPrompt?, enabled: Boolean, resumed: Boolean, hosts: Int): PromptStep =
    when {
        prompt.ended -> if (held?.link === link && held.prompt.call == prompt.call) PromptStep.Close else PromptStep.Ignore
        !enabled || !resumed || hosts == 0 -> PromptStep.Decline
        held != null && held.link !== link && held.link.live -> PromptStep.Busy
        else -> PromptStep.Show
    }

/**
 * Shows the question a Rex action asks ([AppController.scriptPrompt]) over the workspace on screen, in the command
 * palette. While no workspace is on screen the app declines a question ([AppController.promptHosts]), and one this
 * workspace held is declined when it leaves the screen: it would not be seen. The core closes a question whose time
 * is over. With more than one remote connected, the palette names the remote that asks.
 */
@Composable
internal fun ScriptPromptHost(app: AppController) {
    DisposableEffect(app) {
        app.promptHosts++
        onDispose {
            app.promptHosts--
            if (app.promptHosts == 0) app.scriptPrompt?.let { held ->
                app.scriptPrompt = null
                held.link.declined(held.prompt.call)
            }
        }
    }
    val held = app.scriptPrompt ?: return
    if (!held.link.live) return
    val remote = held.remote.ifBlank { null }?.takeIf { app.connectedRemotes > 1 }
    key(held) {
        ScriptPromptPalette(held.prompt, remote) { answer ->
            if (app.scriptPrompt === held) app.scriptPrompt = null
            held.link.answered(held.prompt.call, answer)
        }
    }
}

/**
 * A question in the command palette: its title first, after the name of the [remote] that asks when the phone has
 * more than one, with the action that asks it, then the field, which takes the text of an input question and filters
 * the items of a pick. A single pick answers with the item tapped (or the first one Enter finds); a pick that allows
 * other text offers the typed text as well; a multiple pick checks items and answers with [ScriptPrompt.confirm].
 * Closing the palette answers that the person closed the question.
 *
 * The question comes up uninvited, maybe while the person types into the terminal on a hardware keyboard: as the SSH
 * pool's questions ([UninvitedKeys]), nothing in it is focused and no keyboard comes up until the person touches it,
 * so keys typed for the terminal neither fill its field nor answer it. With an accessibility service on, its controls
 * take focus at once.
 */
@Composable
internal fun ScriptPromptPalette(prompt: ScriptPrompt, remote: String? = null, onAnswer: (PromptAnswer) -> Unit) {
    val keys = rememberUninvitedKeys()
    val gate = Modifier.keyFocusAfterTouch(keys.canFocus)
    var query by remember { mutableStateOf(if (prompt.input) prompt.value.orEmpty() else "") }
    val chosen = remember { mutableStateListOf<String>().apply { addAll(prompt.items.filter { it.selected }.map { it.id }) } }
    val confirm = prompt.confirm?.ifBlank { null } ?: "Done"
    val typed = query.trim()
    val matches = if (prompt.input) emptyList() else prompt.items.filter {
        typed.isEmpty() || it.title.contains(typed, true) || it.subtitle?.contains(typed, true) == true
    }
    val other = prompt.allowOther && typed.isNotEmpty()
    val first = matches.firstOrNull()
    val onGo: () -> Unit = {
        when {
            prompt.input -> onAnswer(PromptAnswer.Text(query))
            // A multiple pick answers in the question's order: the core keeps that order too.
            prompt.multiple -> onAnswer(PromptAnswer.Ids(prompt.items.map { it.id }.filter { it in chosen }))
            first != null -> onAnswer(PromptAnswer.Ids(listOf(first.id)))
            other -> onAnswer(PromptAnswer.Text(typed))
            else -> {}
        }
    }

    VeloPalette(
        query, { query = it }, onGo = onGo, onDismissRequest = { onAnswer(PromptAnswer.Cancelled) }, modifier = keys.touch,
        // The question's title is the palette's first line, so the field does not repeat it.
        placeholder = prompt.placeholder?.ifBlank { null } ?: if (prompt.input) "" else "Filter",
        keyFocus = keys.canFocus,
    ) {
        item {
            // As the command palette's "No matching command": the palette's own words, not a row.
            Column(Modifier.padding(VeloTheme.sizes.menuPadding)) {
                // As a pane alert names its remote: "remote · title".
                Text(listOfNotNull(remote, prompt.title).joinToString(" · "), style = VeloTheme.type.body, color = VeloTheme.surface.secondary)
                prompt.action?.ifBlank { null }?.let { Text("Asked by $it", style = VeloTheme.type.caption, color = VeloTheme.surface.secondary) }
            }
        }
        when {
            prompt.input -> item { PaletteRow(confirm, modifier = gate, onClick = onGo) }
            else -> {
                items(matches) { item ->
                    val note = listOfNotNull(item.subtitle, item.detail).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { null }
                    SelectMenuItem(
                        item.title, selected = prompt.multiple && item.id in chosen, note = note, modifier = gate, checkbox = prompt.multiple,
                        onClick = {
                            if (!prompt.multiple) onAnswer(PromptAnswer.Ids(listOf(item.id)))
                            else if (!chosen.remove(item.id)) chosen.add(item.id)
                        },
                    )
                }
                if (other) item { PaletteRow("Use “$typed”", modifier = gate, onClick = { onAnswer(PromptAnswer.Text(typed)) }) }
                if (matches.isEmpty() && !other) item {
                    Text("No matching item", Modifier.padding(VeloTheme.sizes.menuPadding), style = VeloTheme.type.body,
                        color = VeloTheme.surface.secondary)
                }
                if (prompt.multiple) item { PaletteRow(confirm, modifier = gate, onClick = onGo) }
            }
        }
    }
}
