package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.effectiveLineHeight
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
import java.util.Locale
import kotlin.math.roundToInt

private val PaneStyles = listOf("comfortable", "compact")

/** Appearance and Workspace share the settings shell's entry point, not their lists of rows. */
@Composable
internal fun AppearanceSettings(host: SettingsHost, openFont: () -> Unit) {
    val session = checkNotNull(LocalSettingsSession.current)
    val s = host.settings
    if (session.category == SettingsCategory.Workspace) return WorkspaceSettings(host)
    if (session.level == SettingsLevel.Highlight) return PaneHighlightSettings(s)
    if (session.level == SettingsLevel.Cursor) return CursorSettings(host)
    Column(Modifier.fillMaxWidth().testTag("appearance-content").padding(bottom = VeloTheme.space.s24)) {
        GroupHeader("Display", Modifier.testTag("appearance-interface-header"), first = true)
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
            val highlight = s.paneHighlight
            NavigationRow("Highlight color", { session.openLevel(SettingsLevel.Highlight) },
                tag = "appearance-highlight") {
                Summary(highlight.preset?.label ?: "Custom ${hexOf(highlight.rgb)}", "appearance-highlight-value")
                Box(Modifier.size(VeloTheme.space.s12).background(opaque(highlight.rgb), CircleShape))
            }
        }
        GroupHeader("Terminal", Modifier.testTag("appearance-terminal-header"))
        GroupCard(Modifier.testTag("appearance-terminal-group")) {
            NavigationRow("Font", openFont, tag = "appearance-font") {
                // A family name comes from a file. Even a long one must leave room for the row's title.
                Summary(s.font.label, "appearance-font-value")
            }
            GroupDivider()
            FontSizeSetting(host)
            GroupDivider()
            LineHeightSetting(host)
            GroupDivider()
            SwitchRow(TEXT_CONTRAST, s.textContrast, { on ->
                s.saveTextContrast(on)
                // Every remote's core draws its text by it.
                host.pushSetting("textContrast", on)
            }, subtitle = TEXT_CONTRAST_LINE, tag = "appearance-text-contrast")
            GroupDivider()
            // The four choices need the whole line. Keep the label close without taking room from the cells.
            Column(Modifier.groupBleed().shownSetting("appearance-bold-bright").testTag("appearance-bold-bright-row")
                .groupInset().padding(vertical = VeloTheme.space.s4)) {
                Text(BOLD_BRIGHT, Modifier.testTag("appearance-bold-bright-label"), style = VeloTheme.type.body, color = VeloTheme.surface.text)
                BoxWithConstraints {
                    val share = maxWidth >= VeloTheme.medium(280.dp) && LocalDensity.current.fontScale <= 1f
                    VeloSegmented(BoldBright.entries, s.boldBright, { it.label }, Modifier.testTag("appearance-bold-bright-options"),
                        cellPadding = if (share) VeloTheme.space.s4 else VeloTheme.space.s16, stretch = share,
                        optionTag = { "appearance-bold-bright-${it.saved}" }) {
                        s.saveBoldBright(it)
                        // Every remote's core draws its bold text by it.
                        host.pushSetting(BOLD_BRIGHT_SETTING, it.saved)
                    }
                }
            }
            GroupDivider()
            NavigationRow("Cursor", { session.openLevel(SettingsLevel.Cursor) }, tag = "appearance-cursor") {
                val smooth = if (cursorSmooth(s.cursorSmooth, rememberAnimatorScale())) " · Smooth" else ""
                Summary("${s.cursorStyle.name} · ${cursorThicknessValue(s.cursorThickness)}$smooth", "appearance-cursor-value")
            }
        }
    }
}

