package io.github.yhzion.velo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yhzion.velo.*
import io.github.yhzion.velo.PaneMenu as ActionMenu
import io.github.yhzion.velo.ui.theme.KeyCapColors
import kotlin.math.*

internal enum class DialRole(val label: String) {
    Next("Next action"), Scroll("Scroll terminal"), Tabs("Switch tabs"), Sessions("Switch sessions");
    fun key(number: Int) = "Dial.${name}.$number"
    companion object {
        fun of(key: String): DialRole? {
            if (!key.startsWith("Dial.")) return null
            val p = key.split('.')
            return entries.find { p.size == 3 && p[1] == it.name && (p[2].toIntOrNull() ?: 0) > 0 }
        }
        fun additions(keys: List<String>) = entries.map { role ->
            role.key(generateSequence(1) { it + 1 }.first { role.key(it) !in keys })
        }
    }
}

/** Existing KeyBar overflow stays scrollable. Only expose a partially visible default
 * dial when there is no other complete Next action inside the initial viewport. */
internal fun dialInitialReveal(cells: List<String?>, widths: List<Int>, viewport: Int): Int {
    if (widths.isEmpty()) return 0
    val edges = widths.runningFold(0, Int::plus)
    val columns = cells.indices.filter { cells[it]?.let(DialRole::of) == DialRole.Next }.map { it % widths.size }
    if (columns.any { edges[it + 1] <= viewport }) return 0
    val partial = columns.firstOrNull { edges[it] < viewport && edges[it + 1] > viewport } ?: return 0
    return edges[partial + 1] - viewport
}

internal data class DialItem(val title: String, val body: String, val target: String = "")

/** Only a reading position survives an explicit hand change. The old menu cannot confirm. */
internal data class DialBookmark(val dial: String, val menu: ActionMenu, val index: Int) {
    fun indexIn(fresh: ActionMenu): Int {
        if (menu.address != fresh.address) return 0
        val same = when {
            menu is ActionMenu.Terminal && fresh is ActionMenu.Terminal ->
                menu.preview.remote == fresh.preview.remote && menu.preview.screen == fresh.preview.screen
            menu is ActionMenu.Provider && fresh is ActionMenu.Provider ->
                menu::class == fresh::class && menu.connection === fresh.connection &&
                    menu.stamp == fresh.stamp && menu.token == fresh.token
            else -> false
        }
        val selected = menu.options.getOrNull(index) ?: return 0
        return if (same) fresh.options.indexOf(selected).coerceAtLeast(0) else 0
    }
}

internal val LocalDialPanes = staticCompositionLocalOf<ActionDialState?> { null }

