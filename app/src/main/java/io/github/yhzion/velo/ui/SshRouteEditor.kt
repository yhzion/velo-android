package io.github.yhzion.velo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.core.ProxyScheme
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.core.draft
import io.github.yhzion.velo.core.isSshLocator
import io.github.yhzion.velo.core.jumpPicks
import io.github.yhzion.velo.core.jumpRemote
import io.github.yhzion.velo.core.ownHopSentence
import io.github.yhzion.velo.core.problem
import io.github.yhzion.velo.core.readyToConfirm
import io.github.yhzion.velo.core.route
import io.github.yhzion.velo.core.withTypedHopAdded
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.RowIconButton
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme

/** The row that opens an ssh login's jump hosts and proxy (#886), named as the Tailscale sign-in card's Advanced row is. */
internal const val ADVANCED_ROW = "Advanced"

/** What the Advanced row says while its rows cannot be confirmed, a refused field, a hop added that is the login's own address, or a proxy without its host or port: the reasons are under the row, where the keyboard may hide them. */
internal const val NEEDS_ATTENTION = "Needs attention"

/** What the Advanced rows hold, under their row. */
internal const val ROUTE_NOTE =
    "SSH hosts to connect through first, in order, and a proxy for the connection. Kept on this phone. Velo connects through the proxy first, then the jump hosts."

/** The saved ssh remotes offered as a jump host, over their rows. */
internal const val JUMP_PICKS_TITLE = "Saved SSH remotes"

/** What the row of a jump host picked from the saved remotes says once no saved remote has its login. */
internal const val JUMP_REMOVED_NOTE = "Not saved on this phone any more"

/**
 * What the proxy's password field says under itself. Velo asks for the proxy's password when a proxy requires sign-in
 * (#888, `SshQuestions.autoAnswer`) and never keeps it on this phone, so the value typed here is not used or saved.
 */
internal const val PROXY_PASSWORD_NOTE = "Velo does not use this password and never keeps it on this phone; it asks when a proxy requires sign-in."

/** What the proxy's host field says under itself while the proxy's host and port are both blank: why the rows wait, which no error says. */
internal const val PROXY_MISSING_NOTE = "Enter the proxy's host and port."

/** The proxy's fields, by their labels; the search finds Proxy by them too. */
internal const val PROXY_HOST = "Proxy host"
internal const val PROXY_PORT = "Proxy port"
internal const val PROXY_USERNAME = "Proxy username"

/** What a jump host's row shows: its [name], the [login] under it (a saved remote's), and a [note] when no saved remote has it any more. */
internal data class JumpRow(val name: String, val login: String? = null, val note: String? = null)

/**
 * What the row of the jump host [jump] says among the [saved] remotes: a saved remote's label over its login; the hop alone for one
 * that was typed; and for one kept as a saved remote's locator which no saved remote has any more, the login and a line that says so
 * (its remote was removed: the hop still names the login).
 */
internal fun jumpRow(jump: String, saved: List<Remote>): JumpRow {
    val remote = jumpRemote(jump, saved)
    return when {
        remote != null -> JumpRow(remote.label.ifEmpty { "Remote" }, sshLogin(remote.url))
        isSshLocator(jump) -> JumpRow(sshLogin(jump), note = JUMP_REMOVED_NOTE)
        else -> JumpRow(jump)
    }
}

/** The proxy choices of the Advanced rows: none, then the two kinds a proxy can be. */
private val proxyChoices: List<ProxyScheme?> = listOf(null, ProxyScheme.Socks5, ProxyScheme.Http)

/** A caption that is a heading too, as a settings group's is: a screen reader can jump to what it names. */
@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth().semantics { heading() }, style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
}

