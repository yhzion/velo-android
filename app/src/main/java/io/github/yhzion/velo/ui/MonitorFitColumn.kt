package io.github.yhzion.velo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp

/** Counts complete rows, including the gaps between them. All dimensions are measured pixels. */
internal fun fittingMonitorRows(available: Int, rowHeight: Int, gap: Int, count: Int): Int {
    if (count <= 0 || rowHeight <= 0 || available < rowHeight) return 0
    return minOf(count.toLong(), 1L + (available - rowHeight) / (rowHeight.toLong() + gap)).toInt()
}

private enum class MonitorSlot { Header, Sample, Notices }
private data class OverflowSlot(val visible: Int)

@Composable
internal fun MonitorFitColumn(
    viewportHeight: Dp,
    rowCount: Int,
    gap: Dp,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    sampleRow: @Composable () -> Unit,
    row: @Composable (Int) -> Unit,
    overflow: @Composable (Int) -> Unit,
    notices: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val width = constraints.maxWidth
        val loose = Constraints.fixedWidth(width)
        val space = gap.roundToPx()
        fun measure(slot: Any, bounds: Constraints = loose, content: @Composable () -> Unit) =
            subcompose(slot) { Column { content() } }.single().measure(bounds)

        val heading = measure(MonitorSlot.Header, content = header)
        val notes = measure(MonitorSlot.Notices, content = notices)
        val notesGap = if (rowCount > 0 && notes.height > 0) space else 0
        val available = viewportHeight.roundToPx() - heading.height - notes.height - notesGap
        val rowHeight = if (rowCount > 0) measure(MonitorSlot.Sample, content = sampleRow).height else 0
        val initial = fittingMonitorRows(available, rowHeight, space, rowCount)
        var visible = initial
        val more = if (initial < rowCount) {
            val button = measure(OverflowSlot(initial)) { overflow(initial) }
            visible = fittingMonitorRows(available - button.height - space, rowHeight, space, rowCount)
            if (visible == initial) button else measure(OverflowSlot(visible)) { overflow(visible) }
        } else null
        val rowBounds = Constraints.fixed(width, rowHeight)
        val rows = List(visible) { index -> measure(index, rowBounds) { row(index) } }
        val rowArea = visible * rowHeight + (visible - 1).coerceAtLeast(0) * space
        val moreGap = if (more != null && visible > 0) space else 0
        val moreY = heading.height + rowArea + moreGap
        val notesY = moreY + (more?.height ?: 0) + notesGap
        val height = (notesY + notes.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            heading.placeRelative(0, 0)
            rows.forEachIndexed { index, item ->
                item.placeRelative(0, heading.height + index * (rowHeight + space))
            }
            more?.placeRelative(0, moreY)
            notes.placeRelative(0, notesY)
        }
    }
}
