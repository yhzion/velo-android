package io.github.yhzion.velo.ui

import android.provider.Settings as SystemSettings
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.R
import io.github.yhzion.velo.ui.theme.VeloSlider
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Offered by the activity to the appearance page and the command palette. */
internal val LocalOpenProjectMonitor = staticCompositionLocalOf<(() -> Unit)?> { null }

private const val MinBrightness = 0.05f
private const val Guide = "Swipe up to brighten, down to dim. Tap the screen for controls."
private val Muted = Color(0xffb5c0bd)
private val Accent = Color(0xffa6e4d0)

internal data class MonitorReading(val project: String, val status: String, val attention: Boolean = false)

internal fun monitorReading(app: AppController): MonitorReading {
    val conn = app.active ?: return MonitorReading("Project monitor", "No remote selected")
    val remote = app.activeRemote
    val state = conn.state
    val project = state.sessions.firstOrNull { it.id == state.session }?.label?.ifBlank { null }
        ?: remote?.label?.ifBlank { null } ?: state.server.ifBlank { "Project monitor" }
    if (!conn.connected) return MonitorReading(project, "Status unavailable", attention = true)

    val rows = sessionGroups(state, true, emptySet(), false, "").firstOrNull { it.id == state.session }?.rows.orEmpty()
    return monitorReading(project, rows) { conn.activityReadState.activity(it, true) }
}

/** Count tabs, like Activity. Bring the first state needing intervention to the front. */
internal fun monitorReading(project: String, rows: List<TabRow>, activity: (TabRow) -> TabActivity): MonitorReading {
    val reports = rows.mapNotNull { row ->
        val drawn = activity(row)
        activityPriority(row, drawn)?.let { it to (drawn.indicator ?: row.indicator) }
    }
    val priority = reports.minOfOrNull { it.first } ?: return MonitorReading(project, "No reported activity")
    val entries = reports.filter { it.first == priority }
    val count = entries.size
    val noun = if (count == 1) "tab" else "tabs"
    val status = when (priority) {
        ActivityPriority.Blocked -> {
            val waiting = when {
                entries.all { it.second == TabIndicator.Permission } -> "waiting for approval"
                entries.all { it.second == TabIndicator.Question } -> "waiting for an answer"
                else -> "waiting for input"
            }
            "$count $noun $waiting"
        }
        ActivityPriority.Failed -> "$count $noun failed"
        ActivityPriority.Working -> "$count $noun working"
        ActivityPriority.Done -> "$count $noun finished"
    }
    return MonitorReading(project, status, priority == ActivityPriority.Blocked || priority == ActivityPriority.Failed)
}

@Composable
internal fun ProjectMonitor(app: AppController, window: Window, close: () -> Unit) {
    val reading by remember(app) { derivedStateOf { monitorReading(app) } }
    var controls by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(!app.settings.monitorGuideSeen) }
    var brightness by rememberSaveable { mutableFloatStateOf(-1f) }
    var dragging by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf(false) }
    val original = remember(window) { window.attributes.screenBrightness }
    val accessibility = LocalAccessibilityManager.current

    fun level(): Float = when {
        brightness >= 0f -> brightness
        original >= 0f -> original
        else -> SystemSettings.System.getInt(window.context.contentResolver, SystemSettings.System.SCREEN_BRIGHTNESS, 128) / 255f
    }.coerceIn(MinBrightness, 1f)
    fun applyLevel(value: Float) { brightness = value.coerceIn(MinBrightness, 1f) }

    // Only this window changes. Restore its actual entry value, including Android's -1 (follow system).
    DisposableEffect(window) {
        onDispose { window.attributes = window.attributes.apply { screenBrightness = original } }
    }
    SideEffect {
        if (brightness >= 0f && window.attributes.screenBrightness != brightness)
            window.attributes = window.attributes.apply { screenBrightness = brightness }
    }
    LaunchedEffect(guide) {
        if (guide) {
            app.settings.monitorGuideSeen = true
            delay(accessibility?.calculateRecommendedTimeoutMillis(5000L, containsText = true) ?: 5000L)
            guide = false
        }
    }
    LaunchedEffect(feedback, dragging) {
        if (feedback && !dragging) {
            delay(1000)
            feedback = false
        }
    }
    BackHandler { if (controls) controls = false else close() }

    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        if (controls) {
            Column(Modifier.align(Alignment.Center).widthIn(max = 440.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Monitor brightness", color = Color.White, fontSize = 23.sp)
                Text(Guide, color = Muted, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 12.dp))
                Text("${(level() * 100).roundToInt()}%", color = Accent)
                VeloSlider(value = level(), onValueChange = ::applyLevel, valueRange = MinBrightness..1f,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Monitor brightness" })
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TextButton(onClick = close) { Text("Exit monitor", color = Muted) }
                    TextButton(onClick = { controls = false }) { Text("Done", color = Accent) }
                }
            }
        } else {
            Box(Modifier.fillMaxSize().clickable(onClickLabel = "Show monitor controls") {
                guide = false
                feedback = false
                controls = true
            }.pointerInput(window) {
                var current = 0f
                detectVerticalDragGestures(
                    onDragStart = { current = level(); guide = false; dragging = true; feedback = true },
                    onDragEnd = { dragging = false }, onDragCancel = { dragging = false },
                ) { change, dy ->
                    change.consume()
                    current = (current - dy / (size.height * 0.7f).coerceAtLeast(1f)).coerceIn(MinBrightness, 1f)
                    applyLevel(current)
                }
            }) {
                Column(Modifier.align(Alignment.Center).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(painterResource(if (reading.attention) R.drawable.monitor_waiting else R.drawable.monitor_working),
                        contentDescription = null, modifier = Modifier.size(80.dp))
                    Text(reading.project, color = Muted, fontSize = 18.sp, maxLines = 2, textAlign = TextAlign.Center,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(reading.status, color = if (reading.attention) Accent else Color.White, fontSize = 30.sp,
                        lineHeight = 36.sp, textAlign = TextAlign.Center)
                }
                if (guide || feedback) {
                    Text(if (guide) Guide else "Brightness ${(level() * 100).roundToInt()}%",
                        color = Muted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp))
                }
            }
        }
    }
}