@Composable
private fun Summary(value: String, tag: String) {
    Text(value, Modifier.widthIn(max = 196.dp).testTag(tag), style = VeloTheme.type.value,
        color = VeloTheme.surface.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun CursorSettings(host: SettingsHost) {
    val s = host.settings
    // The system's animations decide whether a cursor glides (#906): Reduce Motion turns Smooth movement off, so
    // each core hears the setting again when the scale changes.
    val motion = rememberAnimatorScale()
    // Opening the page sends nothing: a remote that connects is given the cursor setting with its other settings
    // (`pushSettings`), and this only says it again when the system's animations change while the page is open.
    val opened = remember { mutableStateOf(false) }
    LaunchedEffect(motion) {
        if (!opened.value) {
            opened.value = true
            return@LaunchedEffect
        }
        host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion))
    }
    Column(Modifier.padding(vertical = VeloTheme.space.s12)) {
        GroupCard {
            SettingRow("Cursor style", tag = "appearance-cursor-style") {
                VeloSegmented(CursorStyle.entries, s.cursorStyle, { it.name }, Modifier.testTag("appearance-cursor-style-options"),
                    optionTag = { "appearance-cursor-style-${it.saved}" }) {
                    s.saveCursorStyle(it)
                    host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion))
                }
            }
            GroupDivider()
            SwitchRow("Force style", s.forceCursorStyle, {
                s.saveForceCursorStyle(it)
                host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion))
            }, subtitle = FORCE_STYLE_LINE, tag = "appearance-force-cursor-style")
            GroupDivider()
            CursorThicknessSetting(host, motion)
            GroupDivider()
            SwitchRow("Rounded corners", s.cursorRounded, { on ->
                s.saveCursorRounded(on)
                host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion))
            }, subtitle = CURSOR_ROUNDED_LINE, tag = "appearance-cursor-rounded")
            GroupDivider()
            SwitchRow("Smooth movement", s.cursorSmooth, { on ->
                s.saveCursorSmooth(on)
                host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion))
            }, subtitle = CURSOR_SMOOTH_LINE, tag = "appearance-cursor-smooth")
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
    "Adjust hard-to-read text colors."

/** What Force style says under itself; the search shares the line. */
internal const val FORCE_STYLE_LINE = "Keep this cursor when a program asks for another."

/** What Rounded corners says under itself; the search shares the line. */
internal const val CURSOR_ROUNDED_LINE = "Round the corners of the cursor's block, bar and underline."

/** What Smooth movement says under itself; the search shares the line. */
internal const val CURSOR_SMOOTH_LINE = "Glide between cells; Reduce Motion turns it off."

/** A cursor shape for a program that asks for none ([Settings.cursorStyle]); [saved] is also its name in the core's `cursor` setting. */
enum class CursorStyle(val saved: String) {
    Block("block"), Bar("bar"), Underline("underline");

    companion object {
        fun parse(saved: String?): CursorStyle = entries.firstOrNull { it.saved == saved } ?: Block
    }
}

/**
 * Which themes draw bold text in their bright colors ([Settings.boldBright], #908); [saved] is also its value in the
 * core's `boldBright` setting. Off until the person chooses, as every version before it drew bold by weight alone.
 */
enum class BoldBright(val saved: String, val label: String) {
    Off("off", "Off"), Always("always", "Always"), Light("light", "In light themes"), Dark("dark", "In dark themes");

    companion object {
        fun parse(saved: String?): BoldBright = entries.firstOrNull { it.saved == saved } ?: Off
    }
}

/** The core setting that carries which themes draw bold text in their bright colors. */
internal const val BOLD_BRIGHT_SETTING = "boldBright"

internal const val BOLD_BRIGHT = "Bold text uses bright colors"

/** The core setting that carries the cursor's shape and Force style. */
internal const val CURSOR_SETTING = "cursor"

/**
 * Whether a cursor glides between cells (#906): the person's Smooth movement switch, and only while the system's
 * animations move at all — Reduce Motion turns a glide off, as it turns a tab's bounce off.
 */
internal fun cursorSmooth(toggle: Boolean, animatorScale: Float): Boolean = toggle && animates(animatorScale)

