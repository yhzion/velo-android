package io.github.yhzion.velo.ui

import java.util.Locale

/**
 * Formats the overflow status label for live reports beyond the first [visible] rows of [ordered].
 *
 * Starts from the aggregate [counts] and subtracts only the visible prefix of [ordered], avoiding
 * traversal of hidden tasks. Returns an empty string when every live report is already visible.
 */
internal fun monitorMoreLabel(
    counts: Map<MonitorState, Int>,
    ordered: List<MonitorTask>,
    visible: Int,
): String {
    val shown = visible.coerceAtLeast(0)
    if (shown >= ordered.size) return ""
    val hidden = ordered.size - shown

    val remaining = IntArray(MonitorState.entries.size)
    for ((state, count) in counts) {
        if (count > 0) remaining[state.ordinal] = count
    }
    for (i in 0 until shown) {
        remaining[ordered[i].status.ordinal]--
    }

    return buildString {
        append("View ").append(hidden).append(" more")
        for (state in MonitorState.entries) {
            val count = remaining[state.ordinal]
            if (count > 0) {
                append(" · ").append(count).append(' ').append(state.label.lowercase(Locale.ROOT))
            }
        }
    }
}
