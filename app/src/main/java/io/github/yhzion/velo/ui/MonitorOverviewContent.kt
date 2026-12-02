package io.github.yhzion.velo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.R
import io.github.yhzion.velo.ui.theme.BrowserLines
import java.text.DateFormat
import java.util.Date

private val secondary = Color(0xffb2bcb9)
private val quiet = Color(0xff9eaba8)
private val mint = Color(0xffa6e4d0)
private val amber = Color(0xfff5cc83)
private val coral = Color(0xffffaaa7)

private fun units(count: Int, unit: String) = "$count $unit" + if (count == 1) "" else "s"

private val MonitorState.tint get() = when (this) {
    MonitorState.Approval, MonitorState.Question, MonitorState.Input -> amber
    MonitorState.Failed -> coral
    MonitorState.Working -> mint
    else -> secondary
}

@Composable
internal fun MonitorOverviewContent(overview: MonitorOverview, onShowControls: () -> Unit,
    onBrightnessDrag: (Float) -> Unit, onOpenDestination: (MonitorDestination) -> Unit, modifier: Modifier = Modifier) {
    var details by rememberSaveable { mutableStateOf(false) }
    if (details) {
        BackHandler { details = false }
        TaskDirectory(overview, { details = false }, onOpenDestination, modifier)
        return
    }
    val brighten by rememberUpdatedState(onBrightnessDrag)
    val brightnessGesture = Modifier.pointerInput(Unit) {
        detectVerticalDragGestures { change, distance ->
            change.consume()
            brighten(-distance / (size.height * 0.7f).coerceAtLeast(1f))
        }
    }
    BoxWithConstraints(modifier.fillMaxSize().then(brightnessGesture), contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 480.dp
        val gap = if (compact) 5.dp else 16.dp
        val ordered = overview.ordered
        BoxWithConstraints(Modifier.widthIn(max = 760.dp).fillMaxWidth()
            .padding(horizontal = if (compact) 16.dp else 22.dp, vertical = gap)) {
            MonitorFitColumn(viewportHeight = maxHeight, rowCount = ordered.size, gap = gap,
                header = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val connected = overview.hosts.count { it.online }
                            Text("$connected of ${units(overview.hosts.size, "remote")} online", Modifier.weight(1f),
                                color = secondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = onShowControls) { Text("Controls", color = secondary) }
                            TextButton(onClick = { details = true }) { Text("All tasks", color = mint) }
                        }
                        Spacer(Modifier.height(gap))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Image(painterResource(if (overview.attention) R.drawable.monitor_waiting else R.drawable.monitor_working),
                                contentDescription = null, modifier = Modifier.size(if (compact) 42.dp else 56.dp))
                            Column {
                                Text(overview.headline, color = ordered.firstOrNull()?.status?.tint ?: Color.White,
                                    fontSize = if (compact) 23.sp else 28.sp, lineHeight = if (compact) 28.sp else 34.sp,
                                    fontWeight = FontWeight.Medium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val live = overview.hosts.filter { it.online }
                                Text("${units(live.sumOf { it.sessions }, "session")} · ${units(live.sumOf { it.tabs }, "known tab")} · ${units(ordered.size, "report")}",
                                    color = secondary, fontSize = 14.sp, lineHeight = 19.sp, minLines = if (compact) 1 else 2, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        val counts = MonitorState.entries.mapNotNull { state -> overview.counts[state]?.let { "$it ${state.label.lowercase()}" } }
                        Text(counts.joinToString("   ·   ").ifEmpty { "No current reports" }, color = secondary,
                            fontSize = 14.sp, lineHeight = 19.sp, minLines = if (compact) 1 else 2, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(gap))
                    }
                },
                sampleRow = { AmbientTaskRow("Remote", "Task", secondary, "Tab", "Open tab", null, null) },
                row = { index ->
                    val task = ordered[index]
                    val destination = task.destination()
                    key(destination, task.recordId) {
                        AmbientTaskRow("${task.status.label}  ·  ${task.hostName} / ${task.sessionName}", task.title,
                            task.status.tint, task.tabLabel, destination.actionLabel,
                            { onOpenDestination(destination) }, { onOpenDestination(task.tabDestination()) })
                    }
                },
                overflow = { visible -> MoreTasks(monitorMoreLabel(overview.counts, ordered, visible)) { details = true } },
                notices = {
                    Column {
                        val missing = overview.hosts.filter { it.online }.sumOf { it.unknownSessions }
                        val offline = overview.hosts.filterNot { it.online }.take(1)
                        if (missing > 0) Text("Tab information unavailable for ${units(missing, "session")}", color = quiet, fontSize = 13.sp)
                        for (host in offline) {
                            Text("${host.name} · ${lastSeen(host)}", color = quiet, fontSize = 13.sp)
                        }
                    }
                })
        }
    }
}

// Use the same line boxes for the measurement sample and the displayed reports.
private val AmbientOrigin = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, lineHeightStyle = BrowserLines)
private val AmbientTitle = TextStyle(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium,
    lineHeightStyle = BrowserLines)
private val MoreLabel = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, lineHeightStyle = BrowserLines)

private val MonitorTask.tabLabel get() = tabName.ifBlank { "Tab " + tabId.substringAfter(':').takeLast(8) }

private val MonitorDestination.actionLabel get() = if (paneId == null) "Open tab" else "Open pane"

private fun Modifier.openTask(label: String, action: (() -> Unit)?): Modifier =
    if (action == null) this else clickable(onClickLabel = label, role = Role.Button, onClick = action)

