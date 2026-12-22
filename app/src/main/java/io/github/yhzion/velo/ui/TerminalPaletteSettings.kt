package io.github.yhzion.velo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.ContrastIssue
import io.github.yhzion.velo.ContrastLevel
import io.github.yhzion.velo.LocalAppAppearance
import io.github.yhzion.velo.PaletteSlot
import io.github.yhzion.velo.Settings
import io.github.yhzion.velo.TERMINAL_PALETTE_SETTING
import io.github.yhzion.velo.TEXT_MIN_CONTRAST
import io.github.yhzion.velo.TerminalPalette
import io.github.yhzion.velo.TerminalRole
import io.github.yhzion.velo.terminalContrast
import io.github.yhzion.velo.WARN_MIN_CONTRAST
import io.github.yhzion.velo.terminalPresets
import io.github.yhzion.velo.ui.theme.paragraph
import io.github.yhzion.velo.ui.theme.ButtonKind
import io.github.yhzion.velo.ui.theme.Capsule
import io.github.yhzion.velo.ui.theme.MinTouch
import io.github.yhzion.velo.ui.theme.OverlaySurface
import io.github.yhzion.velo.ui.theme.VeloButton
import io.github.yhzion.velo.ui.theme.VeloSegmented
import io.github.yhzion.velo.ui.theme.VeloSurface
import io.github.yhzion.velo.ui.theme.VeloTextField
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.choiceFocus
import io.github.yhzion.velo.ui.theme.glassControl
import io.github.yhzion.velo.ui.theme.monoAt
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.saidBy
import io.github.yhzion.velo.ui.theme.saidElsewhere
import io.github.yhzion.velo.ui.theme.textAt
import io.github.yhzion.velo.ui.theme.OverlayHost
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/** Preview and adjust drafts survive activity recreation; leaving the page keeps them as a draft too. */
private val PaletteSaver = listSaver<TerminalPalette, String>(
    save = { listOf(it.name, it.colors.joinToString(","), it.id.orEmpty()) },
    restore = {
        TerminalPalette(it[0], colorsFromText(it[1]), it.getOrNull(2)?.ifEmpty { null })
    },
)

private fun colorsFromText(text: String): List<Int> =
    if (text.isEmpty()) emptyList() else text.split(',').map(String::toInt)

private enum class PaletteMode { Browse, Adjust }

/** A copy being adjusted; panels stay on the earlier applied snapshot until "Use this look". */
private data class AdjustDraft(
    val from: TerminalPalette,
    val savedName: String?,
    val original: List<Int>,
    val colors: List<Int>,
)

private val AdjustSaver = listSaver<AdjustDraft, String>(
    save = {
        listOf(
            it.from.name, it.from.colors.joinToString(","), it.from.id.orEmpty(),
            it.savedName.orEmpty(), it.original.joinToString(","), it.colors.joinToString(","),
        )
    },
    restore = {
        AdjustDraft(
            TerminalPalette(it[0], colorsFromText(it[1]), it.getOrNull(2)?.ifEmpty { null }),
            it.getOrNull(3)?.ifEmpty { null },
            colorsFromText(it[4]), colorsFromText(it[5]),
        )
    },
)

private enum class PaletteSheetKind { Save, Rename, Menu }

private sealed interface SnackAction {
    data class Apply(val slot: PaletteSlot) : SnackAction
    data class Delete(val palette: TerminalPalette, val index: Int) : SnackAction
}

private data class PaletteSnack(val message: String, val action: SnackAction? = null)

private data class RoleNote(
    val kind: NoteKind, val text: String, val fix: Int? = null, val fixLabel: String? = null,
)

private enum class NoteKind { Ok, Warn, Error, Info }

/** Built-ins keep their identity by id across releases (names and colors may change); saved looks by name, ignoring case. */
private fun sameLook(first: TerminalPalette, second: TerminalPalette) =
    first.id == second.id && (first.id != null || first.name.equals(second.name, true))

