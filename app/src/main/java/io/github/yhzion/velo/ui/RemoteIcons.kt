package io.github.yhzion.velo.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.yhzion.velo.R
import io.github.yhzion.velo.RemoteIconNative
import io.github.yhzion.velo.ui.theme.Feel
import io.github.yhzion.velo.ui.theme.VeloDialog
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.rememberFeel
import io.github.yhzion.velo.ui.theme.rounded
import io.github.yhzion.velo.ui.theme.textAt

// The icons a saved remote and This Device can show (#318, Icons and SbIconPicker boards): the core's rules
// (`native/src/sidebar/RemoteIcon.zig`) say which there are and what a saved value means; here an id becomes its drawable.

/** An icon of the set: the [id] the app stores and the [label] the picker shows. */
data class RemoteIconChoice(val id: String, val label: String)

/** A cell's place in the icon grid, from 0, which a screen reader says ("row 2, column 3"). */
data class IconPlace(val row: Int, val column: Int)

/**
 * The icon grid at a number of columns: its [rows], the [places] of the icons in the picker's order, and the [columns] it
 * has (no more than there are icons).
 */
data class IconGrid(val rows: Int, val places: List<IconPlace>, val columns: Int)

/**
 * The icon rules. The app's are the core's ([NativeRemoteIconRules]); a JVM test, which cannot load the core, passes
 * one that gives the answers it chose.
 */
interface RemoteIconRules {
    /** Every icon, in the picker's order (four columns, three rows). */
    val icons: List<RemoteIconChoice>
    /** The icon the saved [value] names: an empty or unknown one is the laptop, or the phone [forDevice]. */
    fun parse(value: String, forDevice: Boolean): RemoteIconChoice
    /** The grid of [icons] with [columns] cells to a row: rows fill from the start, a last row may be short. */
    fun grid(columns: Int): IconGrid
}

/** The core's icon rules ([RemoteIconNative]). The list is read once. */
object NativeRemoteIconRules : RemoteIconRules {
    override val icons: List<RemoteIconChoice> by lazy {
        List(RemoteIconNative.count()) { RemoteIconChoice(RemoteIconNative.id(it), RemoteIconNative.label(it)) }
    }
    override fun parse(value: String, forDevice: Boolean): RemoteIconChoice =
        icons.getOrElse(RemoteIconNative.parse(value, forDevice)) { icons.first() }
    override fun grid(columns: Int): IconGrid = IconGrid(RemoteIconNative.gridRows(columns),
        List(icons.size) { IconPlace(RemoteIconNative.gridRow(it, columns), RemoteIconNative.gridColumn(it, columns)) },
        RemoteIconNative.gridColumns(columns))
}

/**
 * The icon rules the rows and the dialog read: the core's in the app. A JVM test that draws a remote row, the This Device
 * row, the Remotes page or This Device's screen gives its own ([FakeRemoteIconRules] in the tests).
 */
val LocalRemoteIconRules = staticCompositionLocalOf<RemoteIconRules> { NativeRemoteIconRules }

/**
 * The drawable of the icon a saved [value] names ([RemoteIconRules.parse], so none chosen yet is the laptop, or the phone
 * [forDevice]).
 */
@Composable
@DrawableRes
fun remoteIconDrawable(value: String, forDevice: Boolean): Int {
    val rules = LocalRemoteIconRules.current
    // Asked again only when the value changes: the sidebar redraws its rows at every change of a connection.
    return remember(rules, value, forDevice) { remoteIconDrawableOf(rules.parse(value, forDevice).id) }
}

/** The drawable of the icon [id] of the set (`res/drawable/ic_remote_<id>.xml`); an id the rules gave always has one. */
@DrawableRes
fun remoteIconDrawableOf(id: String): Int = when (id) {
    "laptop" -> R.drawable.ic_remote_laptop
    "desktop" -> R.drawable.ic_remote_desktop
    "mini" -> R.drawable.ic_remote_mini
    "tower" -> R.drawable.ic_remote_tower
    "phone" -> R.drawable.ic_remote_phone
    "tablet" -> R.drawable.ic_remote_tablet
    "server" -> R.drawable.ic_remote_server
    "storage" -> R.drawable.ic_remote_storage
    "board" -> R.drawable.ic_remote_board
    "container" -> R.drawable.ic_remote_container
    "cloud" -> R.drawable.ic_remote_cloud
    "globe" -> R.drawable.ic_remote_globe
    else -> R.drawable.ic_remote_laptop
}

