package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.ui.theme.GroupCard
import io.github.yhzion.velo.ui.theme.GroupDivider
import io.github.yhzion.velo.ui.theme.GroupHeader
import io.github.yhzion.velo.ui.theme.NavigationRow
import io.github.yhzion.velo.ui.theme.SettingRow
import io.github.yhzion.velo.ui.theme.SwitchRow
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloSlider
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.groupBleed
import io.github.yhzion.velo.ui.theme.groupInset
import io.github.yhzion.velo.ui.theme.saidElsewhere
import io.github.yhzion.velo.ui.theme.shownSetting
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

private val PaneStyles = listOf("comfortable", "compact")

/**
 * Appearance (canvas SetAppearance block): the interface's size, pane style, overview, where the
 * rail sits, where minimized windows sit, what closing a session's last tab does, balancing splits after this phone's
 * split or close and keeping the screen on;
 * the active pane's highlight; the terminal's font, which opens Terminal Font ([openFont]), its size with a sample,
 * improving the contrast of text that is hard to read, and the cursor's shape with Force style.
 */
@Composable
internal fun AppearanceSettings(host: SettingsHost, openFont: () -> Unit) {
    val s = host.settings
    Column(Modifier.fillMaxWidth().testTag("appearance-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Interface", Modifier.testTag("appearance-interface-header"), first = true)
        GroupCard(Modifier.testTag("appearance-interface-group")) {
            SettingRow("Size", tag = "appearance-size") {
                VeloSegmented(UiSize.entries, s.uiSize, { it.name }, Modifier.testTag("appearance-size-options"),
                    optionTag = { "appearance-size-${it.name.lowercase()}" }, onPick = s::saveUiSize)
            }
            GroupDivider()
            SettingRow("Pane style", tag = "appearance-pane-style") {
                VeloSegmented(PaneStyles, s.paneStyle, { it.replaceFirstChar(Char::uppercaseChar) }, Modifier.testTag("appearance-pane-style-options"),
                    optionTag = { "appearance-pane-style-$it" }) {
                    s.savePaneStyle(it)
                    host.pushDisplay()
                }
            }
            GroupDivider()
            OverviewLayoutSetting(s)
            GroupDivider()
            RailPositionSetting(s, host.railRules, host.shakeSensor)
            GroupDivider()
            CapsuleCornerRow(shownCorner(s.capsuleCorner), s::saveCapsuleCorner)
            GroupDivider()
            SettingRow("Closing last tab", tag = "appearance-last-tab") {
                VeloSegmented(LastTabClose.entries, s.lastTabClose, { it.label }, Modifier.testTag("appearance-last-tab-options"),
                    optionTag = { "appearance-last-tab-${it.saved}-option" }, onPick = s::saveLastTabClose)
            }
            GroupDivider()
            SettingRow("Undo Close lasts", tag = "appearance-undo-close") {
                VeloSegmented(UndoCloseLasts.entries, s.undoCloseLasts, { it.label }, Modifier.testTag("appearance-undo-close-options"),
                    optionTag = { "appearance-undo-close-${it.saved}-option" }) { lasts ->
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
            }, tag = "appearance-auto-balance")
            GroupDivider()
            SwitchRow("Keep screen on while using Velo", s.keepScreenOn, s::saveKeepScreenOn, tag = "appearance-keep-screen-on")
        }
        PaneHighlightSettings(s)
        GroupHeader("Terminal", Modifier.testTag("appearance-terminal-header"))
        GroupCard(Modifier.testTag("appearance-terminal-group")) {
            NavigationRow("Font", openFont, value = s.font.label, tag = "appearance-font")
            GroupDivider()
            FontSizeSetting(host)
            GroupDivider()
            SwitchRow(TEXT_CONTRAST, s.textContrast, { on ->
                s.saveTextContrast(on)
                // Every remote's core draws its text by it.
                host.pushSetting("textContrast", on)
            }, subtitle = TEXT_CONTRAST_LINE, tag = "appearance-text-contrast")
            GroupDivider()
            SettingRow("Cursor style", tag = "appearance-cursor-style") {
                VeloSegmented(CursorStyle.entries, s.cursorStyle, { it.name }, Modifier.testTag("appearance-cursor-style-options"),
                    optionTag = { "appearance-cursor-style-${it.saved}" }) {
                    s.saveCursorStyle(it)
                    host.pushSetting(CURSOR_SETTING, cursorSetting(s))
                }
            }
            GroupDivider()
            SwitchRow("Force style", s.forceCursorStyle, {
                s.saveForceCursorStyle(it)
                host.pushSetting(CURSOR_SETTING, cursorSetting(s))
            }, subtitle = "Keep this cursor when a program asks for another", tag = "appearance-force-cursor-style")
        }
    }
}