@Composable
internal fun TerminalPaletteSettings(
    host: SettingsHost, modifier: Modifier = Modifier, top: @Composable () -> Unit = {},
) {
    val settings = host.settings
    val palettes = settings.terminalPalettes
    // The page shows one appearance slot: the one the app resolves to now, until the person picks the other (#1116).
    val appearance = LocalAppAppearance.current
    var slotName by rememberSaveable { mutableStateOf(PaletteSlot.forAppearance(appearance).name) }
    val slot = PaletteSlot.valueOf(slotName)
    // Only the slot of the app's current appearance is what the panes draw with.
    val reachesPanes = slot == PaletteSlot.forAppearance(appearance)
    val active = palettes.activeFor(slot)
    var preview by rememberSaveable(stateSaver = PaletteSaver) { mutableStateOf(active) }
    var modeName by rememberSaveable { mutableStateOf(PaletteMode.Browse.name) }
    val mode = PaletteMode.valueOf(modeName)
    var draft by rememberSaveable(stateSaver = AdjustSaver) {
        mutableStateOf(AdjustDraft(active, null, active.colors, active.colors))
    }
    var roleName by rememberSaveable { mutableStateOf(TerminalRole.Foreground.name) }
    val role = TerminalRole.valueOf(roleName)
    var hexText by rememberSaveable { mutableStateOf("") }
    var hexError by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var sheetKindText by rememberSaveable { mutableStateOf<String?>(null) }
    val sheet = sheetKindText?.let(PaletteSheetKind::valueOf)
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    var nameText by rememberSaveable { mutableStateOf("") }
    var tapHint by rememberSaveable { mutableStateOf(false) }
    var snackMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var snackKind by rememberSaveable { mutableStateOf("none") }
    var snackName by rememberSaveable { mutableStateOf("") }
    var snackColors by rememberSaveable { mutableStateOf("") }
    var snackIndex by rememberSaveable { mutableIntStateOf(0) }
    var snackSlot by rememberSaveable { mutableStateOf(PaletteSlot.Dark.name) }
    /**
     * The snackbar shown now with its margins, which the wide stage keeps clear of: zero while none shows, so each one
     * shown is measured anew. Saved with the page, so a restored stage, whose scroll place already makes room for the
     * snackbar, is not scrolled up a second time.
     */
    var snackHeight by rememberSaveable(snackMessage != null) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val browseScroll = rememberScrollState()
    // What the stage shows and "Use this look" applies: the look as saved now, also when [preview] holds the applied
    // snapshot of a look saved again since (reopening, Show in use, Undo, a restored delete) or of a retuned built-in.
    val shown = currentVersion(preview, palettes)
    val snack: PaletteSnack? = snackMessage?.let { message ->
        val action = when (snackKind) {
            "apply" -> SnackAction.Apply(PaletteSlot.valueOf(snackSlot))
            "delete" -> SnackAction.Delete(
                TerminalPalette(snackName, colorsFromText(snackColors)), snackIndex,
            )
            else -> null
        }
        PaletteSnack(message, action)
    }
    fun setSnack(value: PaletteSnack?) {
        snackMessage = value?.message
        when (val action = value?.action) {
            null -> { snackKind = "none"; snackName = ""; snackColors = ""; snackIndex = 0 }
            is SnackAction.Apply -> { snackKind = "apply"; snackSlot = action.slot.name; snackName = ""; snackColors = ""; snackIndex = 0 }
            is SnackAction.Delete -> {
                snackKind = "delete"; snackName = action.palette.name
                snackColors = action.palette.colors.joinToString(","); snackIndex = action.index
            }
        }
    }

    fun savedNameOf(look: TerminalPalette): String? =
        if (look.id == null && palettes.custom.any { it.name.equals(look.name, true) && it.colors == look.colors }) {
            look.name
        } else null

    fun startAdjust(look: TerminalPalette, target: TerminalRole) {
        if (isServerLook(look) || look.colors.size != TerminalRole.entries.size) return
        val colors = look.colors.toList()
        draft = AdjustDraft(look, savedNameOf(look), colors, colors)
        modeName = PaletteMode.Adjust.name
        roleName = target.name
        hexText = hexOf(colors[target.ordinal])
        hexError = false
        failed = false
        tapHint = false
        setSnack(null)
    }

    fun chooseLook(look: TerminalPalette) {
        preview = look
        tapHint = false
        failed = false
        val current = snack
        if (current != null && current.action == null) setSnack(null)
    }

    fun applyPreview() {
        val p = settings.terminalPalettes
        val look = currentVersion(preview, p)
        if (look == p.activeFor(slot)) return
        if (settings.applyTerminalPalette(slot, look)) {
            val applied = settings.terminalPalettes.activeFor(slot)
            preview = applied
            failed = false
            tapHint = false
            // The other slot's look reaches the panes when the app next resolves to that appearance (#1116).
            if (reachesPanes) host.pushSetting(TERMINAL_PALETTE_SETTING, applied.wire())
            val message = when {
                isServerLook(applied) && reachesPanes -> "Panes are back to their server’s colors"
                isServerLook(applied) -> "${slot.name} is set to its server’s colors"
                reachesPanes -> "${applied.name} is now on every pane"
                else -> "${applied.name} is set for ${slot.name}"
            }
            setSnack(PaletteSnack(message, SnackAction.Apply(slot)))
        } else {
            failed = true
            setSnack(null)
        }
    }

    /** Undoes the apply on [target], which the snackbar's Undo names: it may be the other slot than the one shown (#1116). */
    fun undoApply(target: PaletteSlot) {
        if (!settings.undoTerminalPalette(target)) {
            failed = true
            setSnack(null)
            return
        }
        val p = settings.terminalPalettes
        val restored = p.activeFor(target)
        if (target == slot) preview = restored
        failed = false
        if (target == PaletteSlot.forAppearance(appearance)) host.pushSetting(TERMINAL_PALETTE_SETTING, restored.wire())
        val message = if (earlierVersionInUse(target, restored, p)) "Back to the earlier version of ${restored.name}" else "Back to ${restored.name}"
        setSnack(PaletteSnack(message))
    }

    /** Shows [target]'s look and list (#1116). A plain notice goes, as it was about the slot left; an Undo keeps the slot of its own apply. */
    fun pickSlot(target: PaletteSlot) {
        slotName = target.name
        preview = settings.terminalPalettes.activeFor(target)
        tapHint = false
        failed = false
        val current = snack
        if (current != null && current.action == null) setSnack(null)
    }

    fun cancelAdjust() {
        modeName = PaletteMode.Browse.name
        hexError = false
        failed = false
    }

    fun selectRole(target: TerminalRole) {
        val d = draft
        roleName = target.name
        hexText = hexOf(d.colors.getOrElse(target.ordinal) { 0 })
        hexError = false
    }

    /** A value that is a color changes the draft at once; anything else waits for [commitHex] to show its error. */
    fun onHexChange(value: String) {
        val d = draft
        hexText = value
        val parsed = parseHex(value) ?: return
        draft = d.copy(colors = d.colors.toMutableList().also { it[role.ordinal] = parsed })
        hexError = false
    }

    /** Done or leaving the field commits it: a value that is not a color shows its error then, not while typing. */
    fun commitHex() {
        if (parseHex(hexText) == null) hexError = true
    }

    fun applySuggestion(color: Int) {
        val d = draft
        val colors = d.colors.toMutableList().also { it[role.ordinal] = color }
        draft = d.copy(colors = colors)
        hexText = hexOf(color)
        hexError = false
    }

    fun openSaveSheet() {
        commitHex()
        if (hexError) return
        val d = draft
        nameText = d.savedName ?: freeLookName(d.from.name, lookNames(settings.terminalPalettes))
        sheetKindText = PaletteSheetKind.Save.name
    }

    fun submitSave() {
        val d = draft
        val editing = d.savedName?.let { name -> settings.terminalPalettes.custom.firstOrNull { it.name == name } }
        val name = nameText
        if (settings.terminalPalettes.nameError(name, editing) != null) return
        if (settings.saveTerminalPalette(TerminalPalette(name, d.colors), editing)) {
            val p = settings.terminalPalettes
            val slotActive = p.activeFor(slot)
            val keepEarlier = slotActive.name.equals(name, true) && earlierVersionInUse(slot, slotActive, p)
            val saved = TerminalPalette(name, d.colors.toList())
            // A look saved into the other family joins that family's list, so the page follows it there (#1116).
            if (!slot.accepts(saved)) pickSlot(PaletteSlot.of(saved))
            preview = saved
            modeName = PaletteMode.Browse.name
            sheetKindText = null
            failed = false
            val message = "Saved “$name”. Panes keep ${if (keepEarlier) "the earlier version" else "their colors"} until you choose Use this look"
            setSnack(PaletteSnack(message))
        } else {
            sheetKindText = null
            failed = true
        }
    }

    fun openMenu(palette: TerminalPalette) {
        menuFor = palette.name
        sheetKindText = PaletteSheetKind.Menu.name
    }

    fun openRenameSheet() {
        val name = menuFor ?: return
        nameText = name
        sheetKindText = PaletteSheetKind.Rename.name
    }

    fun submitRename() {
        val oldName = menuFor ?: return
        val old = settings.terminalPalettes.custom.firstOrNull { it.name == oldName } ?: run {
            sheetKindText = null; menuFor = null; return
        }
        if (settings.terminalPalettes.nameError(nameText, old) != null) return
        val newName = nameText
        if (settings.renameTerminalPalette(old, newName)) {
            if (preview.name.equals(oldName, true)) preview = preview.copy(name = newName)
            sheetKindText = null
            menuFor = null
            failed = false
            setSnack(PaletteSnack("Renamed to “$newName”"))
        } else {
            sheetKindText = null
            menuFor = null
            failed = true
        }
    }

    fun deleteLook(palette: TerminalPalette) {
        val index = settings.terminalPalettes.custom.indexOfFirst { it.name == palette.name }
        if (index < 0) { sheetKindText = null; menuFor = null; return }
        if (settings.deleteTerminalPalette(palette)) {
            val p = settings.terminalPalettes
            if (sameLook(palette, preview)) preview = p.activeFor(slot)
            sheetKindText = null
            menuFor = null
            failed = false
            setSnack(PaletteSnack("Deleted “${palette.name}”", SnackAction.Delete(palette.copy(id = null), index)))
        } else {
            sheetKindText = null
            menuFor = null
            failed = true
        }
    }

    fun undoDelete(palette: TerminalPalette, index: Int) {
        if (settings.restoreTerminalPalette(palette, index)) {
            failed = false
            setSnack(PaletteSnack("Restored “${palette.name}”"))
        } else {
            failed = true
            setSnack(null)
        }
    }

    // Kept by the session while another page is open, as the draft itself is (#1313).
    val session = LocalSettingsSession.current
    val unsaved = mode == PaletteMode.Adjust && draft.colors != draft.original
    SideEffect { session?.unsavedColors = unsaved }

    PageTopEffect { browseScroll.scrollTo(0) }

    Column(modifier.fillMaxSize()) {
        top()
        if (failed) {
            Text(
                "Couldn’t save the palette. Try again.",
                Modifier.fillMaxWidth().testTag("palette-failed")
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(top = VeloTheme.space.s6, bottom = VeloTheme.space.s4),
                style = VeloTheme.type.body, color = VeloTheme.surface.dangerText,
            )
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 700.dp
            Box(Modifier.fillMaxSize()) {
                if (mode == PaletteMode.Adjust) {
                    val currentDraft = draft
                    val currentIssues = TerminalPalette("", currentDraft.colors).issues()
                    AdjustView(
                        draft = currentDraft, role = role, hexText = hexText, hexError = hexError,
                        issues = currentIssues, wide = wide,
                        onSelectRole = { selectRole(it) }, onHexChange = { onHexChange(it) }, onHexCommit = { commitHex() },
                        onSuggestion = { applySuggestion(it) }, onCancel = { cancelAdjust() },
                        onSave = { openSaveSheet() }, onSampleRole = { selectRole(it) },
                    )
                } else {
                    BrowseView(
                        palettes = palettes, slot = slot, preview = shown, tapHint = tapHint, wide = wide,
                        scroll = browseScroll,
                        bottomClear = with(LocalDensity.current) { snackHeight.toDp() },
                        onChoose = { chooseLook(it) }, onShowInUse = { preview = active; failed = false },
                        onAdjustTop = { startAdjust(shown, TerminalRole.Foreground) },
                        onAdjustPart = { startAdjust(shown, it) },
                        onServerPart = { tapHint = true },
                        onUse = { applyPreview() },
                        onBack = { undoApply(slot) },
                        onMore = { openMenu(it) }, onPick = { pickSlot(it) },
                    )
                }
                snack?.let { current ->
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { snackHeight = it.height }
                            .padding(horizontal = VeloTheme.space.s16, vertical = VeloTheme.space.s16),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        PaletteSnackbar(
                            current, onUndo = {
                                when (val action = current.action) {
                                    is SnackAction.Apply -> undoApply(action.slot)
                                    is SnackAction.Delete -> undoDelete(action.palette, action.index)
                                    null -> setSnack(null)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    val nameError = when (sheet) {
        PaletteSheetKind.Save -> {
            val d = draft
            val editing = d.savedName?.let { name -> palettes.custom.firstOrNull { it.name == name } }
            palettes.nameError(nameText, editing)
        }
        PaletteSheetKind.Rename -> {
            val old = menuFor?.let { name -> palettes.custom.firstOrNull { it.name == name } }
            if (old == null) "Choose a different look." else palettes.nameError(nameText, old)
        }
        else -> null
    }

    when (sheet) {
        PaletteSheetKind.Save -> {
            val d = draft
            PaletteSheet(
                tag = "palette-sheet-save", onDismiss = { sheetKindText = null },
                actions = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8)) {
                        VeloButton("Cancel", { sheetKindText = null }, Modifier.weight(1f), tag = "palette-sheet-cancel")
                        VeloButton("Save", { submitSave() }, Modifier.weight(1f), kind = ButtonKind.Primary,
                            enabled = nameError == null, tag = "palette-sheet-confirm")
                    }
                },
            ) {
                Text("Save look", Modifier.semantics { heading() }.testTag("palette-sheet-title"),
                    style = VeloTheme.type.overlayTitle, color = VeloTheme.surface.text)
                MiniSample(d.colors, saved = false, server = false, height = VeloTheme.medium(64.dp), modifier = Modifier.testTag("palette-sheet-mini"))
                VeloTextField(
                    nameText, { nameText = it }, Modifier.fillMaxWidth(), label = "Name", error = nameError,
                    help = "Saved on this phone. Panes keep their colors until you choose Use this look.",
                    tagPrefix = "palette-name",
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
            }
        }
        PaletteSheetKind.Rename -> {
            PaletteSheet(
                tag = "palette-sheet-rename", onDismiss = { sheetKindText = null },
                actions = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8)) {
                        VeloButton("Cancel", { sheetKindText = null }, Modifier.weight(1f), tag = "palette-sheet-cancel")
                        VeloButton("Rename", { submitRename() }, Modifier.weight(1f), kind = ButtonKind.Primary,
                            enabled = nameError == null, tag = "palette-sheet-confirm")
                    }
                },
            ) {
                Text("Rename look", Modifier.semantics { heading() }.testTag("palette-sheet-title"),
                    style = VeloTheme.type.overlayTitle, color = VeloTheme.surface.text)
                VeloTextField(
                    nameText, { nameText = it }, Modifier.fillMaxWidth(), label = "Name", error = nameError,
                    help = "Up to 32 characters, different from your other looks.", tagPrefix = "palette-name",
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
            }
        }
        PaletteSheetKind.Menu -> {
            val look = menuFor?.let { name -> palettes.custom.firstOrNull { it.name == name } }
            if (look != null) {
                PaletteSheet(
                    tag = "palette-sheet-menu", onDismiss = { sheetKindText = null; menuFor = null },
                    actions = {
                        VeloButton("Cancel", { sheetKindText = null; menuFor = null }, Modifier.fillMaxWidth(), tag = "palette-menu-cancel")
                    },
                ) {
                    Text(look.name, Modifier.semantics { heading() }.testTag("palette-sheet-title"), style = VeloTheme.type.overlayTitle, color = VeloTheme.surface.text)
                    MiniSample(look.colors, saved = true, server = false, height = VeloTheme.medium(64.dp))
                    Column {
                        PaletteMenuItem("Rename", Icons.Default.Edit, false, { openRenameSheet() }, tag = "palette-menu-rename")
                        Box(Modifier.fillMaxWidth().height(1.dp).background(VeloTheme.surface.divider))
                        PaletteMenuItem("Delete", Icons.Default.Delete, true, { deleteLook(look) }, tag = "palette-menu-delete")
                    }
                }
            }
        }
        null -> {}
    }
}

@Composable
private fun PaletteSheet(
    tag: String, onDismiss: () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    OverlayHost(onDismissRequest = onDismiss) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val landscape = maxWidth > maxHeight
            val shape = if (landscape) rounded(VeloTheme.radii.overlay) else RoundedCornerShape(topStart = VeloTheme.radii.overlay, topEnd = VeloTheme.radii.overlay)
            val maxWidth = if (landscape) VeloTheme.medium(386.dp) else VeloTheme.medium(520.dp)
            val maxHeight = (maxHeight - if (landscape) VeloTheme.space.s16 else 0.dp).coerceAtLeast(0.dp)
            Box(Modifier.fillMaxSize(), contentAlignment = if (landscape) Alignment.Center else Alignment.BottomCenter) {
                OverlaySurface(
                    modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth()
                        .then(if (landscape) Modifier.padding(VeloTheme.space.s8) else Modifier)
                        .heightIn(max = maxHeight).testTag(tag),
                    shape = shape,
                ) {
                    Column(
                        Modifier.padding(
                            start = VeloTheme.space.s16, end = VeloTheme.space.s16,
                            top = VeloTheme.space.s20, bottom = VeloTheme.space.s18,
                        ),
                        verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
                    ) {
                        Column(
                            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s12), content = content,
                        )
                        actions()
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteMenuItem(
    label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, danger: Boolean, onClick: () -> Unit, tag: String,
) {
    val c = VeloTheme.surface
    val tint = if (danger) c.dangerText else c.text
    Row(
        Modifier.fillMaxWidth().heightIn(min = MinTouch).testTag(tag).clip(rounded(VeloTheme.radii.group))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = VeloTheme.space.s14),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        Icon(icon, null, Modifier.size(VeloTheme.space.s20), tint = tint)
        Text(label, style = VeloTheme.type.body, color = tint)
    }
}

@Composable
private fun PaletteSnackbar(snack: PaletteSnack, onUndo: () -> Unit) {
    val c = VeloTheme.colors.overlay
    VeloSurface(c) {
        Row(
            Modifier.fillMaxWidth().widthIn(max = VeloTheme.medium(520.dp)).heightIn(min = maxOf(MinTouch, VeloTheme.medium(52.dp))).testTag("palette-snackbar")
                .semantics { liveRegion = LiveRegionMode.Polite }
                .clip(rounded(VeloTheme.radii.card)).background(c.surface).border(1.dp, c.divider, rounded(VeloTheme.radii.card))
                .padding(start = VeloTheme.space.s16, end = VeloTheme.space.s4, top = VeloTheme.space.s2, bottom = VeloTheme.space.s2),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s6),
        ) {
            Text(snack.message, Modifier.weight(1f).testTag("palette-snackbar-message").padding(vertical = VeloTheme.space.s8),
                style = VeloTheme.type.value, color = c.text)
            if (snack.action != null) {
                Box(
                    Modifier.testTag("palette-undo").heightIn(min = MinTouch).widthIn(min = MinTouch).clip(Capsule)
                        .clickable(role = Role.Button, onClick = onUndo).padding(horizontal = VeloTheme.space.s12),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Undo", style = VeloTheme.type.value, fontWeight = FontWeight.Medium, color = c.accent)
                }
            }
        }
    }
}

/**
 * [bottomClear]: the height of the snackbar shown now with its margins, zero while none shows. The wide stage ends
 * above it, with the look's name and Adjust colors and Use this look always in view whole.
 */
@Composable
private fun BrowseView(
    palettes: io.github.yhzion.velo.TerminalPalettes, slot: PaletteSlot, preview: TerminalPalette, tapHint: Boolean,
    wide: Boolean, scroll: androidx.compose.foundation.ScrollState, bottomClear: Dp, onChoose: (TerminalPalette) -> Unit,
    onShowInUse: () -> Unit, onAdjustTop: () -> Unit, onAdjustPart: (TerminalRole) -> Unit,
    onServerPart: () -> Unit, onUse: () -> Unit, onBack: () -> Unit, onMore: (TerminalPalette) -> Unit,
    onPick: (PaletteSlot) -> Unit,
) {
    val active = palettes.activeFor(slot)
    val previous = palettes.slot(slot).previous
    val old = earlierVersionInUse(slot, active, palettes)
    // The status says whether the panes draw with this slot's look now: only the slot of the app's current appearance does (#1116).
    val onPanes = slot == PaletteSlot.forAppearance(LocalAppAppearance.current)
    val where = if (onPanes) "" else " when the app is ${slot.name}"
    val isActive = sameLook(preview, active)
    val same = isActive && !old
    val server = isServerLook(preview)
    val status = when {
        same && server -> "In use$where. Each pane shows its server’s own colors"
        same -> "In use on every pane$where"
        isActive && old -> "In use$where: earlier version. Panes keep it until you choose Use this look"
        else -> "Trying on. ${if (onPanes) "Panes" else slot.name} still use${if (onPanes) "" else "s"} ${active.name}${if (old) " (earlier version)" else ""}"
    }
    // The stage is the look's name ([heading]), its sample with the way back and the hint ([body]) and its [actions].
    val heading: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = VeloTheme.medium(40.dp)), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(preview.name, Modifier.testTag("palette-current-name"),
                    style = VeloTheme.type.bodyStrong, color = VeloTheme.surface.text)
                Text(status, Modifier.testTag("palette-status").semantics { liveRegion = LiveRegionMode.Polite },
                    style = VeloTheme.type.caption, color = VeloTheme.surface.secondary)
            }
            if (!isActive) {
                PaletteLink("Show in use", onShowInUse, Modifier.testTag("palette-show-in-use"))
            }
        }
    }
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(VeloTheme.space.s8))
            PaletteSample(
                colors = sampleColors(preview), lookName = preview.name, locked = server, adjusting = false,
                selected = null, issues = emptyMap(), changed = emptySet(),
                onRole = { if (server) onServerPart() else onAdjustPart(it) },
                exampleTag = server,
            )
            Spacer(Modifier.height(VeloTheme.space.s8))
            // The lasting way back: the snackbar's Undo goes with the page, this stays while a previous look is
            // stored, after closing Settings and after a restart, and undoes exactly as Undo does.
            previous?.let { previous ->
                // Panes using a newer version of the same look go back to its earlier version, as Undo says.
                val back = if (sameLook(previous, active)) "Back to the earlier version of ${previous.name}" else "Back to ${previous.name}"
                PaletteLink(back, onBack, Modifier.testTag("palette-back"), contentDescription = "$back, the look ${if (onPanes) "panes" else slot.name} used before")
            }
            if (server) {
                if (tapHint) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = VeloTheme.space.s24).testTag("palette-hint")
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Try on a look to change colors"
                                liveRegion = LiveRegionMode.Polite
                            },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8),
                    ) {
                        Icon(Icons.Outlined.Info, null, Modifier.size(VeloTheme.space.s18), tint = VeloTheme.surface.accent)
                        Text("Try on a look to change colors", Modifier.saidBy("Try on a look to change colors"),
                            style = VeloTheme.type.caption, color = VeloTheme.surface.accent, fontWeight = FontWeight.Medium)
                    }
                } else {
                    Text("Server colors can’t be adjusted. Try on a look to change colors.",
                        Modifier.fillMaxWidth().testTag("palette-hint"), style = VeloTheme.type.caption,
                        color = VeloTheme.surface.secondary)
                }
            } else {
                Text("Tap a look to try it on. Tap any color in the sample to change it.",
                    Modifier.fillMaxWidth().testTag("palette-hint"), style = VeloTheme.type.caption,
                    color = VeloTheme.surface.secondary)
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(VeloTheme.space.s8))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8)) {
                VeloButton("Adjust colors", onAdjustTop, Modifier.weight(1f), enabled = !server, tag = "palette-adjust")
                val label = when {
                    same -> "In use"
                    server -> "Use server colors"
                    else -> "Use this look"
                }
                VeloButton(
                    label, onUse, Modifier.weight(1f), kind = ButtonKind.Primary, enabled = !same,
                    icon = if (same) rememberVectorPainter(Icons.Default.Check) else null, tag = "palette-apply",
                )
            }
        }
    }
    if (wide) {
        val stageScroll = rememberScrollState()
        // When a snackbar appears the stage ends above it; what was at the bottom edge of its scrolling part is
        // scrolled up with it so it stays in view. The clearance only ever takes the height measured for the snackbar
        // shown now, so the scroll follows that one.
        val clearPx = with(LocalDensity.current) { bottomClear.roundToPx() }
        var keptClear by remember { mutableIntStateOf(clearPx) }
        LaunchedEffect(clearPx) {
            val grown = clearPx - keptClear
            keptClear = clearPx
            if (grown > 0) {
                withFrameNanos { }
                stageScroll.scrollBy(grown.toFloat())
            }
        }
        Row(Modifier.fillMaxSize()) {
            // The name and the actions stay in view at any height, also above a snackbar: only the sample, the way
            // back and the hint scroll between them, so a short landscape window never hides Use this look.
            Column(
                Modifier.width(VeloTheme.medium(420.dp)).fillMaxHeight().padding(bottom = bottomClear).testTag("palette-stage")
                    .padding(top = VeloTheme.space.s10, bottom = VeloTheme.space.s12, end = VeloTheme.space.s12),
            ) {
                heading()
                Column(
                    Modifier.weight(1f, fill = false).fillMaxWidth().testTag("palette-stage-scroller").verticalScroll(stageScroll),
                ) { body() }
                actions()
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(VeloTheme.surface.divider))
            // The slot choice heads the look list it filters (#1116).
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = VeloTheme.space.s12, top = VeloTheme.space.s10)) {
                SlotControl(slot, palettes, onPick)
                LookScroller(
                    palettes, slot, preview, scroll, Modifier.weight(1f).fillMaxWidth(),
                    onChoose, onMore,
                )
            }
        }
    } else {
        // A window too short for the stage and one row of looks lets the stage scroll instead of starving the list.
        val stageScroll = rememberScrollState()
        PinnedColumn(
            middleMin = VeloTheme.medium(180.dp), modifier = Modifier.fillMaxSize(),
            top = {
                Column(
                    Modifier.fillMaxWidth().testTag("palette-stage-scroller").verticalScroll(stageScroll)
                        .padding(top = VeloTheme.space.s8, bottom = VeloTheme.space.s10),
                ) { SlotControl(slot, palettes, onPick); heading(); body(); actions() }
            },
            middle = {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(VeloTheme.surface.divider))
                    LookScroller(palettes, slot, preview, scroll, Modifier.weight(1f).fillMaxWidth(), onChoose, onMore)
                }
            },
        )
    }
}


