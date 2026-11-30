package io.github.yhzion.velo

import io.github.yhzion.velo.ui.TabAgent
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

// Provenance and captured versions: docs/next-action-protocols.md.
class AgentChoicesTest {
    private val pane = PaneAddress("session", "window", "p")
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun frame(agent: TabAgent, request: String, selection: List<Set<Int>>, expected: String, stream: String? = null) {
        val channel = AgentQuestionChannel(agent, pane, stream) { 0L }
        val raw = json(request)
        val form = channel.received(raw)!!
        val sent = mutableListOf<JsonObject>()
        assertTrue(channel.respond(form, pane, selection, sent::add))
        assertFalse(channel.respond(form, pane, selection, sent::add))
        assertNull(channel.received(raw))
        assertEquals(listOf(json(expected)), sent)
    }
    private val select = """{"id":"u","type":"extension_ui_request","method":"select","title":"Pick","options":["One","Two"]}"""
    @Test fun piAndOmpSelectReturnTheExactStringToTheOriginatingRpc() {
        for (agent in listOf(TabAgent.Pi, TabAgent.Omp))
            frame(agent, select, listOf(setOf(1)), """{"type":"extension_ui_response","id":"u","value":"Two"}""")
        assertNull(AgentChoices.decode(TabAgent.Antigravity, json(select)))
        assertNull(AgentChoices.decode(TabAgent.Codex, json(select)))
    }

    @Test fun ompAskPreservesMultipleQuestionsAndMultiSelection() {
        val request = """{"id":"a","type":"extension_ui_request","method":"ask","questions":[
            {"id":"db","question":"Database?","options":[{"label":"SQLite"},{"label":"Postgres"}]},
            {"id":"f","question":"Features?","multi":true,"options":[{"label":"Auth"},{"label":"Search"}]}]}"""
        frame(TabAgent.Omp, request, listOf(setOf(1),setOf(1,0)),
            """{"id":"a","type":"extension_ui_response","answers":[{"id":"db","selectedOptions":["Postgres"]},{"id":"f","selectedOptions":["Auth","Search"]}]}""")
        assertNull(AgentChoices.decode(TabAgent.Pi, json(request)))
    }

    private val codex = """{"id":22,"method":"item/tool/requestUserInput","params":{"threadId":"t","turnId":"turn","itemId":"i","isBlocking":true,
        "questions":[{"header":"Mode","question":"Which mode?","id":"mode","options":[{"label":"Local","description":"This device"},{"label":"Remote","description":"A server"}]}]}}"""
    @Test fun codexReturnsItsQuestionIdAndResolutionClearsIt() {
        frame(TabAgent.Codex, codex, listOf(setOf(0)), """{"id":22,"result":{"answers":{"mode":{"answers":["Local"]}}}}""", "t")
        val ch = AgentQuestionChannel(TabAgent.Codex, pane, "t") { 0L }
        val form = ch.received(json(codex))!!
        ch.received(json("""{"method":"serverRequest/resolved","params":{"threadId":"t","requestId":22}}"""))
        assertFalse(ch.respond(form, pane, listOf(setOf(0))) { fail() })
        assertNull(AgentQuestionChannel(TabAgent.Codex, pane, "another") { 0L }.received(json(codex)))
        assertNull(AgentChoices.decode(TabAgent.Codex, json(codex.replace("true","false"))))
    }

    @Test fun claudeUsesTheOriginalSdkCallbackAndUpdatedInput() {
        val questions = """[{"question":"Tools?","header":"Tools","multiSelect":true,"options":[{"label":"Log","description":"View logs"},{"label":"Test","description":"Run tests"}]}]"""
        frame(TabAgent.Claude, """{"id":"callback","toolName":"AskUserQuestion","input":{"questions":$questions}}""",
            listOf(setOf(1)), """{"behavior":"allow","updatedInput":{"questions":$questions,"answers":{"Tools?":["Test"]}}}""")
    }