internal class ActionDialState(val app: AppController, val conn: HostConnection) {
    val caps = mutableStateMapOf<String, Rect>()
    val paneBounds = mutableStateMapOf<String, Rect>()
    var column by mutableStateOf(Rect.Zero)
    var terminal by mutableStateOf(Rect.Zero)
    var bubble by mutableStateOf(Rect.Zero)
    var key by mutableStateOf<String?>(null)
    var held by mutableStateOf<String?>(null)
    var index by mutableIntStateOf(0)
    var items by mutableStateOf(emptyList<DialItem>())
    var availability by mutableStateOf<DialAvailability?>(null)
    var loading by mutableStateOf(false)
    var reportFailure: (PaneWriteResult) -> Unit = {}
    var address: PaneAddress? = null
    private var menu: ActionMenu? = null
    private var bookmark: DialBookmark? = null
    private var generation = 0L
    private var epoch = 0L
    private var dataVersion: Pair<String?,Long?>? = null
    private var lastTick = -100L
    val role get() = key?.let(DialRole::of)
    val answerInTerminal get() = (menu as? ActionMenu.Terminal)?.preview?.answerInTerminal == true
    private fun valid(): Boolean {
        val dest = address ?: return false
        val info = conn.state.blocks[dest.block]
        return app.active === conn && actionAddress(conn.state) == dest && conn.composerTarget(dest.session,dest.block) == epoch &&
            (role != DialRole.Next || dataVersion == (info?.activity to info?.since))
    }
    fun cancel() {
        generation++; app.nextActions.cancel(); menu = null; bookmark = null; key = null; held = null
        items = emptyList(); index = 0; bubble = Rect.Zero; loading = false
    }
    fun dismissFor(other: String?) {
        val position = if (other != null && !loading && DialRole.of(other) == DialRole.Next)
            menu?.let { DialBookmark(other, it, index) } else null
        cancel()
        bookmark = position
    }
    fun recheckOpenMenu() {
        val original = menu ?: return
        val g = generation
        if (!loading) app.nextActions.stillCurrent(original) { ok ->
            if (!ok && g == generation && menu === original) cancel()
        }
    }
    fun refresh() { if (key != null && !valid()) cancel() }
    val interactionVersion get() = generation
    fun showSlash(id: String) {
        if (key != null || id !in caps) return
        val dest = actionAddress(conn.state) ?: return
        val guard = conn.composerTarget(dest.session, dest.block)
        if (guard == 0L) return
        val g = generation
        app.nextActions.open(slashOnly = true) { m ->
            if (g == generation && m != null && actionAddress(conn.state) == dest && conn.composerTarget(dest.session, dest.block) == guard) {
                address = dest; epoch = guard
                dataVersion = conn.state.blocks[dest.block].let { it?.activity to it?.since }
                key = id; menu = m; items = options(m); index = 0; availability = m.availability()
            }
        }
    }
    fun start(id: String, onOpen: () -> Unit): Boolean {
        refresh()
        val targetRole = DialRole.of(id) ?: return false
        val same = key == id && !loading && items.isNotEmpty()
        if (key != null && key != id) { dismissFor(id); return false }
        if (key == id) { held = id; return same }
        val resume = bookmark?.takeIf { it.dial == id }
        cancel()
        val dest = actionAddress(conn.state) ?: return false
        val guard = conn.composerTarget(dest.session, dest.block)
        if (guard == 0L) return false
        key = id; held = id; address = dest; epoch = guard
        dataVersion = conn.state.blocks[dest.block].let { it?.activity to it?.since }
        val state = conn.state
        when (targetRole) {
            DialRole.Next -> {
                loading = true
                val version = generation
                app.nextActions.open(resumeHistory = resume?.menu as? ActionMenu.History) { m ->
                    if (generation == version && valid()) {
                        loading = false; menu = m; items = m?.let(::options).orEmpty()
                        index = if (m != null && resume != null) resume.indexIn(m) else 0
                        availability = m.availability()
                        if (items.isEmpty()) cancel() else onOpen()
                    }
                }
            }
            DialRole.Scroll -> items = listOf(DialItem("Scroll terminal", "Turn to scroll this pane."))
            DialRole.Tabs -> {
                items = state.windows.map { w -> DialItem(tabTitle(state, w), "Switch to tab\n" + tabTitle(state,w), w.id) }
                index = items.indexOfFirst { it.target == dest.window }.coerceAtLeast(0)
            }
            DialRole.Sessions -> {
                items = state.sessions.map { s -> DialItem(s.label.ifBlank { s.id }, "Switch to session\n" + s.label.ifBlank { s.id }, s.id) }
                index = items.indexOfFirst { it.target == dest.session }.coerceAtLeast(0)
            }
        }
        if (targetRole != DialRole.Next) onOpen()
        return false
    }
    private fun options(m: ActionMenu): List<DialItem> = m.options.mapIndexed { optionIndex, option ->
        val title = when {
            m is ActionMenu.Permission -> when (m.form.questions.single().options[optionIndex].detail) {
                "allow_once" -> "Allow once"
                "allow_always" -> "Always allow"
                "reject_once" -> "Deny"
                "reject_always" -> "Always deny"
                else -> option.title
            }
            m is ActionMenu.History -> "Run " + option.title.substringBefore(' ').ifBlank { "command" }
            option.title == "Yes, proceed (y)" -> "Run once"
            option.title.startsWith("Yes, and don't ask again") -> "Allow this prefix"
            option.title.startsWith("No, and tell Codex") -> "Decline"
            else -> option.title
        }
        val wire = option.input.replace("\u001b[A", "↑ ").replace("\u001b[B", "↓ ").replace("\u001b", "Esc").replace("\t", " Tab").replace("\r", " ↵")
        val state = conn.state
        val session = state.sessions.firstOrNull { it.id == m.address.session }?.label.orEmpty()
        val window = state.windows.firstOrNull { it.id == m.address.window }
        val pane = window?.let { keyboardPaneBlocks(it).indexOf(m.address.block) + 1 } ?: 0
        val to = listOfNotNull(session.ifBlank { null }, window?.let { tabTitle(state, it) }, "Pane $pane").joinToString(" / ")
        val detail = when (m) {
            is ActionMenu.History -> option.detail + "\n\nInput · Command + Enter"
            is ActionMenu.Permission -> {
                val question = m.form.questions.single()
                val selected = question.options[optionIndex]
                listOfNotNull(question.text, selected.label.takeUnless { it.equals(title, ignoreCase = true) },
                    m.form.scope).joinToString("\n") + "\n\nInput · " + wire
            }
            is ActionMenu.Terminal -> if (m.preview.answerInTerminal) {
                option.detail + "\n\nTerminal keys · " + wire.trim()
            } else option.detail + "\n\nInput · " + wire
        }
        val recipient = if (m is ActionMenu.Terminal && m.preview.answerInTerminal) "Answer in terminal\nTo · $to" else "To · $to"
        DialItem(title, "$recipient\n\n$detail")
    }
    fun move(steps: Int, cellTravel: Float): Boolean {
        if (!valid()) { cancel(); return false }
        if (items.isEmpty() || steps == 0) return false
        if (role == DialRole.Scroll) {
            conn.pan(address!!.block, 0f, steps * cellTravel, 0f, 0f)
        } else {
            val h = menu as? ActionMenu.History
            if (h != null && h.hasMore && index + steps >= items.size && !loading) {
                val g = generation
                loading = true
                app.nextActions.older(h) { next ->
                    if (generation == g) {
                        loading = false
                        if (next == null || !valid()) cancel()
                        else { menu = next; items = options(next); index = (index + steps).coerceIn(0, (items.size - 1).coerceAtLeast(0)) }
                    }
                }
                return true
            }
            if (loading || items.size < 2) return false
            index = Math.floorMod(index + steps, items.size)
        }
        return true
    }
    fun tick(now: Long, feedback: () -> Unit) {
        if (now - lastTick >= WheelTickGapMs) { lastTick = now; feedback() }
    }
    fun finish(tap: Boolean, feedback: (String) -> Unit) {
        held = null
        if (!tap || bubble.isEmpty) return
        if (!valid()) { cancel(); return }
        val item = items.getOrNull(index) ?: return
        val confirmingDial = key ?: return
        val m = menu
        when (role) {
            DialRole.Next -> {
                if (m == null || loading) return
                if (answerInTerminal) { cancel(); return }
                // Keep the one-use backend handle until its asynchronous guard has run.
                val g = ++generation
                key = null; menu = null; items = emptyList(); bubble = Rect.Zero
                app.nextActions.confirm(m, index) { result -> if (g == generation) {
                    if (result == PaneWriteResult.Sent) feedback(confirmingDial) else reportFailure(result)
                } }
                return
            }
            DialRole.Tabs -> if (conn.state.windows.any { it.id == item.target }) conn.op("selectWindow","session" to address!!.session,"window" to item.target)
            DialRole.Sessions -> if (conn.state.sessions.any { it.id == item.target }) conn.selectSession(item.target)
            else -> Unit
        }
        feedback(confirmingDial); cancel()
    }
}

