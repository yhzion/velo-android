package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import kotlinx.serialization.json.*

/** One authenticated transport and one active pane. The caller allocates a fresh channel for
 * each connection and invalidates on pane/focus loss, session end or SDK callback abortion.
 * Channel receipts are protocol frames or SDK return values, never PTY input. */
internal class AgentQuestionChannel(private val agent: TabAgent, private val address: PaneAddress,
                                    private val streamId: String?, private val clockMs: () -> Long) {
    private var active: AgentForm? = null
    private val retired = mutableSetOf<JsonPrimitive>()
    private var expires: Long? = null
    private val primitiveString = { o: JsonObject, k: String -> (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content }

    fun invalidate() { active?.let { retired.add(it.requestId) }; active = null; expires = null }

    fun received(frame: JsonObject): AgentForm? {
        val params = frame["params"] as? JsonObject
        val method = primitiveString(frame, "method")
        if (agent == TabAgent.Codex && (streamId == null || params?.let { primitiveString(it, "threadId") } != streamId)) return null
        if (agent == TabAgent.Antigravity && (streamId == null || params?.let { primitiveString(it, "sessionId") } != streamId)) return null
        if (agent == TabAgent.Codex && method == "serverRequest/resolved") {
            if (params?.get("requestId") == active?.requestId) invalidate()
            return null
        }
        if (agent == TabAgent.Codex && method in setOf("turn/started", "turn/completed", "thread/closed") ||
            agent == TabAgent.Antigravity && method == "session/cancel") {
            invalidate()
            return null
        }
        if (agent == TabAgent.Omp && method == "cancel") {
            if (frame["targetId"] == active?.requestId) invalidate()
            return null
        }
        // Presentation events do not resolve dialogs. An unsupported or overlapping dialog supersedes the old one.
        if ((agent == TabAgent.Pi || agent == TabAgent.Omp) &&
            (primitiveString(frame, "type") != "extension_ui_request" ||
                method in setOf("notify", "setStatus", "setWidget", "setTitle", "set_editor_text"))) return null
        if ((agent == TabAgent.Codex || agent == TabAgent.Antigravity) && "id" !in frame) return null
        val incoming = frame["id"] as? JsonPrimitive
        if (incoming != null && incoming in retired) return null
        if (incoming != null && active?.requestId == incoming) { invalidate(); return null }
        invalidate()
        val form = AgentChoices.decode(agent, frame) ?: return null
        val timeoutKey = when (agent) {
            TabAgent.Pi, TabAgent.Omp -> frame["timeout"]
            TabAgent.Codex -> params?.get("autoResolutionMs")
            else -> null
        }
        if (timeoutKey != null && timeoutKey != JsonNull) {
            val timeout = (timeoutKey as? JsonPrimitive)?.longOrNull ?: return null
            val start = clockMs()
            if (timeout <= 0 || timeout > Long.MAX_VALUE - start) return null
            expires = start + timeout
        }
        active = form
        return form
    }

    /** Consume before calling the actual originating channel, including for an uncertain delivery. */
    fun respond(form: AgentForm, current: PaneAddress?, choices: List<Set<Int>>, send: (JsonObject) -> Unit): Boolean {
        if (form !== active) return false
        if (current != address || expires?.let { clockMs() >= it } == true) { invalidate(); return false }
        val message = form.response(choices) ?: return false
        invalidate()
        send(message)
        return true
    }
}