/**
 * The Advanced rows of an ssh login (#886): the [Advanced row][ADVANCED_ROW], which [onToggle] opens and closes ([expanded]), and
 * while it is open the jump hosts and the proxy of [draft]. The rows keep nothing: every change is [onChange]'s, so "Add Remote…"
 * holds the draft until its confirm, and a remote's details keep each change as it is made ([SshRouteSetting]). A hop is typed as
 * `user@host` and added with Add jump host, or picked from the [saved] ssh remotes, for the login [target] (which is not offered as
 * its own jump host); each can be moved up or down and removed. The hop being typed is refused under its field while it is no login,
 * already there or the login itself, and so is the proxy while its host, port or username is refused ([SshRouteDraft.problem]); a hop
 * added that is the login's own address says so on its row ([ownHopSentence]). While the rows cannot be confirmed
 * ([SshRouteDraft.readyToConfirm]), open or closed, the Advanced row says that something needs attention: the reasons are under it,
 * where the keyboard may hide them. A proxy chosen with its host and port blank shows no error and says under its host what it waits
 * for. The proxy's password has a hidden field of its own, which no saved form keeps and no connection uses.
 *
 * [tagPrefix] names the parts for tests: `-advanced-row` and `-advanced-value`, `-jump-N` (the Nth hop) and `-jump-N-problem`, `-jump-host`
 * (the field), `-jump-add`, `-jump-pick-N`, `-proxy-none`, `-proxy-socks5`, `-proxy-http`, `-proxy-host` (and `-proxy-host-help`),
 * `-proxy-port`, `-proxy-username` and `-proxy-password`.
 */