/**
 * The core setting that carries how long a close is held for Undo Close (#793): the seconds of
 * [UndoCloseLasts], 0 for Off.
 */
internal const val UNDO_CLOSE_SETTING = "undoCloseSecs"

internal const val TEXT_CONTRAST = "Improve text contrast"

/** What the switch does: the core's rule for a cell's text against its background (#653). */
internal const val TEXT_CONTRAST_LINE =
    "Text whose color is too close to its background is lightened or darkened until it reads."

/** A cursor shape for a program that asks for none ([Settings.cursorStyle]); [saved] is also its name in the core's `cursor` setting. */
enum class CursorStyle(val saved: String) {
    Block("block"), Bar("bar"), Underline("underline");

    companion object {
        fun parse(saved: String?): CursorStyle = entries.firstOrNull { it.saved == saved } ?: Block
    }
}

/** The core setting that carries the cursor's shape and Force style. */
internal const val CURSOR_SETTING = "cursor"

/** The value of [CURSOR_SETTING]: the chosen shape and whether a program's own shape gives way to it. */
internal fun cursorSetting(s: Settings): JsonObject = buildJsonObject {
    put("style", s.cursorStyle.saved)
    put("force", s.forceCursorStyle)
}

/**
 * The terminal's font size: its value beside its name, a slider under them that has the row's width, and the sample.
 * The slider says the name and the value, so a screen reader stops on it alone and hears them once (#200).
 */
@Composable
private fun FontSizeSetting(host: SettingsHost) {
    val s = host.settings
    val space = VeloTheme.space
    val value = fontSizeValue(s.fontSize)
    Row(
        Modifier.groupBleed().shownSetting("appearance-font-size").testTag("appearance-font-size-row").fillMaxWidth().groupInset().padding(end = space.s4, top = VeloTheme.medium(14.dp)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(FontSizeName, Modifier.testTag("appearance-font-size-label").saidElsewhere(FontSizeName), style = VeloTheme.type.body, color = VeloTheme.surface.text)
        Text(value, Modifier.testTag("appearance-font-size-value").saidElsewhere(value), style = VeloTheme.type.value, color = VeloTheme.surface.secondary)
    }
    // The slider and the sample keep 16 from both sides of the group, as the label does.
    Column(Modifier.fillMaxWidth().padding(end = space.s4, bottom = space.s16)) {
        VeloSlider(
            s.fontSize, { s.saveFontSize(it.roundToInt().toFloat()) },
            Modifier.fillMaxWidth().testTag("appearance-font-size-slider").semantics {
                contentDescription = FontSizeName
                stateDescription = value
            },
            valueRange = 8f..24f, steps = 15,
            onValueChangeFinished = { host.pushSetting("fontSize", s.fontSize) },
        )
        FontSizePreview(host)
    }
}

/** What the font size slider is called, by a screen reader as on the row. */
private const val FontSizeName = "Font size"

/** The font size as a whole number: the text beside the slider and the slider's own state say it alike. */
fun fontSizeValue(size: Float): String = size.roundToInt().toString()