/**
 * [top] at its natural height over [middle], which takes the rest, over [bottom] at its natural height. When the top
 * would leave the middle less than [middleMin], it is capped (never below half of what is left) and has to scroll
 * itself, so a short window never squeezes the middle or the bottom to nothing. [middleNeed] overrides that half: the
 * top yields until the middle has it.
 */
@Composable
private fun PinnedColumn(
    middleMin: Dp, modifier: Modifier, top: @Composable () -> Unit, middle: @Composable () -> Unit,
    bottom: @Composable () -> Unit = {}, middleNeed: Dp = 0.dp,
) {
    Layout(content = { Box { top() }; Box { middle() }; Box { bottom() } }, modifier = modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val bottomPlaced = measurables[2].measure(Constraints(minWidth = width, maxWidth = width, maxHeight = height))
        val spare = (height - bottomPlaced.height).coerceAtLeast(0)
        val topMax = minOf(maxOf(spare - middleMin.roundToPx(), spare / 2), spare - middleNeed.roundToPx()).coerceAtLeast(0)
        val topPlaced = measurables[0].measure(Constraints(minWidth = width, maxWidth = width, maxHeight = topMax))
        val middleHeight = spare - topPlaced.height
        val middlePlaced = measurables[1].measure(Constraints.fixed(width, middleHeight))
        layout(width, height) {
            topPlaced.placeRelative(0, 0)
            middlePlaced.placeRelative(0, topPlaced.height)
            bottomPlaced.placeRelative(0, topPlaced.height + middleHeight)
        }
    }
}

