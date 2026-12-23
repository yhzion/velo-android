package io.github.yhzion.velo.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import io.github.yhzion.velo.FontTooLarge
import io.github.yhzion.velo.importDigest
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.RetainedEffect
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.FontSlot
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.TerminalFace
import io.github.yhzion.velo.TerminalFont
import io.github.yhzion.velo.faceChoices
import io.github.yhzion.velo.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Where a terminal font comes from, as the font list groups them. */
enum class FontGroup(val title: String, val id: String) {
    BuiltIn("Built-in", "built-in"), Device("On this device", "device"), Imported("Imported", "imported"),
}

/** The group of [font]: an imported font's id starts with `import:`, a device font's with `device:`. */
fun fontGroup(font: TerminalFont): FontGroup = when {
    font.id.startsWith("import:") -> FontGroup.Imported
    font.id.startsWith("device:") -> FontGroup.Device
    else -> FontGroup.BuiltIn
}

/** [fonts] by group, in [FontGroup] order, each in the order given; a group without any is left out. */
fun fontGroups(fonts: List<TerminalFont>): List<Pair<FontGroup, List<TerminalFont>>> =
    FontGroup.entries.mapNotNull { group -> fonts.filter { fontGroup(it) == group }.takeIf { it.isNotEmpty() }?.let { group to it } }

/** A font's name in test tags: lower case, words joined by dashes ("jetbrains-mono"). */
fun fontTagId(label: String): String = label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** What a font's row says under its name: that it draws its own Hangul, that it was imported. */
fun fontNote(font: TerminalFont): String? =
    listOfNotNull("Korean".takeIf { font.hangul }, "imported".takeIf { fontGroup(font) == FontGroup.Imported })
        .joinToString(", ").replaceFirstChar(Char::uppercaseChar).ifEmpty { null }

/** The most rows in one item of the list: a group of device fonts can be long, and each row loads its face. */
private const val ROWS_PER_ITEM = 20

internal const val ImportFont = "Import font…"

/** Prefer the requested design across the entire collection, then the closest weight of that slant. */
internal fun importedFace(fonts: List<TerminalFont>, slot: FontSlot): TerminalFace {
    val weight = if (slot == FontSlot.Italic) 400 else 700
    return fonts.flatMap { it.faceChoices() }.minWith(compareBy(
        { (it.style xor slot.style) and android.graphics.Typeface.ITALIC },
        { (it.style xor slot.style) and android.graphics.Typeface.BOLD },
        { kotlin.math.abs((it.member?.style?.weight ?: weight) - weight) },
    ))
}

/** A collection is one file. Clear every override that points into it before sending the new faces. */
internal suspend fun SettingsHost.deleteImportedFont(font: TerminalFont): Boolean = withContext(NonCancellable) {
    val digest = importDigest(font.id) ?: return@withContext false
    // Only the file work leaves the UI thread. Leaving the page cannot cancel repair after unlink.
    if (!offMain(io) { fontStore?.deleteImported(font.id) == true }) return@withContext false
    val normal = importDigest(settings.font.id) == digest
    if (normal) settings.saveFont(TerminalFont.JETBRAINS)
    val slots = settings.styleFaces.filterValues { importDigest(it.family.id) == digest }.keys
    for (slot in slots) settings.saveFace(slot, null)
    if (normal || slots.isNotEmpty()) pushFont()
    true
}

/** The Font page's [FontWork], kept in the open settings ([SettingsSession.slot]) until they close. */
internal val FontWorkSlot = SettingsSlot<FontWork>("terminal-font")

/**
 * The Font page's list and the work on it: a font's import and its deletion. It belongs to the open settings, so an import
 * that takes seconds ends as it would have when the page is left or the activity is made again meanwhile (#1377): the font
 * is used, and the page says so, or why not, when it is open again. One at a time: a list read before an import ended
 * never replaces the one that has its fonts. A file whose provider does not give it within [READ_LIMIT_MS] is given up, so
 * the list is not kept waiting for it. It holds nothing of an activity. Written on the main thread.
 */
@Stable
internal class FontWork(private val host: SettingsHost, private val scope: CoroutineScope) {
    var choices by mutableStateOf(TerminalFont.bundled)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** The [error] is new: the page has not turned to where it says it yet ([told]). */
    var untold by mutableStateOf(false)
        private set
    /** The fonts an import brought, until the page has turned its list to them ([shown]). */
    var brought by mutableStateOf<List<TerminalFont>?>(null)
        private set
    private var read by mutableStateOf(false)
    private var under by mutableIntStateOf(0)
    private val turn = Mutex()