internal fun dialAngle(from: Float, to: Float): Float {
    var delta = to - from
    if (delta > 180) delta -= 360 else if (delta < -180) delta += 360
    return delta
}

/** One continuous thumb contact. Samples within a frame are fed in chronological order.
 * Exiting the working radius breaks the angular path until a new sample establishes it. */
internal class DialRotation {
    private var previous: Float? = null
    private var remainder = 0f

    fun sample(angle: Float?): Int {
        val last = previous
        previous = angle
        if (angle == null || last == null) return 0
        remainder += dialAngle(last, angle)
        val steps = (remainder / 30f).toInt()
        remainder -= steps * 30f
        return steps
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun Modifier.dialGestures(state: ActionDialState, root: () -> Offset, onOpen: () -> Unit, onTick: () -> Unit, onConfirm: (String) -> Unit) =
    pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val origin = root(); val point = down.position + origin
            val hit = state.caps.entries.firstOrNull { (_, b) -> (point - b.center).getDistance() <= b.minDimension / 2f }
            if (hit == null || (state.key != null && hit.key != state.key)) {
                if (state.key != null && (hit != null || !state.bubble.contains(point))) {
                    state.dismissFor(hit?.key); down.consume()
                    do { val event = awaitPointerEvent(PointerEventPass.Initial); event.changes.forEach { it.consume() } } while (event.changes.any { it.pressed })
                }
                return@awaitEachGesture
            }
            down.consume()
            val wasSame = state.start(hit.key, onOpen)
            val gestureVersion = state.interactionVersion
            val radius = hit.value.minDimension / 2f
            val rotation = DialRotation()
            var moved = false
            fun angle(p: Offset): Float? {
                val arm = p + origin - hit.value.center
                return if (arm.getDistance() in radius*.52f..radius*3.15f) atan2(arm.y,arm.x) * (180f / PI.toFloat()) else null
            }
            rotation.sample(angle(down.position))
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val p = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.changes.count { it.pressed } > 1) { moved = true; state.cancel() }
                var crossings = 0
                fun trace(position: Offset) {
                    if ((position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    val steps = rotation.sample(angle(position))
                    if (steps != 0) moved = true
                    crossings += steps
                }
                // Android can batch the entire arc between frames. Preserve its angular path,
                // then publish the latest candidate and at most one cue for this event.
                for (sample in p.historical) trace(sample.position)
                trace(p.position)
                if (crossings != 0 && state.move(crossings, 42.dp.toPx())) state.tick(p.uptimeMillis, onTick)
                event.changes.forEach { it.consume() }
                if (!p.pressed) {
                    val inside = (p.position + origin - hit.value.center).getDistance() <= radius
                    if (gestureVersion == state.interactionVersion && state.key == hit.key)
                        state.finish(wasSame && inside && !moved && p.uptimeMillis - down.uptimeMillis <= 280, onConfirm)
                    break
                }
            } while (true)
        }
    }