/**
 * The Light / Dark choice (#1116). Each segment names the slot and, under it, the look that slot uses, so both are
 * seen at once. A pick shows that slot's look and list.
 */
@Composable
private fun SlotControl(slot: PaletteSlot, palettes: io.github.yhzion.velo.TerminalPalettes, onPick: (PaletteSlot) -> Unit) {
    VeloSegmented(PaletteSlot.entries, slot, { it.name }, Modifier.fillMaxWidth().testTag("palette-slots"),
        optionTag = { "palette-slot-${it.name.lowercase()}" }, stretch = true, onPick = onPick)
    // The segments take equal shares of the row, so each look's name sits under its own. The names are for the eye: a
    // screen reader hears a slot's look from the stage's heading once that slot is picked, and a name read here beside
    // it, or beside the other slot's same look, would be said twice (#147).
    Row(Modifier.fillMaxWidth().padding(top = VeloTheme.space.s4, bottom = VeloTheme.space.s10)) {
        for (choice in PaletteSlot.entries) {
            val look = palettes.activeFor(choice)
            Text(look.name, Modifier.weight(1f).testTag("palette-slot-look-${choice.name.lowercase()}").saidElsewhere(look.name),
                style = VeloTheme.type.caption, color = VeloTheme.surface.secondary, textAlign = TextAlign.Center)
        }
    }
}

/**
 * The looks [slot] can take (#1116): Server colors, then the saved looks and the built-ins of the slot's family. While
 * the slot holds Server colors, a note under the list says where those colors come from. A note for every look says
 * that programs which paint their own background keep their colors (#1158).
 */
@Composable
private fun LookScroller(
    palettes: io.github.yhzion.velo.TerminalPalettes, slot: PaletteSlot, preview: TerminalPalette,
    scroll: androidx.compose.foundation.ScrollState, modifier: Modifier,
    onChoose: (TerminalPalette) -> Unit, onMore: (TerminalPalette) -> Unit,
) {
    Column(modifier.testTag("palette-scroller").verticalScroll(scroll).padding(bottom = VeloTheme.medium(100.dp))) {
        val active = palettes.activeFor(slot)
        val previous = palettes.slot(slot).previous
        val old = earlierVersionInUse(slot, active, palettes)
        @Composable fun card(palette: TerminalPalette, saved: Boolean, tag: String, moreTag: String? = null, index: Int? = null) {
            val inUse = sameLook(palette, active)
            val earlier = inUse && old
            val prev = previous != null && !inUse && sameLook(palette, previous)
            val tried = sameLook(palette, preview)
            LookCard(
                palette = palette, saved = saved, index = index, tag = tag, moreTag = moreTag,
                tried = tried, inUse = inUse, earlier = earlier, previous = prev,
                onChoose = { onChoose(palette) }, onMore = if (moreTag != null) ({ onMore(palette) }) else null,
            )
        }
        LookSection("Default", "palette-section-default", 1) {
            card(TerminalPalette.Remote, saved = false, tag = "palette-remote")
        }
        val savedLooks = palettes.custom.filter(slot::accepts)
        if (savedLooks.isNotEmpty()) {
            LookSection("Saved on this phone", "palette-section-saved", savedLooks.size) { index ->
                card(savedLooks[index], saved = true, tag = "palette-saved-$index", moreTag = "palette-more-$index", index = index)
            }
        }
        val looks = terminalPresets.filter(slot::accepts)
        LookSection("${slot.name} looks", "palette-section-${slot.name.lowercase()}", looks.size) { index ->
            card(looks[index], saved = false, tag = "palette-${looks[index].id}")
        }
        if (isServerLook(active)) {
            Text(
                "Uses the colors the Rex server sends for each pane, which may not match this appearance.",
                Modifier.fillMaxWidth().testTag("palette-server-note")
                    .padding(start = VeloTheme.space.s2, end = VeloTheme.space.s2, top = VeloTheme.space.s16, bottom = VeloTheme.space.s8),
                style = VeloTheme.type.caption, color = VeloTheme.surface.secondary,
            )
        }
        Text(
            "Programs that set their own background, like btop with its theme background on, keep their colors.",
            Modifier.fillMaxWidth().testTag("palette-program-note")
                .padding(start = VeloTheme.space.s2, end = VeloTheme.space.s2, top = VeloTheme.space.s16, bottom = VeloTheme.space.s8),
            style = VeloTheme.type.caption, color = VeloTheme.surface.secondary,
        )
    }
}

@Composable
private fun LookSection(title: String, tag: String, count: Int, card: @Composable (Int) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, Modifier.fillMaxWidth().testTag(tag)
            .padding(start = VeloTheme.space.s2, end = VeloTheme.space.s2, top = VeloTheme.space.s16, bottom = VeloTheme.space.s8),
            style = VeloTheme.type.caption.copy(fontWeight = FontWeight.Medium), color = VeloTheme.surface.secondary)
    }
    LookGrid(count, Modifier.fillMaxWidth(), card)
}

/** Cards fill columns of at least 140 dp like the mockup's `auto-fill`: a section with one card keeps one column's width. */
@Composable
private fun LookGrid(count: Int, modifier: Modifier = Modifier, card: @Composable (Int) -> Unit) {
    val gap = VeloTheme.space.s10
    val minCard = VeloTheme.medium(140.dp)
    Layout(content = { for (i in 0 until count) Box { card(i) } }, modifier = modifier) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val minPx = minCard.roundToPx()
        val width = constraints.maxWidth
        val columns = max(1, (width + gapPx) / (minPx + gapPx))
        val cardWidth = (width - gapPx * (columns - 1)) / columns
        val placeables = measurables.map { it.measure(Constraints.fixedWidth(cardWidth).copy(minHeight = 0)) }
        val rows = (count + columns - 1) / columns
        val rowHeights = (0 until rows).map { r ->
            (r * columns until minOf(count, (r + 1) * columns)).maxOf { placeables[it].height }
        }
        val height = rowHeights.sum() + gapPx * (rows - 1)
        layout(width, height) {
            var y = 0
            for (r in 0 until rows) {
                for (c in 0 until columns) {
                    val index = r * columns + c
                    if (index < count) placeables[index].placeRelative(c * (cardWidth + gapPx), y)
                }
                y += rowHeights[r] + gapPx
            }
        }
    }
}

