package io.github.yhzion.velo.ui

import android.provider.Settings as SystemSettings
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.AppController
import io.github.yhzion.velo.ui.theme.VeloSlider
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Offered by the activity to the workspace rail and the command palette. */
internal val LocalOpenProjectMonitor = staticCompositionLocalOf<(() -> Unit)?> { null }

private const val MinBrightness = 0.05f
private const val Guide = "Swipe up to brighten or down to dim. Open Controls for the slider."
private val Muted = Color(0xffb5c0bd)
private val Accent = Color(0xffa6e4d0)

@Composable
internal fun ProjectMonitor(app: AppController, window: Window, onOpenDestination: (MonitorDestination) -> Unit, close: () -> Unit) {
    val connections = app.saved.mapNotNull(app::connectionOf)
    for (connection in connections) key(connection) {
        DisposableEffect(connection) {
            connection.op("monitorOverview", "enabled" to true)
            onDispose { connection.op("monitorOverview", "enabled" to false) }
        }
    }
    // snapshotFlow coalesces changes while its collector pauses. An idle monitor never polls.
    val overview by produceState(remember(app) { MonitorOverview(monitorHosts(app)) }, app) {
        snapshotFlow { monitorHosts(app) }.collect { hosts ->
            value = MonitorOverview(hosts)
            delay(750)
        }
    }
    var controls by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(!app.settings.monitorGuideSeen) }
    var brightness by rememberSaveable { mutableFloatStateOf(-1f) }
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
    LaunchedEffect(feedback, brightness) {
        if (feedback) {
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
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                MonitorOverviewContent(overview = overview, onOpenDestination = onOpenDestination, onShowControls = {
                    guide = false
                    feedback = false
                    controls = true
                }, onBrightnessDrag = { delta ->
                    guide = false
                    feedback = true
                    applyLevel(level() + delta)
                }, modifier = Modifier.weight(1f))
                if (guide || feedback) {
                    Text(if (guide) Guide else "Brightness ${(level() * 100).roundToInt()}%",
                        color = Muted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(8.dp))
                }
            }
        }
    }
}