@Composable
private fun AmbientTaskRow(origin: String, title: String, tint: Color, tab: String,
    actionLabel: String, open: (() -> Unit)?, openTab: (() -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tabWidth = (maxWidth * .33f).coerceIn(48.dp, 160.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp).openTask(actionLabel, open)) {
                Text(origin, color = tint, style = LocalTextStyle.current.merge(AmbientOrigin), maxLines = 1,
                    softWrap = false, overflow = TextOverflow.Ellipsis)
                Text(title, color = Color.White, style = LocalTextStyle.current.merge(AmbientTitle),
                    minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            TabTarget(tab, openTab, Modifier.widthIn(max = tabWidth))
        }
    }
}

@Composable
private fun TabTarget(label: String, open: (() -> Unit)?, modifier: Modifier = Modifier) {
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).openTask("Open tab", open)
        .padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = mint, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MoreTasks(label: String, open: () -> Unit) {
    TextButton(onClick = open) {
        Text(label, color = mint, style = LocalTextStyle.current.merge(MoreLabel))
    }
}

private fun lastSeen(host: MonitorHost): String = host.lastSeen?.let {
    "Offline · last seen " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
} ?: "Offline · no previous observation"

@Composable
private fun TaskEntry(task: MonitorTask, previous: String?, open: (MonitorDestination) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        val destination = task.destination()
        val action: (() -> Unit)? = if (previous == null) ({ open(destination) }) else null
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).openTask(destination.actionLabel, action)) {
            Text("${task.status.label}  ·  ${task.hostName} / ${task.sessionName}",
                color = if (previous == null) task.status.tint else quiet, fontSize = 13.sp, lineHeight = 18.sp)
            Text(task.title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 19.sp, lineHeight = 24.sp)
            task.detail?.let { Text(it, color = secondary, fontSize = 15.sp, lineHeight = 20.sp) }
            if (task.paneId.isNotEmpty()) {
                val pane = task.paneId.substringAfter(':').takeLast(8)
                val source = if (task.recordId.isEmpty()) "Pane $pane" else "Pane $pane · Report ${task.recordId}"
                Text(source, color = quiet, fontSize = 13.sp)
            }
        }
        if (previous == null) TabTarget(task.tabLabel, { open(task.tabDestination()) })
        else {
            Text(task.tabLabel, color = quiet, fontSize = 13.sp)
            Text(previous, color = quiet, fontSize = 13.sp)
        }
    }
}

@Composable
private fun TaskDirectory(overview: MonitorOverview, back: () -> Unit, open: (MonitorDestination) -> Unit, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    var hostId by rememberSaveable { mutableStateOf<String?>(null) }
    var state by rememberSaveable { mutableStateOf<String?>(null) }
    val hosts = overview.hosts.associateBy { it.id }
    val selectedHost = hosts[hostId]
    val options = listOf(null to "All states", "pending" to "Needs input", "offline" to "Offline") +
        MonitorState.entries.map { it.name to it.label }
    val filtered = remember(overview, selectedHost?.id, state, query) {
        val historical = overview.hosts.filterNot { it.online }.flatMap { it.tasks }
        (overview.ordered + historical).filter { task ->
            (selectedHost == null || task.hostId == selectedHost.id) && when (state) {
                null -> true
                "pending" -> task.status in listOf(MonitorState.Question, MonitorState.Approval, MonitorState.Input)
                "offline" -> hosts[task.hostId]?.online == false
                else -> task.status.name == state
            } && (query.isBlank() || listOfNotNull(task.title, task.detail, task.hostName, task.sessionName, task.tabName,
                task.paneId, task.recordId, task.status.label).any { it.contains(query.trim(), ignoreCase = true) })
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(query, selectedHost?.id, state) { listState.scrollToItem(0) }
    // Keeping the filters in the scrolling content leaves them reachable with a large font or an open IME.
    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxWidth(), state = listState,
            contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "tools") {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("All tasks", Modifier.weight(1f), color = Color.White, fontSize = 23.sp)
                        TextButton(onClick = back) { Text("Back to monitor", color = mint) }
                    }
                    OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Search tasks") }, colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                            focusedLabelColor = mint, unfocusedLabelColor = secondary, cursorColor = mint))
                    Row {
                        Choice(selectedHost?.name ?: "All remotes", listOf(null to "All remotes") +
                            overview.hosts.map { it.id to it.name }, { hostId = it }, Modifier.weight(1f))
                        Choice(options.firstOrNull { it.first == state }?.second ?: "All states", options,
                            { state = it }, Modifier.weight(1f))
                    }
                    Text(units(filtered.size, "matching report"), color = secondary, fontSize = 14.sp)
                }
            }
            if (filtered.isEmpty()) item { Text("No matching task reports", color = secondary) }
            items(filtered, key = { listOf(it.hostId, it.sessionId, it.tabId, it.paneId, it.recordId).joinToString { id -> "${id.length}:$id" } }) {
                val host = hosts.getValue(it.hostId)
                TaskEntry(it, previous = if (host.online) null else lastSeen(host), open = open)
            }
            if (state == null || state == "offline") {
                items(overview.hosts.filter { !it.online && it.tasks.isEmpty() && (selectedHost == null || it.id == selectedHost.id) &&
                    it.name.contains(query.trim(), true) }) { Text("${it.name} · ${lastSeen(it)}", color = secondary) }
            }
        }
    }
}

@Composable
private fun Choice(label: String, choices: List<Pair<String?, String>>, pick: (String?) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { open = true }) { Text(label, color = mint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; pick(id) }) }
        }
    }
}