@Composable
private fun LookCard(
    palette: TerminalPalette, saved: Boolean, index: Int?, tag: String, moreTag: String?,
    tried: Boolean, inUse: Boolean, earlier: Boolean, previous: Boolean,
    onChoose: () -> Unit, onMore: (() -> Unit)?,
) {
    val c = VeloTheme.surface
    val shape = rounded(VeloTheme.medium(14.dp))
    val label = lookCardLabel(palette, saved, inUse, earlier, previous, tried)
    val colors = sampleColors(palette)
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().testTag(tag).clip(shape).background(c.raised)
                .border(if (tried) VeloTheme.medium(2.dp) else 1.dp, if (tried) c.accent else c.divider, shape)
                .choiceFocus(shape)
                .selectable(selected = tried, role = Role.RadioButton, onClick = onChoose)
                .semantics { contentDescription = label }
                .padding(VeloTheme.space.s6),
        ) {
            MiniSample(colors, saved = saved, server = isServerLook(palette), modifier = Modifier.fillMaxWidth())
            Text(palette.name, Modifier.fillMaxWidth().saidBy(label)
                .padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, top = VeloTheme.space.s6, bottom = VeloTheme.space.s2),
                style = VeloTheme.type.value, color = c.text)
            if (isServerLook(palette)) {
                Text("Each server’s own colors", Modifier.fillMaxWidth().saidBy(label)
                    .padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, bottom = VeloTheme.space.s2),
                    style = VeloTheme.type.caption, color = c.secondary)
            }
            val pill = when {
                earlier -> "Earlier version in use"
                inUse -> "In use"
                previous -> "Previous"
                else -> null
            }
            if (pill != null || saved) {
                Row(
                    Modifier.fillMaxWidth().padding(start = VeloTheme.space.s4, end = VeloTheme.space.s4, top = VeloTheme.space.s2, bottom = VeloTheme.space.s2)
                        .heightIn(min = if (saved) MinTouch else 0.dp)
                        .padding(end = if (saved) VeloTheme.sizes.controlHeight else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pill != null) {
                        Box(
                            Modifier.testTag("palette-pill-$tag").clip(rounded(VeloTheme.radii.badge))
                                .background(if (inUse && !earlier) c.accent else c.glass)
                                .padding(horizontal = VeloTheme.medium(7.dp), vertical = VeloTheme.medium(3.dp)),
                        ) {
                            Text(pill, Modifier.saidBy(label), style = textAt(11f, FontWeight.Medium),
                                color = if (inUse && !earlier) c.onAccent else c.text)
                        }
                    }
                }
            }
        }
        if (onMore != null && moreTag != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).padding(VeloTheme.space.s2).size(MinTouch).testTag(moreTag)
                    .clip(Capsule).clickable(role = Role.Button, onClick = onMore),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.MoreVert, "More options for ${palette.name}", Modifier.size(VeloTheme.space.s20), tint = c.text)
            }
        }
    }
}

@Composable
private fun MiniSample(colors: List<Int>, saved: Boolean, server: Boolean, height: Dp? = null, modifier: Modifier = Modifier) {
    if (colors.size != TerminalRole.entries.size) return
    fun ink(role: TerminalRole) = Color(colors[role.ordinal] or (0xFF shl 24))
    val bg = ink(TerminalRole.Background)
    val fg = ink(TerminalRole.Foreground)
    val h = height ?: VeloTheme.medium(74.dp)
    val shape = rounded(VeloTheme.medium(9.dp))
    val style = monoAt(9f).copy(lineHeight = with(LocalDensity.current) { VeloTheme.medium(12.5.dp).toSp() })
    val text = buildAnnotatedString {
        withStyle(SpanStyle(color = ink(TerminalRole.Cyan))) { append("demo") }
        withStyle(SpanStyle(color = fg)) { append(" $ git diff\n") }
        withStyle(SpanStyle(color = ink(TerminalRole.Red))) { append("- old title\n") }
        withStyle(SpanStyle(color = ink(TerminalRole.Green))) { append("+ new title\n") }
        withStyle(SpanStyle(color = ink(TerminalRole.Yellow))) { append("!") }
        withStyle(SpanStyle(color = fg)) { append(" ") }
        withStyle(SpanStyle(color = bg, background = ink(TerminalRole.Selection))) { append("unsaved") }
        withStyle(SpanStyle(color = fg)) { append(" ") }
        withStyle(SpanStyle(color = bg, background = ink(TerminalRole.Cursor))) { append(" ") }
    }
    Box(
        modifier.height(h).clip(shape).background(bg).border(1.dp, Color(0x407F7F7F), shape)
            .clearAndSetSemantics {},
    ) {
        val compact = h <= VeloTheme.medium(64.dp)
        Text(text, Modifier.padding(start = VeloTheme.space.s8, end = VeloTheme.space.s8, top = if (compact) VeloTheme.space.s4 else VeloTheme.space.s6),
            style = style, color = fg, softWrap = false, maxLines = 4)
        if (!server) {
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(start = VeloTheme.space.s8, end = VeloTheme.space.s8, bottom = if (compact) VeloTheme.space.s4 else VeloTheme.space.s6),
                horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s2),
            ) {
                for (role in TerminalRole.entries.drop(TerminalRole.Black.ordinal).take(8)) {
                    Box(Modifier.weight(1f).height(VeloTheme.medium(5.dp)).clip(rounded(VeloTheme.medium(1.dp))).background(ink(role)))
                }
            }
        }
    }
}