/**
 * The value of [CURSOR_SETTING]: the chosen shape and whether a program's own shape gives way to it, and the cursor's
 * thickness, corners and movement (#906). The thickness is left out while it is Default — the slider's first stop, and
 * every older version's shape — so the core's thin bar stays as it was.
 */
internal fun cursorSetting(s: Settings, animatorScale: Float): JsonObject = buildJsonObject {
    put("style", s.cursorStyle.saved)
    put("force", s.forceCursorStyle)
    if (s.cursorThickness > 0f) put("thickness", s.cursorThickness)
    put("rounded", s.cursorRounded)
    put("smooth", cursorSmooth(s.cursorSmooth, animatorScale))
}

/** What the Thickness row says: the fraction of the cell, or Default while the slider sits on its first stop. */
internal fun cursorThicknessValue(thickness: Float): String =
    if (thickness > 0f) "${(thickness * 100).roundToInt()}%" else "Default"

/** Keep the whole track below the words if they would leave less than seven knob widths (#919).
 * The slider alone says the name and value, even when the words move above it (#200).
 */
@Composable
private fun TerminalSlider(tag: String, label: String, value: String, stops: String, slider: @Composable (Modifier) -> Unit) {
    val space = VeloTheme.space
    val minimum = VeloTheme.sizes.sliderKnob * 7
    // Measure the stops as separate lines once per text style and scale. Crossing from 9 to 10 must
    // neither shorten the track nor move it to the next line under the finger (#919).
    val valueStyle = VeloTheme.type.value
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val valueWidth = remember(measurer, valueStyle, stops) { measurer.measure(stops, valueStyle).size.width }
    Layout(
        modifier = Modifier.groupBleed().shownSetting(tag).testTag("$tag-row").fillMaxWidth().groupInset().padding(end = space.s4),
        content = {
            Text(label, Modifier.testTag("$tag-label").saidElsewhere(label), style = VeloTheme.type.body, color = VeloTheme.surface.text)
            Text(value, Modifier.testTag("$tag-value").saidElsewhere(value), style = valueStyle,
                textAlign = TextAlign.End, color = VeloTheme.surface.secondary)
            slider(Modifier.testTag("$tag-slider").semantics {
                contentDescription = label
                stateDescription = value
            })
        },
    ) { children, constraints ->
        val width = constraints.maxWidth
        val gap = space.s12.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val end = children[1].measure(loose.copy(minWidth = valueWidth.coerceAtMost(width)))
        val name = children[0].measure(loose.copy(maxWidth = (width - end.width - gap).coerceAtLeast(0)))
        val remaining = width - name.width - end.width - gap * 2
        val beside = remaining >= minimum.roundToPx()
        val trackWidth = if (beside) remaining else width
        val track = children[2].measure(loose.copy(minWidth = trackWidth, maxWidth = trackWidth))
        val words = maxOf(name.height, end.height)
        val height = if (beside) maxOf(words, track.height) else words + track.height
        layout(width, height) {
            val line = if (beside) height else words
            name.placeRelative(0, (line - name.height) / 2)
            end.placeRelative(width - end.width, (line - end.height) / 2)
            if (beside) track.placeRelative(name.width + gap, (height - track.height) / 2)
            else track.placeRelative(0, words)
        }
    }
}

private val FontSizes = 8..24
private val FontSizeStops = FontSizes.joinToString("\n") { fontSizeValue(it.toFloat()) }

@Composable
private fun FontSizeSetting(host: SettingsHost) {
    val s = host.settings
    val space = VeloTheme.space
    TerminalSlider("appearance-font-size", FontSizeName, fontSizeValue(s.fontSize), FontSizeStops) { modifier ->
        VeloSlider(
            s.fontSize, { s.saveFontSize(it.roundToInt().toFloat()) },
            modifier,
            valueRange = FontSizes.first.toFloat()..FontSizes.last.toFloat(), steps = FontSizes.last - FontSizes.first - 1,
            onValueChangeFinished = { host.pushSetting("fontSize", s.fontSize) },
        )
    }
    Box(Modifier.padding(end = space.s4)) { FontSizePreview(host) }
}