@Composable
internal fun Modifier.dialNavigation(
    label: String, enabled: Boolean, open: Boolean, action: String, position: String?, generation: Long,
    activate: () -> Unit, turn: (Int) -> Boolean, dismiss: () -> Unit,
): Modifier {
    var down by remember(generation, open, position) { mutableStateOf<Key?>(null) }
    return onFocusChanged { if (!it.hasFocus) down = null }.onPreviewKeyEvent { event ->
        if (!enabled) return@onPreviewKeyEvent false
        val key = event.key
        if (key == Key.Enter || key == Key.NumPadEnter || key == Key.Spacebar || key == Key.DirectionCenter) {
            if (event.type == KeyEventType.KeyDown) {
                down = key.takeIf { event.nativeKeyEvent.repeatCount == 0 }
            } else if (event.type == KeyEventType.KeyUp && down == key) {
                down = null
                if (event.nativeKeyEvent.eventTime - event.nativeKeyEvent.downTime <= 280) activate()
            }
            return@onPreviewKeyEvent true
        }
        if (!open) return@onPreviewKeyEvent false
        when (key) {
            Key.Escape -> { if (event.type == KeyEventType.KeyUp) dismiss(); true }
            Key.DirectionLeft, Key.DirectionUp, Key.DirectionRight, Key.DirectionDown -> {
                if (event.type == KeyEventType.KeyDown) turn(if (key == Key.DirectionLeft || key == Key.DirectionUp) -1 else 1)
                true
            }
            else -> false
        }
    }.focusable(enabled).semantics {
        role = Role.Button
        contentDescription = label
        if (position != null) stateDescription = position
        if (enabled) {
            onClick(label = action) { activate(); true }
            if (open) customActions = listOf(
                CustomAccessibilityAction("Previous choice") { turn(-1) },
                CustomAccessibilityAction("Next choice") { turn(1) },
                CustomAccessibilityAction("Dismiss preview") { dismiss(); true },
            )
        } else disabled()
    }
}