    /** The list is being read or changed: nothing is picked from it meanwhile. */
    val loading: Boolean get() = !read || under > 0

    private suspend fun work(block: suspend () -> Unit) {
        under++
        try { turn.withLock { block() } } finally { under-- }
    }

    suspend fun load() = work {
        choices = offMain(host.io) { host.fontChoices() }
        read = true
    }

    /** Brings the fonts of [uri] and uses one: for [target], or as the terminal's font when it is null. */
    fun bring(uri: Uri, target: FontSlot?) {
        scope.launch {
            work {
                error = null
                try {
                    // On its own: a provider that stalls holds its thread, whatever is canceled.
                    val reading = scope.async { runCatching { offMain(host.io) { host.importFont(uri) to host.fontChoices() } } }
                    val read = withTimeoutOrNull(READ_LIMIT_MS) { reading.await() }
                        ?: return@work failed("This font took too long to read. Check your connection and try again.")
                    val (imported, catalog) = read.getOrThrow()
                    choices = catalog
                    val face = target?.let { importedFace(imported, it) }
                    brought = imported
                    if (target == null) use(imported.first()) else useFace(target, face)
                } catch (e: CancellationException) { throw e }
                catch (_: FontTooLarge) { failed("Choose a font no larger than 32 MiB.") }
                catch (_: Exception) { failed("Velo couldn't read this font. Choose a TTF, OTF, or TTC file.") }
            }
        }
    }

    fun delete(font: TerminalFont) {
        scope.launch {
            work {
                error = null
                val digest = importDigest(font.id)
                if (host.deleteImportedFont(font)) choices = choices.filterNot { importDigest(it.id) == digest }
                else failed("Velo couldn't delete ${font.label}.")
            }
        }
    }

    fun use(font: TerminalFont) {
        if (font.id == host.settings.font.id) return
        host.settings.saveFont(font)
        host.pushFont()
    }

    fun useFace(target: FontSlot, face: TerminalFace?) {
        if (face != null && face.id == host.settings.styleFaces[target]?.id) return
        host.settings.saveFace(target, face)
        host.pushFont()
    }

    private fun failed(why: String) { error = why; untold = true }

    /** The page says the [error] where it is seen. */
    fun told() { untold = false }

    /** The page shows what an import [brought]. */
    fun shown() { brought = null }

    /** The page that said the [error] is left. */
    fun left() { error = null }
}

@Composable
private fun FontChoice(font: TerminalFont, enabled: Boolean, remove: ((TerminalFont) -> Unit)?, choice: @Composable () -> Unit) {
    if (remove == null || importDigest(font.id) == null) return choice()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { choice() }
        RowIconButton(Icons.Default.Delete, "Delete ${font.label}", { remove(font) }, enabled = enabled)
    }
}

/**
 * The Terminal font page of the settings (canvas SetFont block): search, the monospaced/all
 * filter, a sample of the chosen font, importing one, and the fonts by group. A tapped font is the
 * terminal's font at once, as every other setting of the sheet is; the sheet's Back returns to
 * Appearance. [top] goes over the page (its title beside the categories).
 */
