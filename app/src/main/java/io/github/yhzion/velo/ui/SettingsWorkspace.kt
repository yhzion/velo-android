package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.shownSetting
import io.github.yhzion.velo.ui.theme.saidElsewhere
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloTheme

internal const val OverviewCaption = "Arrange tab previews."
internal const val RailCaption = "Dynamic can switch sides."
internal const val SwitchCaption = "Move the rail to the other side."
internal const val LastTabCaption = "Close asks before ending the session."
internal const val BalanceCaption = "Only for changes on this device."

/** SettingRow has no subtitle slot. Keep both lines together beside the control at ordinary widths. */
@Composable
internal fun WorkspaceChoice(label: String, caption: String, tag: String, saidByControl: Boolean = false, control: @Composable () -> Unit) {
    val gap = VeloTheme.space.s8
    Layout(
        modifier = Modifier.groupBleed().shownSetting(tag).testTag("$tag-row").fillMaxWidth().groupInset()
            .heightIn(min = VeloTheme.sizes.row).padding(vertical = VeloTheme.space.s4),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, Modifier.testTag("$tag-label").saidElsewhere(label, saidByControl),
                    style = VeloTheme.type.body, color = VeloTheme.surface.text)
                Text(caption, Modifier.testTag("$tag-caption"), style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
            }
            Box { control() }
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val end = children[1].measure(loose)
        val room = constraints.maxWidth - end.width - gap.roundToPx()
        // Keep at least enough room for unbroken words. Larger text can put the control below the caption.
        val beside = children[0].minIntrinsicWidth(Constraints.Infinity) <= room && room >= 100.dp.roundToPx()
        val text = children[0].measure(if (beside) loose.copy(maxWidth = room) else loose)
        val content = if (beside) maxOf(text.height, end.height) else text.height + gap.roundToPx() + end.height
        val height = maxOf(content, constraints.minHeight)
        layout(constraints.maxWidth, height) {
            text.placeRelative(0, if (beside) (height - text.height) / 2 else 0)
            if (beside) end.placeRelative(constraints.maxWidth - end.width, (height - end.height) / 2)
            else end.placeRelative(0, height - end.height)
        }
    }
}

@Composable
internal fun WorkspaceSettings(host: SettingsHost) {
    val s = host.settings
    Column(Modifier.fillMaxWidth().testTag("workspace-content")) {
        GroupHeader("Layout", first = true)
        GroupCard {
            OverviewLayoutSetting(s)
            GroupDivider()
            RailPositionSetting(s, host.railRules, host.shakeSensor)
            GroupDivider()
            CapsuleCornerRow(shownCorner(s.capsuleCorner), s::saveCapsuleCorner)
        }
        GroupHeader("Tabs & splits", first = true)
        GroupCard {
            WorkspaceChoice("Closing last tab", LastTabCaption, tag = "workspace-last-tab") {
                VeloSegmented(LastTabClose.entries, s.lastTabClose, { if (it == LastTabClose.KeepSession) "Keep" else "Close" }, Modifier.testTag("workspace-last-tab-options"),
                    optionTag = { "workspace-last-tab-${it.saved}-option" }, onPick = s::saveLastTabClose)
            }
            GroupDivider()
            SettingRow("Undo Close lasts", tag = "workspace-undo-close") {
                VeloSegmented(UndoCloseLasts.entries, s.undoCloseLasts, { it.label }, Modifier.testTag("workspace-undo-close-options"),
                    cellPadding = 4.dp, optionTag = { "workspace-undo-close-${it.saved}-option" }) { lasts ->
                    s.saveUndoCloseLasts(lasts)
                    // Every remote's core hears it: the next close anywhere is held for that time.
                    host.pushSetting(UNDO_CLOSE_SETTING, lasts.secs)
                }
            }
            GroupDivider()
            SwitchRow("Balance splits after opening or closing", s.autoBalanceSplits, { on ->
                s.saveAutoBalanceSplits(on)
                // Every remote's core hears it: the core balances after this phone's own split or close.
                host.pushSetting("autoBalanceSplits", on)
            }, subtitle = BalanceCaption, tag = "workspace-auto-balance")
        }
        GroupHeader("Device", first = true)
        GroupCard {
            SwitchRow("Keep screen on while using Velo", s.keepScreenOn, s::saveKeepScreenOn, tag = "workspace-keep-screen-on")
        }
    }
}