/**
 * Picks the icon of [name]'s row (SbIconPicker board, remote-icon-dialog): "Icon for <name>", a grid of the [rules]'
 * icons in 4 columns, [current] chosen, then Cancel and Save. Save calls [onSave] with the chosen id at once
 * ([Feel.Confirm]); Cancel, Back and a tap beside it keep the old one. A screen reader hears the grid as a radio group
 * "Icon" of 3 rows and 4 columns, each cell a radio button named by its label at its row and column.
 */
@Composable
internal fun RemoteIconDialog(name: String, current: String, forDevice: Boolean, onSave: (String) -> Unit, onDismiss: () -> Unit,
                              rules: RemoteIconRules = LocalRemoteIconRules.current) {
    val icons = rules.icons
    var picked by rememberSaveable { mutableStateOf(rules.parse(current, forDevice).id) }
    val feel = rememberFeel()
    VeloDialog("Icon for $name", onDismiss, confirmText = "Save", onConfirm = {
        feel(Feel.Confirm)
        onSave(picked)
        onDismiss()
    }, modifier = Modifier.testTag("remote-icon-dialog"), tagPrefix = "remote-icon-dialog") {
        // The core places each icon at the columns drawn here; a screen reader hears the same rows and columns (#330).
        val grid = remember(rules, icons) { rules.grid(IconColumns) }
        val rows = remember(grid) { icons.indices.groupBy { grid.places[it].row }.toSortedMap().values.map { row -> row.sortedBy { grid.places[it].column } } }
        Column(Modifier.fillMaxWidth().testTag("remote-icon-grid").selectableGroup().semantics {
            contentDescription = "Icon"
            collectionInfo = CollectionInfo(rowCount = grid.rows, columnCount = grid.columns)
        }, verticalArrangement = Arrangement.spacedBy(VeloTheme.space.s12)) {
            // Each row is a semantics node of its own, so a cell's parent is its row, not the selectable group: Compose
            // would otherwise give every cell of the group a place of its own counting, over the core's.
            for ((r, row) in rows.withIndex()) Row(Modifier.fillMaxWidth().testTag("remote-icon-row-$r"),
                horizontalArrangement = Arrangement.SpaceBetween) {
                // A cell is 76 wide where a quarter of the row has room, narrower where it has not (Large on a phone,
                // a narrow window), so that the four columns stay inside the dialog and apart.
                for (index in row) {
                    val icon = icons[index]
                    IconCell(icon, grid.places[index], icon.id == picked, Modifier.weight(1f, fill = false)) { picked = icon.id }
                }
            }
        }
    }
}

/** The columns of the icon grid: the grid draws this many to a row, and says so to a screen reader. */
private const val IconColumns = 4

/**
 * One cell of the icon grid at its [place]: a 52 tile (radius 16) with the icon at 28, its label under it 6 apart, in a cell 76 wide.
 * Chosen, the tile is the accent's and the label SemiBold. A label wider than its cell, in a large font, ends in an
 * ellipsis rather than run into its neighbour's.
 */
@Composable
private fun IconCell(icon: RemoteIconChoice, place: IconPlace, selected: Boolean, modifier: Modifier, onPick: () -> Unit) {
    val c = VeloTheme.colors.overlay
    Column(modifier.width(m(76)).testTag("remote-icon-${icon.id}")
        .semantics { collectionItemInfo = CollectionItemInfo(rowIndex = place.row, rowSpan = 1, columnIndex = place.column, columnSpan = 1) }
        .selectable(selected, role = Role.RadioButton, onClick = onPick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(m(6))) {
        Box(Modifier.size(m(52)).clip(rounded(m(16))).background(if (selected) c.accent else c.glass).testTag("remote-icon-tile-${icon.id}"),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(remoteIconDrawableOf(icon.id)), null, Modifier.size(m(28)), tint = if (selected) c.onAccent else c.text)
        }
        Text(icon.label, Modifier.testTag("remote-icon-label-${icon.id}"), style = textAt(12.5f, if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = if (selected) c.text else c.secondary, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** A board's length at Medium, at the current size. */
@Composable
private fun m(value: Int): Dp = VeloTheme.medium(value.dp)