@Composable
internal fun TerminalFontSettings(host: SettingsHost, modifier: Modifier = Modifier, top: @Composable () -> Unit = {}) {
    val settings = host.settings
    val space = VeloTheme.space
    val c = VeloTheme.surface
    val session = LocalSettingsSession.current
    val pageScope = rememberCoroutineScope()
    val work = session?.slot(FontWorkSlot) { FontWork(host, session.scope) } ?: remember(host) { FontWork(host, pageScope) }
    val choices = work.choices
    val loading = work.loading
    // The application's: a shared face set keeps the manager it was made with, never the activity's.
    val assets = LocalContext.current.applicationContext.assets
    // A null slot edits the normal family; all other slots pick a single physical face.
    var slot by rememberSaveable { mutableStateOf<FontSlot?>(null) }
    var all by rememberSaveable { mutableStateOf(!settings.font.fixedPitch) }
    var query by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    var removing by retain { mutableStateOf<TerminalFont?>(null) }
    val remove: ((TerminalFont) -> Unit)? = if (host.fontStore == null) null else { font -> removing = font }
    removing?.let { font ->
        val digest = importDigest(font.id)
        val families = choices.filter { importDigest(it.id) == digest }
        VeloDialog("Delete imported font?", { removing = null }, "Delete", {
            removing = null
            work.delete(font)
        }, text = "Delete ${families.joinToString { it.label }} and all styles in this file from Velo? " +
            "An active font returns to JetBrains Mono and affected styles to Automatic.", destructive = true, focusCancel = true)
    }
    LaunchedEffect(work) { work.load() }
    // Why a font was not brought or deleted is said at the list's top, until the page is left.
    LaunchedEffect(work.untold) { if (work.untold) { list.scrollToItem(0); work.told() } }
    RetainedEffect(work) { onRetire { work.left() } }
    LaunchedEffect(work.brought) {
        val brought = work.brought ?: return@LaunchedEffect
        query = ""
        all = brought.any { !it.fixedPitch }
        work.shown()
    }
    val selected = settings.font
    val renderer = remember(assets) { lazy { GlyphRasterizer(assets) } }
    // Each font's face, made once when its row first shows: a row draws its own name in it.
    val faces = remember(renderer) { mutableStateMapOf<String, FontFamily>() }
    suspend fun faceOf(font: TerminalFont): FontFamily = faces[font.id] ?: offMain(host.io) {
        val rasterizer = renderer.value
        FontFamily(synchronized(rasterizer) { rasterizer.regularFaceOf(font) })
    }.also { faces[font.id] = it }
    val preview by key(selected.id) {
        produceState<Result<FontFamily>?>(null) { value = runCatching { faceOf(selected) } }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) work.bring(uri, slot)
    }
    val visibleFonts = remember(choices, all) { if (all) choices else choices.filter { it.fixedPitch } }
    val editingFamily = slot == null
    val matches = remember(visibleFonts, editingFamily, query) {
        if (editingFamily) visibleFonts.filter { it.label.contains(query.trim(), ignoreCase = true) } else emptyList()
    }
    val groups = remember(matches) { fontGroups(matches) }
    val catalogFaces = remember(visibleFonts, editingFamily) {
        if (editingFamily) emptyList() else visibleFonts.flatMap { it.faceChoices() }
    }
    val styleChoices = remember(catalogFaces, query) {
        if (query.isBlank()) catalogFaces else catalogFaces.filter { it.label.contains(query.trim(), ignoreCase = true) }
    }
    val groupInset = space.s4
    // One scroll owner: with the IME up there may not be height left over for a nested list.
    // Keep import above the results so it is reachable even with hundreds of installed fonts.
    // The title stays over the list; the list is as tall as its fonts, at most the rest of the page.
    Column(modifier.windowInsetsPadding(WindowInsets.screenIme)) {
    top()
    // A search for the Font page shows it from its top ([PageTopEffect]).
    PageTopEffect { list.scrollToItem(0) }
    // A find of Text style, whose menu is the list's first item: the item is brought back first, so the menu is
    // drawn and takes the ask however far the list was scrolled.
    val shown = LocalShownSetting.current
    LaunchedEffect(shown) {
        if (shown?.pendingTag == "font-slot" || shown?.pendingTag == "font-import-button") list.scrollToItem(0)
    }
    LazyColumn(Modifier.weight(1f, fill = false).testTag("font-picker-content"), state = list, contentPadding = PaddingValues(bottom = space.s24)) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = space.s8), verticalArrangement = Arrangement.spacedBy(space.s12)) {
                GroupCard {
                    SettingMenuRow("Text style", "font-slot", listOf(null) + FontSlot.entries, slot, { it?.label ?: "Normal" }, enabled = !loading) {
                        slot = it
                        query = ""
                        all = !(if (it == null) settings.font else settings.styleFaces[it]?.family ?: settings.font).fixedPitch
                    }
                }
                SearchField(query, { query = it }, Modifier.fillMaxWidth().testTag("font-search"), placeholder = "Search fonts", compactHint = "Search",
                    inputModifier = Modifier.testTag("font-search-input"))
                VeloSegmented(listOf(false, true), all, { if (it) "All fonts" else "Monospaced" }, Modifier.fillMaxWidth().testTag("font-filter"),
                    optionTag = { if (it) "font-filter-all" else "font-filter-monospaced" }, stretch = true, onPick = { all = it })
                if (slot == null) FontSample(selected, preview, fontSizeValue(settings.fontSize))
                else Text("${slot?.label}: ${settings.styleFaces[slot]?.label ?: "Automatic"}", style = VeloTheme.type.value, color = c.text)
                VeloButton(ImportFont, { importer.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().shownSetting("font-import-button"), enabled = !loading,
                    icon = rememberVectorPainter(Icons.Default.Upload), tag = "font-import-button")
                work.error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.dangerText) }
            }
        }
        val target = slot
        if (target != null) {
            val current = settings.styleFaces[target]?.id
            item {
                SelectMenuItem("Automatic", current == null, { work.useFace(target, null) }, enabled = !loading,
                    note = "Follow the normal font")
            }
            if (!loading && styleChoices.isEmpty()) item { Text("No matching faces", color = c.secondary) }
            items(styleChoices, key = { it.id }) { face ->
                FontChoice(face.family, !loading, remove) {
                    SelectMenuItem(face.label, current == face.id, { work.useFace(target, face) }, enabled = !loading,
                        note = fontGroup(face.family).title)
                }
            }
            return@LazyColumn
        }
        if (matches.isEmpty()) item {
            Text(if (loading) "Loading fonts…" else "No matching fonts", Modifier.padding(top = space.s12), color = c.secondary)
        }
        for ((group, fonts) in groups) {
            item(key = "header:${group.id}") {
                GroupHeader(group.title, Modifier.testTag("font-group-${group.id}-header"))
            }
            // A group shares one background; a long one is drawn a few rows at a time, its top on the first, its bottom on the last.
            val chunks = fonts.chunked(ROWS_PER_ITEM)
            chunks.forEachIndexed { index, chunk ->
                item(key = "${group.id}:$index") {
                    val first = index == 0
                    val last = index == chunks.lastIndex
                    Column(
                        Modifier.fillMaxWidth()
                            .then(if (chunks.size == 1) Modifier.testTag("font-group-${group.id}") else Modifier)
                            .groupSurface(first, last)
                            .padding(start = groupInset, end = groupInset, top = if (first) groupInset else 0.dp, bottom = if (last) groupInset else 0.dp)
                            .selectableGroup(),
                    ) {
                        for (font in chunk) {
                            val face by produceState(faces[font.id], font.id) { value = runCatching { faceOf(font) }.getOrNull() }
                            FontChoice(font, !loading, remove) {
                                FontRow(font, face, checked = selected.id == font.id, enabled = !loading) { work.use(font) }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/** The chosen font's sample, on the terminal's black: a sample in the font, and what it is at which size. */
@Composable
private fun FontSample(font: TerminalFont, preview: Result<FontFamily>?, size: String) {
    val c = VeloPalettes.dark.sheet // The sample stays on terminal black.
    val shape = rounded(VeloTheme.radii.group)
    Column(
        Modifier.fillMaxWidth().testTag("font-sample").clip(shape).background(VeloPalettes.dark.backdrop.surface)
            .padding(VeloTheme.space.s16),
        verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s6),
    ) {
        val face = preview?.getOrNull()
        if (preview == null) {
            Text("Loading preview…", style = VeloTheme.type.caption, color = c.secondary)
        } else if (face == null) {
            Text("Velo couldn't load the preview of ${font.label}.", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = VeloTheme.type.caption, color = c.dangerText)
        } else {
            Text("Aa 0O 1Il  ->  {code}", Modifier.fillMaxWidth().testTag("font-sample-text"), style = textAt(17f).copy(fontFamily = face),
                color = c.text)
            Text("${font.label} · terminal size $size", Modifier.fillMaxWidth().testTag("font-sample-caption"), style = VeloTheme.type.caption, color = c.secondary)
        }
    }
}

/** A font's row: its name drawn in its own face, what it is under it, and a check on the chosen one. */
@Composable
private fun FontRow(font: TerminalFont, face: FontFamily?, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = VeloTheme.surface
    val id = fontTagId(font.label)
    val note = fontNote(font)
    val shape = rounded(VeloTheme.radii.small)
    Row(
        Modifier.fillMaxWidth().testTag("font-row-$id").heightIn(min = VeloTheme.medium(52.dp).coerceAtLeast(MinTouch)).clip(shape)
            .background(if (checked) c.glass else Color.Transparent).choiceFocus(shape)
            .selectable(checked, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = VeloTheme.space.s12, vertical = VeloTheme.space.s6),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VeloTheme.space.s12),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(VeloTheme.sizes.hairline)) {
            Text(font.label, Modifier.fillMaxWidth().testTag("font-name-$id"), style = VeloTheme.type.body.copy(fontFamily = face),
                color = if (enabled) c.text else c.disabled, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (note != null) Text(note, Modifier.fillMaxWidth().testTag("font-note-$id"), style = textAt(12f), color = c.secondary)
        }
        if (checked) Icon(Icons.Default.Check, null, Modifier.testTag("font-check-$id").size(VeloTheme.space.s20), tint = c.accent)
        else Spacer(Modifier.size(VeloTheme.space.s20))
    }
}