/** What the font size slider is called, by a screen reader as on the row. */
private const val FontSizeName = "Font size"

/** The font size as a whole number: the text beside the slider and the slider's own state say it alike. */
fun fontSizeValue(size: Float): String = size.roundToInt().toString()

/** What the line height slider is called, by a screen reader as on the row. */
private const val LineHeightName = "Line height"

/**
 * The Line height slider's range (#907): a factor on the font's own line height in tenths, from a little tighter than
 * the font's own to half again as tall, with the default in the middle. The font size sample sizes itself by the top of
 * the range, so the row under it holds still while the slider moves.
 */
internal val LineHeightScaleRange = 0.9f..1.5f
private val LineHeightStops = (9..15).joinToString("\n") { lineHeightValue(it / 10f) }

/** The factor as the row and the slider say it: one decimal and a times sign, "1.0×" at the default. */
internal fun lineHeightValue(scale: Float): String = String.format(Locale.US, "%.1f×", scale)

/**
 * The terminal's line height (Appearance › Terminal, #907): a factor on the font's own line height.
 * A change saves the factor and sends the effective height to every core at once, as the font
 * size row sends its size; a very tall font caps the effective value, so the slider's top can look inert there.
 */
@Composable
private fun LineHeightSetting(host: SettingsHost) {
    val s = host.settings
    TerminalSlider("appearance-line-height", LineHeightName, lineHeightValue(s.lineHeightScale), LineHeightStops) { modifier ->
        VeloSlider(
            s.lineHeightScale, { s.saveLineHeightScale(it) },
            modifier,
            valueRange = LineHeightScaleRange, steps = 5,
            onValueChangeFinished = {
                // The same value the connect push sends: the font's own line height scaled by the saved factor.
                host.pushSetting("fontLineHeight", effectiveLineHeight(host.rasterizer.lineHeight, s.lineHeightScale))
            },
        )
    }
}

/**
 * The cursor's thickness (Appearance › Terminal, #906): its value beside its name, and a slider under them from a tenth
 * of the cell to all of it. The slider's first stop is Default — the thin bar the cursor had before, which sends no
 * thickness at all — so a person who does not like a moved slider can put it back; any other stop saves a fraction and
 * hands it to every core.
 */
@Composable
private fun CursorThicknessSetting(host: SettingsHost, motion: Float) {
    val s = host.settings
    val space = VeloTheme.space
    val value = cursorThicknessValue(s.cursorThickness)
    Row(
        Modifier.groupBleed().shownSetting("appearance-cursor-thickness").testTag("appearance-cursor-thickness-row")
            .fillMaxWidth().groupInset().padding(end = space.s4, top = VeloTheme.space.s14),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(CursorThicknessName, Modifier.testTag("appearance-cursor-thickness-label").saidElsewhere(CursorThicknessName), style = VeloTheme.type.body, color = VeloTheme.surface.text)
        Text(value, Modifier.testTag("appearance-cursor-thickness-value").saidElsewhere(value), style = VeloTheme.type.value, color = VeloTheme.surface.secondary)
    }
    Column(Modifier.fillMaxWidth().padding(end = space.s4, bottom = space.s16)) {
        VeloSlider(
            // Default is the slider's first stop, which is also where a tenth of the cell draws a bar the width the
            // cursor had: a stop before it would have no place to put the knob.
            if (s.cursorThickness > 0f) s.cursorThickness else 0.1f,
            { s.saveCursorThickness(if (it <= 0.1f) 0f else it) },
            Modifier.fillMaxWidth().testTag("appearance-cursor-thickness-slider").semantics {
                contentDescription = CursorThicknessName
                stateDescription = value
            },
            valueRange = 0.1f..1f, steps = 8,
            onValueChangeFinished = { host.pushSetting(CURSOR_SETTING, cursorSetting(s, motion)) },
        )
    }
}

/** What the cursor's thickness slider is called, by a screen reader as on the row. */
private const val CursorThicknessName = "Thickness"
