package io.github.yhzion.velo.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import io.github.yhzion.velo.ui.theme.VeloTheme
import kotlinx.coroutines.delay

/**
 * The offline mark drawn at the end of a disconnected tab's row or caption. A screen reader hears
 * [description]; null is for a row whose second line says it.
 */
@Composable
internal fun OfflineMark(markHeight: Dp = VeloTheme.sizes.statusIcon, description: String? = TabIndicator.Offline.description) {
    Icon(Icons.Default.CloudOff, description, Modifier.size(markHeight), tint = VeloTheme.surface.secondary)
}

/** How often the working dots' phase is read, in ms: about fifteen times a second. The crossfade between two dots takes [DotIntervalMs], 220 ms, so it has about three steps. */
internal const val DotStepMs = 66

/** The working dots' phase at [uptimeMs] of the clock: 0 to 3 over a cycle of three [DotIntervalMs], the dot the wave is on. */
internal fun dotPhase(uptimeMs: Long): Float = (uptimeMs % (3L * DotIntervalMs)).toFloat() / DotIntervalMs

/**
 * The working mark as the Sidebar and Pane boards draw it: three dots [dot] across, [gap] apart, in
 * the accent, lit one after another. A screen reader hears [description] once for all three; null
 * is for a row whose second line says it.
 *
 * The phase is read every [DotStepMs], not on every frame. The renderer draws the whole window
 * again for each frame, whatever changed, so at the display's rate the dots kept a core busy on a
 * still screen (`docs/perf.md`, "the working dots"). A timer, not the frame clock: the frame clock
 * wakes the main thread on every vsync, for a frame it then does not draw.
 */
@Composable
internal fun WorkingDots(dot: Dp, gap: Dp, modifier: Modifier = Modifier, description: String? = TabIndicator.Working.description) {
    val accent = VeloTheme.surface.accent
    val phase by produceState(0f) {
        while (true) {
            value = dotPhase(SystemClock.uptimeMillis())
            delay(DotStepMs.toLong())
        }
    }
    Canvas(modifier.size(dot * 3 + gap * 2, dot).clearAndSetSemantics { if (description != null) contentDescription = description }) {
        val radius = size.height / 2
        val step = (size.width - size.height) / 2
        repeat(3) { index -> drawCircle(accent.copy(alpha = workingDotAlpha(phase, index)), radius, Offset(radius + index * step, center.y)) }
    }
}