@Composable
private fun PaletteLink(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, contentDescription: String? = null,
) {
    val c = VeloTheme.surface
    Box(
        modifier.heightIn(min = MinTouch).widthIn(min = MinTouch).clip(Capsule).choiceFocus(Capsule)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier)
            .padding(horizontal = VeloTheme.space.s6),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, Modifier.saidBy(contentDescription), style = VeloTheme.type.caption, fontWeight = FontWeight.Medium,
            color = c.accent)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteSample(
    colors: List<Int>, lookName: String, locked: Boolean, adjusting: Boolean, selected: TerminalRole?,
    issues: Map<TerminalRole, ContrastIssue>, changed: Set<TerminalRole>, onRole: (TerminalRole) -> Unit,
    exampleTag: Boolean = false,
) {
    if (colors.size != TerminalRole.entries.size) return
    val c = VeloTheme.surface
    val density = LocalDensity.current
    fun ink(role: TerminalRole) = Color(colors[role.ordinal] or (0xFF shl 24))
    val bg = ink(TerminalRole.Background)
    val fg = ink(TerminalRole.Foreground)
    val font = monoAt(13f)
    val minLineSp = with(density) { VeloTheme.space.s24.toSp().value }
    val lineHeightSp = maxOf(minLineSp, font.fontSize.value * 1.6f)
    val lineStyle = font.copy(lineHeight = lineHeightSp.sp)
    val measurer = rememberTextMeasurer()
    val spaceWidth = with(density) { measurer.measure(" ", lineStyle).size.width.toDp() }
    val cursorWidth = with(density) { measurer.measure("M", lineStyle).size.width.toDp() }
    val cellShape = rounded(if (adjusting) VeloTheme.medium(6.dp) else VeloTheme.space.s4)
    val cellHeight = if (adjusting) MinTouch else VeloTheme.space.s24
    val ringBg = bg
    val ringFg = fg
    @Composable fun partModifier(role: TerminalRole, label: String, shape: androidx.compose.ui.graphics.Shape) = Modifier
        .widthIn(min = VeloTheme.space.s24).heightIn(min = VeloTheme.space.s24).choiceFocus(shape)
        .clickable(role = Role.Button) { onRole(role) }
        .semantics {
            contentDescription = label
            if (locked) disabled()
        }
        .then(if (selected == role && adjusting) Modifier.paletteRing(ringBg, ringFg, shape) else Modifier)
    @Composable fun rolePart(role: TerminalRole, text: String, tag: String, content: @Composable () -> Unit) {
        val label = roleLabel(role, colors, selected == role && adjusting, if (adjusting) issues[role] else null)
        Box(Modifier.testTag(tag).then(partModifier(role, label, rounded(VeloTheme.space.s4))), contentAlignment = Alignment.CenterStart) { content() }
    }
    @Composable fun word(role: TerminalRole, text: String, tag: String, color: Color = ink(role)) {
        rolePart(role, text, tag) {
            Text(text, Modifier.clearAndSetSemantics {}, style = lineStyle.copy(color = color), softWrap = false, maxLines = 1)
        }
    }
    Box(
        Modifier.fillMaxWidth().testTag("palette-preview").clip(rounded(VeloTheme.radii.group)).background(bg)
            .border(1.dp, Color(0x407F7F7F), rounded(VeloTheme.radii.group)),
    ) {
        val bgLabel = roleLabel(TerminalRole.Background, colors, selected == TerminalRole.Background && adjusting, null)
        val bgShape = rounded(VeloTheme.radii.group)
        Box(
            Modifier.matchParentSize().testTag("palette-part-background")
                .choiceFocus(bgShape)
                .clickable(role = Role.Button) { onRole(TerminalRole.Background) }
                .semantics { contentDescription = bgLabel; if (locked) disabled() }
                .then(if (selected == TerminalRole.Background && adjusting) Modifier.paletteRing(ringBg, ringFg, bgShape) else Modifier),
        )
        Column(
            Modifier.fillMaxWidth()
                .padding(
                    start = if (adjusting) VeloTheme.space.s10 else VeloTheme.space.s14,
                    end = if (adjusting) VeloTheme.space.s10 else VeloTheme.space.s14,
                    top = VeloTheme.space.s10, bottom = if (adjusting) VeloTheme.space.s10 else VeloTheme.medium(28.dp),
                ),
        ) {
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    word(TerminalRole.Red, "- old title", "palette-part-red")
                }
            }
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    word(TerminalRole.Green, "+ new title", "palette-part-green")
                }
            }
            // Lines of several parts wrap like a terminal at narrow widths or large type, so no part is cut to nothing.
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spaceWidth)) {
                    word(TerminalRole.Yellow, "! warning:", "palette-part-yellow")
                    rolePart(TerminalRole.Selection, "unsaved", "palette-part-selection") {
                        Text("unsaved", Modifier.clearAndSetSemantics {},
                            style = lineStyle.copy(color = bg, background = ink(TerminalRole.Selection)),
                            softWrap = false, maxLines = 1)
                    }
                    word(TerminalRole.Foreground, "changes", "palette-part-foreground-changes")
                }
            }
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    word(TerminalRole.BrightBlack, "# 2 files changed", "palette-part-bright-black")
                }
            }
            Box(Modifier.fillMaxWidth().clipToBounds()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(spaceWidth)) {
                    word(TerminalRole.Cyan, "demo", "palette-part-cyan")
                    word(TerminalRole.Blue, "~/app", "palette-part-blue")
                    word(TerminalRole.Magenta, "(main)", "palette-part-magenta")
                    // The cursor stays right after the command it follows.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        word(TerminalRole.Foreground, "$ git push", "palette-part-foreground-push")
                        val cursorLabel = roleLabel(TerminalRole.Cursor, colors, selected == TerminalRole.Cursor && adjusting, if (adjusting) issues[TerminalRole.Cursor] else null)
                        Box(
                            Modifier.testTag("palette-part-cursor").widthIn(min = VeloTheme.space.s24).heightIn(min = VeloTheme.space.s24)
                                .choiceFocus(rounded(VeloTheme.space.s4))
                                .clickable(role = Role.Button) { onRole(TerminalRole.Cursor) }
                                .semantics { contentDescription = cursorLabel; if (locked) disabled() }
                                .then(if (selected == TerminalRole.Cursor && adjusting) Modifier.paletteRing(ringBg, ringFg, rounded(VeloTheme.space.s4)) else Modifier),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Box(
                                Modifier.width(cursorWidth).height(with(density) { lineHeightSp.sp.toDp() })
                                    .background(ink(TerminalRole.Cursor)),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(VeloTheme.space.s8))
            // Equal columns across the sample, like the mockup's `repeat(8, 1fr)`: eight while a cell stays at least as
            // wide as it is tall (48 dp while adjusting, so each role keeps a 48 dp control), else four, then two. No cell
            // has a fixed width, so the strip never runs past the card.
            val gap = if (adjusting) VeloTheme.space.s2 else VeloTheme.medium(3.dp)
            @Composable fun stripCell(cellRole: TerminalRole) {
                val cellLabel = roleLabel(cellRole, colors, selected == cellRole && adjusting,
                    if (adjusting) issues[cellRole] else null)
                val issue = if (adjusting) issues[cellRole] else null
                Box(
                    Modifier.height(cellHeight).testTag("palette-cell-${cellRole.key}")
                        .background(ink(cellRole), cellShape)
                        .choiceFocus(cellShape)
                        .clickable(role = Role.Button) { onRole(cellRole) }
                        .semantics { contentDescription = cellLabel; if (locked) disabled() }
                        .then(if (selected == cellRole && adjusting) Modifier.paletteRing(ringBg, ringFg, cellShape) else Modifier),
                ) {
                    if (adjusting && issue?.level == ContrastLevel.Warn) {
                        Box(
                            Modifier.align(Alignment.TopEnd).offset(x = VeloTheme.medium(3.dp), y = VeloTheme.medium((-5).dp)).size(VeloTheme.space.s18)
                                .clip(Capsule).background(c.warning).testTag("palette-cell-warn-${cellRole.key}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(VeloTheme.medium(12.dp)),
                                tint = if (c.warning.luminance() > .4f) Color.Black else Color.White)
                        }
                    }
                    if (adjusting && cellRole in changed) {
                        Box(
                            Modifier.align(Alignment.BottomStart).padding(start = VeloTheme.space.s4, bottom = VeloTheme.space.s4)
                                .size(VeloTheme.space.s6).clip(Capsule).background(fg).border(1.dp, bg, Capsule),
                        )
                    }
                }
            }
            Layout(
                content = { for (cellRole in TerminalRole.entries.drop(TerminalRole.Black.ordinal)) stripCell(cellRole) },
                modifier = Modifier.fillMaxWidth(),
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val gapPx = gap.roundToPx()
                val minCell = cellHeight.roundToPx()
                val columns = generateSequence(8) { it / 2 }.first { it == 1 || it * minCell + (it - 1) * gapPx <= width }
                val cell = (width - (columns - 1) * gapPx) / columns
                val rows = measurables.map { it.measure(Constraints.fixedWidth(cell)) }.chunked(columns)
                layout(width, rows.sumOf { row -> row.maxOf { it.height } } + gapPx * (rows.size - 1)) {
                    var y = 0
                    for (row in rows) {
                        // The pixels the equal cells leave over widen the gaps, so the last column ends at the card's edge.
                        row.forEachIndexed { i, p -> p.placeRelative(if (columns == 1) 0 else i * (width - cell) / (columns - 1), y) }
                        y += row.maxOf { it.height } + gapPx
                    }
                }
            }
        }
        if (exampleTag) {
            Text(
                "Example colors",
                Modifier.align(Alignment.TopEnd).padding(top = VeloTheme.space.s10, end = VeloTheme.space.s10)
                    .clip(rounded(VeloTheme.radii.badge)).background(c.secondary.copy(alpha = .28f))
                    .padding(horizontal = VeloTheme.space.s8, vertical = VeloTheme.space.s4).testTag("palette-example-tag").saidElsewhere("Example colors"),
                style = textAt(11f, FontWeight.Medium), color = fg,
            )
        }
    }
}