@Composable
internal fun DialCap(id: String, state: ActionDialState, insets: PaddingValues, enabled: Boolean, onOpen: () -> Unit, onTick: () -> Unit, feedback: (String) -> Unit) {
    val role = DialRole.of(id) ?: return
    val info = actionAddress(state.conn.state)?.let { state.conn.state.blocks[it.block] }
    val waiting = role == DialRole.Next && state.availability == DialAvailability.Choices && info?.activity == "blocked" && info.kind in setOf("question","permission")
    val signal = if (role == DialRole.Next) when {
        waiting || (info?.activity == "done" && info.since != null) -> Color(0xFF58A6FF)
        info?.activity == "error" && info.since != null -> Color(0xFFFF7B72)
        else -> null
    } else null
    val ctx = LocalView.current.context
    val motion = android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var lastPigment by remember(id) { mutableStateOf(Color.Transparent) }
    SideEffect { if (signal != null) lastPigment = signal }
    val pigment = signal ?: lastPigment
    val light by animateFloatAsState(if (signal == null) 0f else 1f, tween(if (motion) 100 else 0), label = "Pane light")
    var blink by remember { mutableFloatStateOf(.55f) }
    LaunchedEffect(waiting, info?.since, state.role == DialRole.Next, motion) {
        blink = .55f
        if (waiting && state.role != DialRole.Next && motion) while (true) {
            val t = Math.floorMod(System.currentTimeMillis() - (info?.since ?: 0L), 3700L)
            blink = when { t < 81 -> .55f + .45f*t/81; t < 222 -> 1f - .45f*(t-81)/141; else -> .55f }
            kotlinx.coroutines.delay(if (t < 222) 16L else 3700L-t)
        }
    }
    val scrollDistance = with(LocalDensity.current) { 42.dp.toPx() }
    val empty = role == DialRole.Next && state.availability == DialAvailability.Empty
    val pressed = state.held == id && !empty
    val travel by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed || !motion) 0 else 90), label = "Dial travel")
    DisposableEffect(id, enabled) { onDispose { state.caps.remove(id); if (state.key == id) state.cancel() } }
    Box(Modifier.fillMaxSize().padding(insets), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Canvas(Modifier.fillMaxHeight().aspectRatio(1f).onGloballyPositioned {
            if (enabled) state.caps[id] = it.boundsInRoot()
        }.testTag("dial-$id").dialNavigation(
            label = spokenKeyName(id), enabled = enabled, open = state.key == id, generation = state.interactionVersion,
            action = when {
                empty -> "Check for next actions"
                state.key != id -> "Open preview"
                state.answerInTerminal || role == DialRole.Scroll -> "Close preview"
                else -> "Confirm choice"
            },
            position = state.items.getOrNull(state.index)?.takeIf { state.key == id }?.let {
                "${state.index + 1} of ${state.items.size}. ${it.title}"
            } ?: if (empty) "No next action" else null,
            activate = {
                val again = state.start(id, onOpen)
                if (state.key == id) {
                    state.finish(again, feedback)
                }
            },
            turn = { steps ->
                state.move(steps, scrollDistance).also { moved ->
                    if (moved) state.tick(android.os.SystemClock.uptimeMillis(), onTick)
                }
            },
            dismiss = state::cancel,
        )) {
            val r = size.minDimension * .45f
            val c = center + Offset(0f, (-1f + travel * 2f).dp.toPx())
            if (light > 0f) {
                val intensity = light * blink
                val center = center + Offset(r*.08f,r*.87f)
                drawOval(Brush.radialGradient(listOf(pigment.copy(alpha=intensity*.78f), pigment.copy(alpha=intensity*.13f),Color.Transparent), center, r*1.24f),
                    Offset(center.x-r*1.18f, center.y-r*.41f), Size(r*2.36f,r*.92f))
                drawArc(pigment.copy(alpha=intensity*.65f), 51f, 78f, false,
                    topLeft=c-Offset(r,r*.90f), size=Size(2*r,2.02f*r), style=Stroke(.85.dp.toPx()))
            }
            val shadow = c + Offset(.6.dp.toPx(), 2.3.dp.toPx())
            drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha=.62f), Color.Black.copy(alpha=.35f), Color.Transparent), shadow, r*1.13f),r*1.13f,shadow)
            drawCircle(Brush.verticalGradient(listOf(Color(0xff48494d), KeyCapColors.base.skirtBottom)),r,c)
            val face = c - Offset(0f,(2.1f - 1.3f * travel).dp.toPx())
            drawCircle(Brush.linearGradient(listOf(Color(0xff5c5d60), Color(0xff303135),Color(0xff202124)),
                face-Offset(r,r),face+Offset(r,r)),r*.94f,face)
            drawCircle(Brush.linearGradient(listOf(Color(0xff444549),Color(0xff36373b),Color(0xff303135)),
                face-Offset(r,r),face+Offset(r,r)),r*.83f,face)
            drawCircle(Color.White.copy(alpha=.11f),r*.83f,face,style=Stroke(.55.dp.toPx()))
            drawCircle(Color.Black.copy(alpha=.18f),r*.64f,face,style=Stroke(.65.dp.toPx()))
            val ink = Color(0xffc4c4c7)
            val q = r * .22f
            val pen = 1.dp.toPx()
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                drawLine(ink, face + Offset(x1*q, y1*q), face + Offset(x2*q, y2*q), pen)
            when (role) {
                DialRole.Next -> drawCircle(Color.White.copy(alpha=.08f),r*.28f,face,style=Stroke(.55.dp.toPx()))
                DialRole.Scroll -> {
                    line(0f, -1f, 0f, 1f)
                    for (end in listOf(-1f, 1f)) {
                        line(0f, end, -.55f, end*.4f); line(0f, end, .55f, end*.4f)
                    }
                }
                DialRole.Tabs -> {
                    line(-.9f, .65f, -.45f, -.65f); line(-.45f, -.65f, 1f, -.65f)
                    line(1f, -.65f, .55f, .65f); line(.55f, .65f, -.9f,.65f)
                }
                DialRole.Sessions -> {
                    drawRect(ink, face - Offset(q,q), Size(q*2,q*2), style=Stroke(pen))
                    line(0f,-1f,0f,1f); line(-1f,0f,1f,0f)
                }
            }
            val theta = (-95f + if (state.key == id) state.index * 30f else 0f) * PI.toFloat()/180f
            val marker = Offset(cos(theta),sin(theta))
            drawLine(KeyCapColors.escape.faceTop.copy(alpha = if (empty) .28f else 1f), face+marker*r*.50f, face+marker*r*.76f, 2.dp.toPx(),androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

@Composable
internal fun ActionDialBubble(state: ActionDialState) {
    val id = state.key ?: return
    LaunchedEffect(state, id) {
        while (state.role == DialRole.Next) {
            kotlinx.coroutines.delay(350)
            state.recheckOpenMenu()
        }
    }
    // Wait for real content. An unsupported or unsettled pane never opens an empty bubble.
    if (state.items.isEmpty()) return
    val anchor = state.caps[id] ?: return
    val area = state.column
    val density = LocalDensity.current
    val gap = with(density) { 6.dp.toPx() }
    val bounds = state.address?.block?.let { state.paneBounds[it] }?.intersect(state.terminal) ?: return
    val width = min(with(density) { 310.dp.toPx() }, bounds.width - 2*gap)
    val bottom = min(anchor.top, bounds.bottom) - gap
    val height = min(with(density) { 164.dp.toPx() }, bottom - bounds.top - gap)
    if (width < with(density) { 80.dp.toPx() } || height < with(density) { 66.sp.toPx() + 22.dp.toPx() }) {
        SideEffect { state.bubble = Rect.Zero }
        return
    }
    val left = (anchor.center.x - width/2).coerceIn(bounds.left+gap, max(bounds.left+gap,bounds.right-width-gap))
    val top = bottom-height
    val item = state.items.getOrNull(state.index)
    val shape = RoundedCornerShape(9.dp)
    DisposableEffect(id) { onDispose { state.bubble = Rect.Zero } }
    Column(Modifier.offset { IntOffset((left-area.left).roundToInt(),(top-area.top).roundToInt()) }
        .requiredSize(with(density){width.toDp()},with(density){height.toDp()}).clip(shape).background(Color(0xff232427))
        .border(1.dp,Color(0xff4d4e51),shape).onGloballyPositioned { state.bubble=it.boundsInRoot() }.testTag("action-dial-bubble")
        .padding(horizontal=12.dp,vertical=8.dp)) {
        BasicText(if (state.items.isEmpty()) state.role?.label.orEmpty() else "${state.index+1} / ${state.items.size}",
            style=TextStyle(color=Color(0xffb6b8bd),fontSize=12.sp))
        BasicText(item?.title.orEmpty(),
            Modifier.padding(top=2.dp), maxLines=1, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            style=TextStyle(color=Color.White,fontSize=16.sp,fontWeight=FontWeight.SemiBold))
        if (item != null) {
            Spacer(Modifier.fillMaxWidth().padding(vertical=5.dp).height(0.5.dp).background(Color(0xff494a4e)))
            key(state.index, item) {
                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).testTag("action-dial-body")) {
                    val body = remember(item.body) {
                        buildAnnotatedString {
                            val recipient = item.body.substringBefore("\n\n")
                            val rest = item.body.substringAfter("\n\n", "")
                            val input = rest.lastIndexOf("\n\nInput · ")
                            withStyle(SpanStyle(color=Color(0xffbfc1c7), fontSize=12.sp)) { append(recipient) }
                            if (rest.isNotEmpty()) {
                                append("\n\n"); append(if (input < 0) rest else rest.substring(0, input))
                                if (input >= 0) withStyle(SpanStyle(fontFamily=FontFamily.Monospace, fontSize=13.sp)) {
                                    append(rest.substring(input))
                                }
                            }
                        }
                    }
                    BasicText(body, style=TextStyle(color=Color(0xffe3e3e6),fontSize=14.sp,lineHeight=19.sp))
                }
            }
        }
    }
    val pointerX = anchor.center.x.coerceIn(left+gap*2, left+width-gap*2)
    Canvas(Modifier.offset { IntOffset((pointerX-area.left-gap).roundToInt(),(bottom-area.top-1).roundToInt()) }.size(12.dp,5.dp)) {
        val path = androidx.compose.ui.graphics.Path().apply { moveTo(0f,0f); lineTo(size.width/2,size.height); lineTo(size.width,0f); close() }
        drawPath(path, Color(0xff4d4e51))
        val inner = androidx.compose.ui.graphics.Path().apply { moveTo(1.dp.toPx(),0f); lineTo(size.width/2,size.height-1.dp.toPx()); lineTo(size.width-1.dp.toPx(),0f); close() }
        drawPath(inner, Color(0xff232427))
    }
}