@Composable
internal fun SshRouteRows(
    expanded: Boolean, onToggle: () -> Unit, draft: SshRouteDraft, onChange: (SshRouteDraft) -> Unit, saved: List<Remote>, target: String,
    tagPrefix: String,
) {
    val s = VeloTheme.sizes
    val c = VeloTheme.surface
    val mono = VeloTheme.type.caption.copy(fontFamily = FontFamily.Monospace)
    val problem = draft.problem(target)
    // Picking keeps a hop being typed where it is, to be added after: it is not thrown away for the one picked.
    fun pick(remote: Remote) = onChange(draft.copy(jumps = draft.jumps + remote.url))
    fun move(index: Int, to: Int) = onChange(draft.copy(jumps = draft.jumps.toMutableList().apply { add(to, removeAt(index)) }))
    fun remove(index: Int) = onChange(draft.copy(jumps = draft.jumps.filterIndexed { at, _ -> at != index }))
    NavigationRow(ADVANCED_ROW, onToggle, tag = "$tagPrefix-advanced",
        // While the rows cannot be confirmed it says so, open or closed: the reasons are under it, where the keyboard may hide them.
        value = if (draft.readyToConfirm(target)) null else NEEDS_ATTENTION,
        modifier = Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        icon = if (expanded) Icons.Default.ExpandMore else Icons.AutoMirrored.Filled.KeyboardArrowRight)
    if (expanded) {
        Text(ROUTE_NOTE, Modifier.testTag("$tagPrefix-note"), style = VeloTheme.type.caption, color = c.secondary)
        draft.jumps.forEachIndexed { index, jump ->
            val row = jumpRow(jump, saved)
            // A hop that became the login's own address, as when the dialog's address is changed after it was added, says so where it is.
            val own = ownHopSentence(jump, target)
            Row(Modifier.fillMaxWidth().heightIn(min = s.row).testTag("$tagPrefix-jump-$index"), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(s.cellInset)) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(row.name, style = VeloTheme.type.body, color = c.text)
                    row.login?.let { Text(it, style = mono, color = c.secondary) }
                    row.note?.let { Text(it, style = VeloTheme.type.caption, color = c.secondary) }
                    own?.let { Text(it, Modifier.testTag("$tagPrefix-jump-$index-problem"), style = VeloTheme.type.caption, color = c.dangerText) }
                }
                RowIconButton(Icons.Default.ArrowUpward, "Move ${row.name} Up", { move(index, index - 1) }, enabled = index > 0)
                RowIconButton(Icons.Default.ArrowDownward, "Move ${row.name} Down", { move(index, index + 1) }, enabled = index < draft.jumps.lastIndex)
                RowIconButton(Icons.Default.Close, "Remove ${row.name}", { remove(index) })
            }
        }
        VeloTextField(draft.typed, { onChange(draft.copy(typed = it)) }, Modifier.fillMaxWidth(), label = "Jump host", placeholder = "user@host", mono = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), error = problem?.jump, tagPrefix = "$tagPrefix-jump-host")
        VeloButton("Add jump host", { onChange(draft.withTypedHopAdded()) }, enabled = draft.typed.isNotBlank() && problem?.jump == null,
            tag = "$tagPrefix-jump-add")
        val picks = jumpPicks(saved, draft.jumps, target)
        if (picks.isNotEmpty()) Caption(JUMP_PICKS_TITLE, Modifier.padding(top = VeloTheme.space.s8).testTag("$tagPrefix-jump-picks-title"))
        picks.forEachIndexed { index, remote ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = s.row).testTag("$tagPrefix-jump-pick-$index")
                    .clickable(role = Role.Button, onClickLabel = "Add as a jump host") { pick(remote) }.padding(vertical = s.cellInset),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(s.cellInset),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(remote.label.ifEmpty { "Remote" }, style = VeloTheme.type.body, color = c.text)
                    Text(sshLogin(remote.url), style = mono, color = c.secondary)
                }
                Icon(Icons.Default.Add, null, Modifier.size(s.iconSmall), tint = c.secondary)
            }
        }
        Caption("Proxy", Modifier.padding(top = VeloTheme.space.s8).testTag("$tagPrefix-proxy-title"))
        // The choice says what it chooses to a screen reader, as the icon grid's does (`RemoteIcons.kt`).
        VeloSegmented(proxyChoices, draft.scheme, { it?.label ?: "None" }, Modifier.testTag("$tagPrefix-proxy").semantics { contentDescription = "Proxy" },
            optionTag = { "$tagPrefix-proxy-${it?.name?.lowercase() ?: "none"}" }) { onChange(draft.copy(scheme = it)) }
        if (draft.scheme != null) {
            VeloTextField(draft.host, { onChange(draft.copy(host = it)) }, Modifier.fillMaxWidth(), label = PROXY_HOST, placeholder = "proxy.example.com",
                mono = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), error = problem?.host,
                help = if (draft.host.isBlank() && draft.port.isBlank()) PROXY_MISSING_NOTE else null, tagPrefix = "$tagPrefix-proxy-host")
            VeloTextField(draft.port, { onChange(draft.copy(port = it)) }, Modifier.fillMaxWidth(), label = PROXY_PORT, placeholder = "1080", mono = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), error = problem?.port, tagPrefix = "$tagPrefix-proxy-port")
            VeloTextField(draft.username, { onChange(draft.copy(username = it)) }, Modifier.fillMaxWidth(), label = PROXY_USERNAME, placeholder = "Optional",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false), error = problem?.username,
                tagPrefix = "$tagPrefix-proxy-username")
            // Memory only, as an answer to an SSH question is: a password is never saved with the screen's state.
            VeloTextField(draft.password, { onChange(draft.copy(password = it)) }, Modifier.fillMaxWidth(), label = "Proxy password",
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                visualTransformation = PasswordVisualTransformation(), help = PROXY_PASSWORD_NOTE, tagPrefix = "$tagPrefix-proxy-password")
        }
    }
}

/**
 * The Advanced rows in an ssh remote's details (#886): what the phone keeps for its login, kept at once, as New Tab with's are: a
 * change is kept when it changes what the rows would keep. A change that cannot be kept (a refused hop or proxy field, a proxy
 * without its host or port) shows what is wrong with it and leaves what was kept before. The draft is remembered, not saved with the
 * screen's state: it holds the proxy's password for as long as the panel is open.
 */
@Composable
internal fun SshRouteSetting(app: AppController, remote: Remote) {
    var draft by remember(remote.url) { mutableStateOf(app.store.sshRoute(remote.url)?.draft() ?: SshRouteDraft()) }
    // Open on what is kept, so the rows are seen at once; closed while there is nothing to show.
    var expanded by remember(remote.url) { mutableStateOf(draft.jumps.isNotEmpty() || draft.scheme != null) }
    SshRouteRows(expanded, { expanded = !expanded }, draft, { next ->
        val before = draft.route()
        draft = next
        // Kept once what the rows would keep changes: typing the password, which they never keep, saves nothing.
        if (next.route() != before) app.saveSshRoute(remote.url, next)
    }, saved = app.saved, target = remote.url, tagPrefix = "remote-details")
}