/** Two-tone ring (background gap then foreground ink), drawn inside the part's bounds. */
@Composable
private fun Modifier.paletteRing(bg: Color, fg: Color, shape: androidx.compose.ui.graphics.Shape): Modifier {
    val outer = VeloTheme.space.s4
    val inner = VeloTheme.space.s2
    val radius = VeloTheme.space.s4
    return drawBehind {
        val outerPx = outer.toPx()
        val innerPx = inner.toPx()
        val radiusPx = radius.toPx()
        drawRoundRect(fg, topLeft = Offset.Zero, size = size, cornerRadius = CornerRadius(radiusPx), style = androidx.compose.ui.graphics.drawscope.Stroke(outerPx))
        drawRoundRect(bg, topLeft = Offset(innerPx, innerPx), size = Size(size.width - 2 * innerPx, size.height - 2 * innerPx),
            cornerRadius = CornerRadius(radiusPx), style = androidx.compose.ui.graphics.drawscope.Stroke(innerPx))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdjustView(
    draft: AdjustDraft, role: TerminalRole, hexText: String, hexError: Boolean,
    issues: Map<TerminalRole, ContrastIssue>, wide: Boolean,
    onSelectRole: (TerminalRole) -> Unit, onHexChange: (String) -> Unit, onHexCommit: () -> Unit, onSuggestion: (Int) -> Unit,
    onCancel: () -> Unit, onSave: () -> Unit, onSampleRole: (TerminalRole) -> Unit,
) {
    val c = VeloTheme.surface
    val colors = draft.colors
    val bg = colors[TerminalRole.Background.ordinal]
    val cur = colors[role.ordinal]
    val changedRoles = TerminalRole.entries.filter { colors[it.ordinal] != draft.original[it.ordinal] }
    val nChanged = changedRoles.size
    val title = if (draft.savedName != null) "Adjusting ${draft.savedName}" else "Adjusting a copy of ${draft.from.name}"
    val caption = "Tap the sample to pick a color" + if (nChanged > 0) " · $nChanged changed" else ""
    // The family the draft's colors now belong to, when the edit moved the look out of its own (#1116): saved, it joins
    // that family's list, so the editor says so and names the save after it.
    val flipped = PaletteSlot.of(TerminalPalette("", colors)).takeIf { it != PaletteSlot.of(draft.from) }
    val fgIssue = issues[TerminalRole.Foreground]
    val fgBlock = fgIssue?.level == ContrastLevel.Block
    val blockedByColor = issues.values.any { it.level == ContrastLevel.Block }
    val canSave = !hexError && !blockedByColor
    val roleIssue = issues[role]
    val note = when {
        hexError -> RoleNote(NoteKind.Error, "Enter 6 hex digits, like ${hexOf(cur)}. The sample keeps the last valid color.")
        role == TerminalRole.Background -> {
            val ratio = terminalContrast(colors[TerminalRole.Foreground.ordinal], bg)
            if (fgBlock) RoleNote(NoteKind.Error, "Text on this background: ${ratioText(ratio)}. Needs 4.5:1 to save.")
            else RoleNote(NoteKind.Ok, "Text on this background: ${ratioText(ratio)}")
        }
        roleIssue?.level == ContrastLevel.Block -> RoleNote(
            NoteKind.Error, "Too hard to read: ${ratioText(roleIssue.ratio)}. Text needs 4.5:1 to save.",
            readablePaletteColor(cur, bg, TEXT_MIN_CONTRAST), "Make readable",
        )
        roleIssue?.level == ContrastLevel.Warn -> RoleNote(
            NoteKind.Warn, "Hard to see on this background: ${ratioText(roleIssue.ratio)}. You can still save.",
            readablePaletteColor(cur, bg, WARN_MIN_CONTRAST), "Make clearer",
        )
        else -> RoleNote(NoteKind.Ok, "Readable on this background: ${ratioText(terminalContrast(cur, bg))}")
    }
    // Fold8 F3: with the keyboard up the details are short. While the hex field has focus and its value blocks saving
    // or earns a warning, the role row, the reason and its fix are brought into view together: when the field gains
    // focus and when the reason changes.
    var hexFocused by remember { mutableStateOf(false) }
    var detailsHeight by remember { mutableIntStateOf(0) }
    var roleBlockHeight by remember { mutableIntStateOf(0) }
    val roleBlock = remember { BringIntoViewRequester() }
    val revealReason = hexFocused && (note.kind == NoteKind.Error || note.kind == NoteKind.Warn)
    LaunchedEffect(revealReason, note) { if (revealReason) roleBlock.bringIntoView() }
    val others = TerminalRole.entries.filter {
        it != role && it != TerminalRole.Background && issues[it]?.level == ContrastLevel.Warn
    }
    val shades = paletteShades(cur)
    val shadeWarn = shades.any { roleIssueEffect(role, it, colors) == ContrastLevel.Warn }
    val fromLooks = terminalPresets.filter { it.name != draft.from.name }
    val fromWarn = !shadeWarn && fromLooks.any { roleIssueEffect(role, it.colors[role.ordinal], colors) == ContrastLevel.Warn }
    val match = fromLooks.firstOrNull { it.colors[role.ordinal] == cur }
    val currentChanged = cur != draft.original[role.ordinal]
    val original = draft.original[role.ordinal]

    val header: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            Text(title, Modifier.testTag("palette-adjust-title"), style = VeloTheme.type.bodyStrong, color = c.text)
            Text(caption, Modifier.testTag("palette-adjust-caption").semantics { liveRegion = LiveRegionMode.Polite },
                style = VeloTheme.type.caption, color = c.secondary)
            if (flipped != null) {
                Text("This theme is now ${flipped.name}", Modifier.testTag("palette-family-note").semantics { liveRegion = LiveRegionMode.Polite },
                    style = VeloTheme.type.caption, color = c.accent)
            }
            Spacer(Modifier.height(VeloTheme.space.s6))
            PaletteSample(
                colors = colors, lookName = title, locked = false, adjusting = true, selected = role,
                issues = issues, changed = changedRoles.toSet(), onRole = onSampleRole,
            )
        }
    }
    val chips: @Composable () -> Unit = {
        ChipRow(Modifier.fillMaxWidth().selectableGroup()) {
            for (pick in listOf(TerminalRole.Foreground, TerminalRole.Background, TerminalRole.Cursor, TerminalRole.Selection)) {
                val label = roleLabel(pick, colors, pick == role, issues[pick])
                val selected = pick == role
                val shape = Capsule
                Row(
                    Modifier.heightIn(min = MinTouch).widthIn(min = MinTouch).testTag("palette-chip-${pick.key}")
                        .clip(shape)
                        .background(if (selected) c.glassSelected else c.glass)
                        .border(if (selected) VeloTheme.medium(2.dp) else 1.dp, if (selected) c.selectedEdge else c.glassEdge, shape)
                        .choiceFocus(shape)
                        .clickable(role = Role.Button) { onSelectRole(pick) }
                        .semantics { contentDescription = label }
                        .padding(horizontal = VeloTheme.space.s8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s6, Alignment.CenterHorizontally),
                ) {
                    Box(Modifier.size(VeloTheme.space.s14).clip(Capsule).background(Color(colors[pick.ordinal] or (0xFF shl 24)))
                        .border(1.dp, Color(0x997F7F7F), Capsule))
                    Text(pick.plainName, Modifier.saidBy(label), style = textAt(13f, FontWeight.Medium), color = c.text)
                    IssueMark(issues[pick]?.level, size = VeloTheme.space.s16, tag = "palette-chip-mark-${pick.key}")
                }
            }
        }
    }
    val details: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                val roleShape = rounded(VeloTheme.radii.group)
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(roleBlock).onSizeChanged { roleBlockHeight = it.height }) {
                    Row(Modifier.fillMaxWidth().testTag("palette-role-row"), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(VeloTheme.sizes.controlHeight).clip(roleShape).background(Color(cur or (0xFF shl 24)))
                            .border(1.dp, Color(0x997F7F7F), roleShape).clearAndSetSemantics {})
                        Column(Modifier.weight(1f).padding(horizontal = VeloTheme.space.s12)) {
                            Text(role.plainName, Modifier.testTag("palette-role-name"),
                                style = VeloTheme.type.bodyStrong, color = c.text)
                            Text("${role.what} · ${role.techName}", Modifier.testTag("palette-role-what"),
                                style = VeloTheme.type.caption, color = c.secondary)
                        }
                        val density = LocalDensity.current
                        val measurer = rememberTextMeasurer()
                        val hexStyle = monoAt(15f)
                        val hexWidth = with(density) { measurer.measure("#FFFFFF", hexStyle).size.width.toDp() } + VeloTheme.medium(34.dp)
                        PaletteHexField(
                            hexText, onHexChange, onHexCommit, { hexFocused = it }, hexError, "${role.plainName} hex value",
                            Modifier.width(maxOf(VeloTheme.medium(112.dp), hexWidth)),
                        )
                    }
                    Spacer(Modifier.height(VeloTheme.space.s8))
                    NoteRow(note, onFix = note.fix?.let { fix -> { onSuggestion(fix) } })
                }
                if (others.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s4), verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        Text("Also check", Modifier.padding(vertical = VeloTheme.space.s14), style = VeloTheme.type.caption, color = c.warning)
                        for (other in others) {
                            val ratio = ratioText(issues[other]!!.ratio)
                            PaletteLink(
                                "${other.plainName} $ratio", { onSelectRole(other) },
                                Modifier.testTag("palette-also-${other.key}"),
                                contentDescription = "${other.plainName}, hard to see, $ratio",
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(VeloTheme.space.s8))
            Column(Modifier.fillMaxWidth()) {
                SugLabel(
                    if (currentChanged) "Original, lighter or darker" else "Lighter or darker",
                    legend = shadeWarn, tag = "palette-shades-label",
                )
                val count = shades.size + if (currentChanged) 1 else 0
                PaletteSwatchRow(count) { index ->
                    val reset = currentChanged && index == 0
                    val shadeIndex = if (currentChanged) index - 1 else index
                    if (reset) {
                        SwatchCell(
                            color = original, selected = false, effect = null, tag = "palette-reset",
                            description = "Reset ${role.plainName} to ${hexOf(original)}",
                            onClick = { onSuggestion(original) },
                        ) {
                            Icon(Icons.Default.Refresh, null, Modifier.size(VeloTheme.space.s18),
                                tint = Color(inkOn(original) or (0xFF shl 24)))
                        }
                    } else {
                        val step = paletteShadeSteps[shadeIndex]
                        val color = shades[shadeIndex]
                        val effect = roleIssueEffect(role, color, colors)
                        val label = shadeLabel(role, step)
                        SwatchCell(
                            color = color, selected = color == cur, effect = effect,
                            tag = "palette-shade-$shadeIndex",
                            description = suggestionDescription(label, color, effect, role, color == cur),
                            onClick = { onSuggestion(color) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(VeloTheme.space.s8))
            Column(Modifier.fillMaxWidth()) {
                SugLabel(
                    "${role.plainName} in other looks",
                    legend = fromWarn, tag = "palette-from-label", trailing = match?.let { "Now ${it.name}’s" },
                )
                PaletteSwatchRow(fromLooks.size) { index ->
                    val preset = fromLooks[index]
                    val color = preset.colors[role.ordinal]
                    val effect = roleIssueEffect(role, color, colors)
                    val label = "${preset.name}’s ${role.plainName.lowercase()}"
                    SwatchCell(
                        color = color, selected = color == cur, effect = effect,
                        tag = "palette-from-${preset.id}",
                        description = suggestionDescription(label, color, effect, role, color == cur),
                        onClick = { onSuggestion(color) },
                    )
                }
            }
        }
    }
    val actions: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8), verticalAlignment = Alignment.CenterVertically) {
            VeloButton("Cancel", onCancel, Modifier.weight(1f), tag = "palette-cancel")
            if (fgBlock && role != TerminalRole.Foreground) {
                VeloButton(
                    "Fix Text to save", { onSelectRole(TerminalRole.Foreground) }, Modifier.weight(1f),
                    icon = rememberVectorPainter(Icons.Outlined.ErrorOutline), tag = "palette-fix-text",
                )
            }
            VeloButton(if (flipped == null) "Save…" else "Save as ${flipped.name} theme", onSave, Modifier.weight(1f), kind = ButtonKind.Primary, enabled = canSave, tag = "palette-save")
        }
    }
    if (wide) {
        val leftScroll = rememberScrollState()
        val rightScroll = rememberScrollState()
        // When the role row, the reason and its fix are taller than the details' short window, the sample's column
        // narrows so the details get wider and shorter; it stays narrow until the reason no longer needs showing.
        var narrowSample by remember(revealReason) { mutableStateOf(false) }
        LaunchedEffect(revealReason, roleBlockHeight, detailsHeight) {
            if (revealReason && detailsHeight > 0 && roleBlockHeight > detailsHeight) narrowSample = true
        }
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.width(if (narrowSample) VeloTheme.medium(240.dp) else VeloTheme.medium(440.dp)).fillMaxHeight().testTag("palette-adjust-left").verticalScroll(leftScroll)
                    .padding(top = VeloTheme.space.s8, bottom = VeloTheme.space.s8, end = VeloTheme.space.s12),
                verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s8),
            ) {
                header()
                chips()
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(c.divider))
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = VeloTheme.space.s12, top = VeloTheme.space.s8, bottom = VeloTheme.space.s8)) {
                Column(Modifier.weight(1f).fillMaxWidth().testTag("palette-adjust-scroll").onSizeChanged { detailsHeight = it.height }.verticalScroll(rightScroll)) {
                    details()
                }
                actions()
            }
        }
    } else {
        val scroll = rememberScrollState()
        val headerScroll = rememberScrollState()
        PinnedColumn(
            middleMin = VeloTheme.medium(120.dp), modifier = Modifier.fillMaxSize(),
            // The details' top padding over the role row, its reason and fix while they are brought into view.
            middleNeed = if (revealReason) with(LocalDensity.current) { roleBlockHeight.toDp() } + VeloTheme.space.s8 else 0.dp,
            top = {
                Column(Modifier.fillMaxWidth().testTag("palette-adjust-header").verticalScroll(headerScroll).padding(top = VeloTheme.space.s8)) {
                    header()
                }
            },
            middle = {
                Column(Modifier.fillMaxSize().testTag("palette-adjust-scroll").verticalScroll(scroll).padding(top = VeloTheme.space.s8)) {
                    chips()
                    Spacer(Modifier.height(VeloTheme.space.s8))
                    details()
                    Spacer(Modifier.height(VeloTheme.space.s4))
                }
            },
            bottom = { Box(Modifier.fillMaxWidth().padding(vertical = VeloTheme.space.s8)) { actions() } },
        )
    }
}