    @Test fun acpPermissionKeepsTheScopeAndReturnsTheSelectedOpaqueOptionId() {
        val req = """{"jsonrpc":"2.0","id":7,"method":"session/request_permission","params":{"sessionId":"ss","toolCall":{"toolCallId":"t","title":"Open fixture","rawInput":{"path":"scope"}},"options":[{"kind":"allow_once","name":"Allow once","optionId":"ask/yes"},{"kind":"reject_once","name":"Reject once","optionId":"ask/no"}]}}"""
        val form = AgentChoices.decode(TabAgent.Antigravity,json(req))!!
        assertTrue("scope" in form.scope)
        assertEquals(listOf("Allow once","Reject once"), form.questions.single().options.map { it.label })
        frame(TabAgent.Antigravity, req, listOf(setOf(1)), """{"id":7,"jsonrpc":"2.0","result":{"outcome":{"outcome":"selected","optionId":"ask/no"}}}""", "ss")
        assertNull(AgentChoices.decode(TabAgent.Antigravity,json(req.replace("ask/yes","ask/no"))))
    }

    @Test fun otherPanesExpiredRequestsAndInvalidSelectionsCannotSend() {
        var now = 100L
        val ch = AgentQuestionChannel(TabAgent.Pi,pane,null) { now }
        val req = json(select.replace("\"title\":", "\"timeout\":5,\"title\":"))
        val f = ch.received(req)!!
        assertFalse(ch.respond(f,pane,listOf(setOf(0,1))) { fail() })
        now += 5
        assertFalse(ch.respond(f,pane,listOf(setOf(0))) { fail() })
        val other = ch.received(json(select.replace("\"u\"","\"v\"")))!!
        assertFalse(ch.respond(other,pane.copy(block="B"),listOf(setOf(0))) { fail() })
        assertFalse(ch.respond(other,pane,listOf(setOf(0))) { fail() })
        assertNull(AgentChoices.decode(TabAgent.Pi,json(select.replace("\"Two\"","\"One\""))))
    }

    @Test fun terminalSelectorsKeepTheirOwnBordersAndVisibleCursor() {
        val pi = """────

 Select a fixture

   One
 → Two

 ↑↓ navigate  enter select  escape/ctrl+c cancel

────
/fixture
0.0%/0 (auto)  unknown"""
        // Captured from the 360dp Android SSH workspace running Pi 1.7.0.
        val record = ActionRecord("", "blocked", "question", "time", "pi", 5, "Select a fixture")
        val narrow = ActionScreen(1, 1, record, pi.replace("select  escape", "select\n escape"))
        val strategy = AgentChoices.strategies.getValue(TabAgent.Pi)
        assertEquals(listOf("One", "Two"), strategy.terminal(narrow)?.map { it.title })
        assertNull(strategy.terminal(narrow.copy(tail = narrow.tail.replace(" escape/ctrl+c cancel", " escape/ctrl+c"))))
        val omp = """╭─ Select a fixture ────╮
│                      │
│                      │
│   One               │
│    Two               │
│                      │
│ ↑/↓ navigate  󰌑 select  󱊷 cancel │
│                      │
╰──────────────────────╯"""
        fun menu(agent: TabAgent, text: String): List<ActionOption>? {
            val record = ActionRecord("", "blocked", "question", "time", agent.name, 5, "Select a fixture")
            return AgentChoices.strategies.getValue(agent).terminal(ActionScreen(2, 3, record, text))
        }
        assertEquals(listOf("\u001b[A\r", "\r"), menu(TabAgent.Pi, pi)!!.map { it.input })
        assertEquals(listOf("\r", "\u001b[B\r"), menu(TabAgent.Omp, omp)!!.map { it.input })
        assertNull(menu(TabAgent.Pi, omp))
        assertNull(menu(TabAgent.Omp, pi))
        assertNull(menu(TabAgent.Pi, pi.replace(" → Two", " → Two\n  (2/12)")))
        assertNull(menu(TabAgent.Omp, omp + "\nNew editor"))
    }
}
