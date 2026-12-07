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
import androidx.compose.foundation.layout.width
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
        // The measures here are the window's own, before the board's padding: the padding is one of the things they
        // choose.
        BoxWithConstraints(Modifier.fillMaxSize().background(VeloTheme.colors.backdrop.surface)) {
            // The board keeps the app's 48 dp edge padding where the window holds the down capsule whole that way:
            // the capsule is 300.6 dp at the board's type, 340.6 dp with its panel's 20 dp paddings, and 340.6 + the
            // board's 96 dp of padding is 436.6 dp of window. Under that the board draws with 16 dp of padding, which
            // leaves the phone's 392.8 dp window 360.8 dp for its rows; the capsule panel's 340.6 dp fits in them
            // whole, where 48 dp of padding left 296.8 dp and clipped the capsule's words to an ellipsis
            // (maxLines = 1) (#349).
            val edge = if (maxWidth < 437.dp) 16.dp else 48.dp
            // The icon's name stands above its three states where the window is tall enough: the name's line adds
            // 29.0 dp to each group and makes rail-states 441.9 dp tall, and with the lower row stacked (291.2 dp)
            // the board is 765.1 dp tall, 861.1 dp of window at the app's 48 dp padding. Under that the name stands
            // in a 72 dp cell beside its states, which keeps each group at the tiles' 64 dp and makes rail-states
            // 326 dp and the whole board 649.2 dp — the folded window's 654.9 dp inside holds it; its 751 dp once
            // left the lower row's name cells a height of 0 (#349). The bar phone's 893.7 dp and the unfolded
            // window's 1088 dp keep the names above.
            val nameBeside = maxHeight < 862.dp
            Column(Modifier.fillMaxSize().padding(edge), verticalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.testTag("rail-states").clip(rounded(16.dp)).background(surface.surface).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (icon in boardIcons) {
                        val tiles: @Composable () -> Unit = {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                for ((state, mark) in boardStates) {
                                    Box(Modifier.testTag("rail-mark-$state-$icon").size(64.dp).clip(rounded(20.dp)).background(surface.surface),
                                        contentAlignment = Alignment.Center) {
                                        ConnectionMarkIcon(mark, icon, size = VeloTheme.medium(22.dp))
                                    }
                                }
                            }
                        }
                        if (nameBeside) Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) {
                                Text(icon, color = surface.text, style = VeloTheme.type.body)
                            }
                            tiles()
                        } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(icon, color = surface.text, style = VeloTheme.type.body)
                            tiles()
                        }
                    }
                }
                // The two panels sit side by side only where the row is wide enough for both whole: the down capsule
                // is 300.6 dp at the board's type, 340.6 dp with its panel's 20 dp paddings, and twice that with the
                // row's 28 dp gap is 709.1 dp of the row's width — the window less the board's own padding, which is
                // what maxWidth measures here. The phone's 360.8 dp and the folded width's 378.7 dp stack the panels
                // one over the other, whole; the unfolded width's 725.0 dp keeps one panel beside the other, each
                // half 348.5 dp. It was once a 640 dp test said to measure the window, and the side-by-side need was
                // counted with the busy capsule's 284 dp alone: between 640 and 709 dp of row width both stories
                // clip the down capsule, and no drawn width sits in that band. The phone's 393 dp window once gave
                // each panel 134 dp, which clipped home-nas to a 9.9 dp sliver, lost studio-vm and cut the capsule's
                // words (maxLines = 1) (#349).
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
                    if (maxWidth < 710.dp) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(28.dp)) { panels(Modifier) }
                    else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) { panels(Modifier.weight(1f)) }
                }
            }
        }
    }
}
