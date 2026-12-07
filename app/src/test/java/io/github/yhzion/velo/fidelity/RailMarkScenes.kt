package io.github.yhzion.velo.fidelity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.ui.ConnectionMark
import io.github.yhzion.velo.ui.ConnectionMarkIcon
import io.github.yhzion.velo.ui.FakeRemoteIconRules
import io.github.yhzion.velo.ui.InputPausedCapsule
import io.github.yhzion.velo.ui.LocalRemoteIconRules
import io.github.yhzion.velo.ui.StripRemote
import io.github.yhzion.velo.ui.StripRemoteName
import io.github.yhzion.velo.ui.connectionMark
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rounded

/**
 * The RailMark board of #325, drawn as the app draws its parts so that they can be measured by test tag: the rail's
 * connection mark in its three states for four icons (rail-mark-<up|busy|down>-<id>, each on a 64 tile of the rail's
 * ground with the mark at the rail's 22), the capsule over paused panes reconnecting and failed (capsule-busy,
 * capsule-down), and the overview's remote name cells (overview-name-<name>). The icon rules are fixed answers: every
 * id reads as itself.
 */
val RailMarkScenes: Map<String, @Composable () -> Unit> = linkedMapOf(
    "rail-mark" to { RailMarkScene() },
)

/** The board's rows: the icon and the remote that has it. */
private val boardIcons = listOf("laptop", "server", "cloud", "globe")

private val boardStates: List<Pair<String, ConnectionMark>> = listOf(
    "up" to connectionMark("connected", removed = false),
    "busy" to connectionMark("reconnecting", removed = false),
    "down" to connectionMark("error", removed = false),
)

/** The overview names of the board: build-server (active, no icon chosen), home-nas (Server), studio-vm (Cloud). */
private val boardNames = listOf(
    StripRemote("remote:build-server", "build-server", active = true, connected = true, chips = emptyList(), icon = ""),
    StripRemote("remote:home-nas", "home-nas", active = false, connected = true, chips = emptyList(), icon = "server"),
    StripRemote("remote:studio-vm", "studio-vm", active = false, connected = true, chips = emptyList(), icon = "cloud"),
)

private val identityIcons = FakeRemoteIconRules(parsed = FakeRemoteIconRules.DesignIcons.associate { it.id to it.id })

@Composable
private fun RailMarkScene() = VeloTheme(UiSize.Medium) {
    CompositionLocalProvider(LocalRemoteIconRules provides identityIcons) {
        val surface = VeloTheme.surface
        Column(Modifier.fillMaxSize().background(VeloTheme.colors.backdrop.surface).padding(48.dp), verticalArrangement = Arrangement.spacedBy(32.dp)) {
            Column(Modifier.testTag("rail-states").clip(rounded(16.dp)).background(surface.surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // The icon's name above its three states, not beside them: a name column as wide as the
                // board's would leave the phone's 393 dp window 135 dp short of the three 64 dp tiles, and
                // Compose clips the last states into slivers or away (#349).
                for (icon in boardIcons) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(icon, color = surface.text, style = VeloTheme.type.body)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for ((state, mark) in boardStates) {
                            Box(Modifier.testTag("rail-mark-$state-$icon").size(64.dp).clip(rounded(20.dp)).background(surface.surface),
                                contentAlignment = Alignment.Center) {
                                ConnectionMarkIcon(mark, icon, size = VeloTheme.medium(22.dp))
                            }
                        }
                    }
                }
            }
            // The two panels sit side by side only where the window is wide enough for both whole:
            // side by side needs about 632 dp (the capsule's line is 284 dp at the board's type and
            // the three 72 dp name cells with their 20 dp paddings and the row's 28 dp gap make the
            // other 348), and the phone's 393 dp gave each panel 134 dp, which clipped home-nas to a
            // 9.9 dp sliver, lost studio-vm and cut the capsule's words (maxLines = 1). Under it they
            // stack one over the other, whole (#349).
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val panels: @Composable (Modifier) -> Unit = { panelModifier ->
                    Column(panelModifier.testTag("capsule-states").clip(rounded(12.dp)).background(Color.Black).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        InputPausedCapsule(boardStates[1].second, "laptop", Modifier.testTag("capsule-busy"))
                        InputPausedCapsule(boardStates[2].second, "laptop", Modifier.testTag("capsule-down"))
                    }
                    Row(panelModifier.testTag("overview-names").clip(rounded(12.dp)).background(Color.Black).padding(20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                        for (remote in boardNames) StripRemoteName(remote)
                    }
                }
                if (maxWidth < 640.dp) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(28.dp)) { panels(Modifier) }
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) { panels(Modifier.weight(1f)) }
            }
        }
    }
}