/** Chips share each line like CSS `flex: 1 1 auto`: each keeps its natural width and the spare width is split evenly. */
@Composable
private fun ChipRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val gap = VeloTheme.space.s4
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val width = constraints.maxWidth
        val natural = measurables.map { min(width, it.maxIntrinsicWidth(Constraints.Infinity)) }
        val lines = mutableListOf<IntRange>()
        var start = 0
        var used = 0
        for (i in measurables.indices) {
            val next = if (i == start) natural[i] else used + gapPx + natural[i]
            if (i > start && next > width) {
                lines += start until i
                start = i
                used = natural[i]
            } else used = next
        }
        if (measurables.isNotEmpty()) lines += start until measurables.size
        val placed = lines.map { line ->
            val spare = width - (line.sumOf { natural[it] } + gapPx * (line.count() - 1))
            val extra = if (spare > 0) spare / line.count() else 0
            line.map { measurables[it].measure(Constraints.fixedWidth(natural[it] + extra).copy(minHeight = 0)) }
        }
        val height = placed.sumOf { row -> row.maxOf { it.height } } + gapPx * (placed.size - 1).coerceAtLeast(0)
        layout(width, height) {
            var y = 0
            for (row in placed) {
                var x = 0
                for (p in row) { p.placeRelative(x, y); x += p.width + gapPx }
                y += row.maxOf { it.height } + gapPx
            }
        }
    }
}

@Composable
private fun PaletteHexField(
    value: String, onValueChange: (String) -> Unit, onCommit: () -> Unit, onFocus: (Boolean) -> Unit, error: Boolean,
    description: String, modifier: Modifier = Modifier,
) {
    val c = VeloTheme.surface
    var focused by remember { mutableStateOf(false) }
    val ring = when {
        error -> c.danger
        focused -> c.fieldFocus
        else -> null
    }
    Box(
        modifier.heightIn(min = MinTouch).glassControl(Capsule, ring = ring).padding(horizontal = VeloTheme.space.s14),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value, onValueChange,
            Modifier.fillMaxWidth().testTag("palette-hex-field")
                .onFocusChanged {
                    if (focused && !it.isFocused) onCommit()
                    focused = it.isFocused
                    onFocus(it.isFocused)
                }
                .semantics { contentDescription = description },
            singleLine = true,
            textStyle = monoAt(15f).copy(color = c.text),
            cursorBrush = SolidColor(c.fieldFocus),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onCommit() }),
        )
    }
}

@Composable
private fun NoteRow(note: RoleNote, onFix: (() -> Unit)?) {
    val c = VeloTheme.surface
    val color = when (note.kind) {
        NoteKind.Error -> c.dangerText
        NoteKind.Warn -> c.warning
        NoteKind.Info -> c.accent
        NoteKind.Ok -> c.secondary
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (note.fixLabel != null) MinTouch else VeloTheme.space.s20)
            .testTag("palette-role-note-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (note.kind) {
            NoteKind.Error -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(VeloTheme.space.s18).testTag("palette-note-block"), tint = color)
            NoteKind.Warn -> Icon(Icons.Outlined.WarningAmber, null, Modifier.size(VeloTheme.space.s18).testTag("palette-note-warn"), tint = color)
            NoteKind.Info -> Icon(Icons.Outlined.Info, null, Modifier.size(VeloTheme.space.s18).testTag("palette-note-info"), tint = color)
            NoteKind.Ok -> Icon(Icons.Outlined.CheckCircle, null, Modifier.size(VeloTheme.space.s18).testTag("palette-note-ok"), tint = color)
        }
        Spacer(Modifier.width(VeloTheme.space.s8))
        Text(
            note.text, Modifier.weight(1f).testTag("palette-role-note").semantics { liveRegion = LiveRegionMode.Polite },
            style = VeloTheme.type.caption.paragraph(1.45.em), color = color,
        )
        if (note.fixLabel != null && note.fix != null && onFix != null) {
            val desc = "${note.fixLabel}: use ${hexOf(note.fix)}"
            PaletteLink(note.fixLabel, onFix, Modifier.testTag("palette-fix"), contentDescription = desc)
        }
    }
}

@Composable
private fun IssueMark(level: ContrastLevel?, size: Dp, tag: String) {
    if (level == null) return
    val c = VeloTheme.surface
    when (level) {
        ContrastLevel.Block -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(size).testTag(tag),
            tint = c.dangerText)
        ContrastLevel.Warn -> Icon(Icons.Outlined.WarningAmber, null, Modifier.size(size).testTag(tag),
            tint = c.warning)
    }
}

@Composable
private fun SugLabel(title: String, legend: Boolean, tag: String, trailing: String? = null) {
    val c = VeloTheme.surface
    Row(
        Modifier.fillMaxWidth().padding(start = VeloTheme.space.s2, end = VeloTheme.space.s2, bottom = VeloTheme.space.s4),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s8),
    ) {
        Text(title, Modifier.testTag(tag), style = textAt(12f), color = c.secondary)
        if (trailing != null) {
            Text(trailing, Modifier.weight(1f), style = textAt(12f), color = c.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        } else Spacer(Modifier.weight(1f))
        if (legend) {
            Row(
                Modifier.testTag("palette-legend-warn"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(VeloTheme.medium(3.dp)),
            ) {
                Icon(Icons.Outlined.WarningAmber, null, Modifier.size(VeloTheme.space.s14), tint = c.secondary)
                Text("Hard to see", style = textAt(12f), color = c.secondary)
            }
        }
    }
}

@Composable
private fun PaletteSwatchRow(count: Int, content: @Composable (Int) -> Unit) {
    val gap = VeloTheme.medium(3.dp)
    Layout(content = { for (i in 0 until count) Box { content(i) } }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val minPx = MinTouch.roundToPx()
        val width = constraints.maxWidth
        val perRow = max(1, min(count, (width + gapPx) / (minPx + gapPx)))
        val rows = (count + perRow - 1) / perRow
        val childWidth = (width - gapPx * (perRow - 1)) / perRow
        val placeables = measurables.map {
            it.measure(Constraints(minWidth = childWidth, maxWidth = childWidth, minHeight = minPx, maxHeight = Int.MAX_VALUE))
        }
        val rowHeights = (0 until rows).map { r ->
            (r * perRow until minOf(count, (r + 1) * perRow)).maxOf { placeables[it].height }
        }
        val height = rowHeights.sum() + gapPx * (rows - 1)
        layout(width, height) {
            var y = 0
            for (r in 0 until rows) {
                for (c in 0 until perRow) {
                    val index = r * perRow + c
                    if (index < count) placeables[index].placeRelative(c * (childWidth + gapPx), y)
                }
                y += rowHeights[r] + gapPx
            }
        }
    }
}

@Composable
private fun SwatchCell(
    color: Int, selected: Boolean, effect: ContrastLevel?, tag: String, description: String, onClick: () -> Unit,
    content: @Composable () -> Unit = {},
) {
    val c = VeloTheme.surface
    val shape = rounded(VeloTheme.radii.group)
    Box(
        Modifier.fillMaxWidth().height(MinTouch).testTag(tag).clip(shape)
            .background(Color(color or (0xFF shl 24)))
            .border(if (selected) VeloTheme.medium(2.dp) else 1.dp, if (selected) c.text else Color(0x737F7F7F), shape)
            .choiceFocus(shape)
            .clickable(role = Role.Button) { onClick() }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        content()
        if (effect != null) {
            val tint = if (effect == ContrastLevel.Block) c.dangerText else c.warning
            when (effect) {
                ContrastLevel.Block -> Icon(Icons.Outlined.ErrorOutline, null,
                    Modifier.size(VeloTheme.space.s18).testTag("palette-mark-block"), tint = tint)
                ContrastLevel.Warn -> Icon(Icons.Outlined.WarningAmber, null,
                    Modifier.size(VeloTheme.space.s18).testTag("palette-mark-warn"), tint = tint)
            }
        }
    }
}
