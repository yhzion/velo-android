package io.github.yhzion.velo

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** The program's words for each status record ([SeenReport.title], [SeenReport.msg]) as the alert store keeps them (#461). */
class PaneRecordWordsTest {
    private val target = PaneAddress("s1", "tab", "right")
    private val prefs = FakePrefs()
    private var store = PaneAlertStore(prefs)
    private val t1 = "2026-12-01T10:00:00Z"
    private val t2 = "2026-12-01T10:01:00Z"
    private val t3 = "2026-12-01T10:02:00Z"

    /** As the app receives every pane's activity: no subscription is needed. */
    private fun receive(report: PaneReport, into: PaneAlertStore = store) = into.receive("hostA", report, "Build")
    private fun live(id: String, state: String, at: String?, title: String? = null, msg: String? = null, kind: String? = null) =
        PaneReport(target, id, state, kind, at, title = title, msg = msg)
    private fun words(id: String, pane: PaneAddress = target, from: PaneAlertStore = store) =
        from.records("hostA", pane)[id]?.let { it.title to it.msg }

    @Test fun theFirstSnapshotGivesEachOfItsRecordsItsOwnWords() {
        assertTrue(receive(PaneReport(target, baseline = listOf(
            PaneStatusRecord("plan", "working", t1, agent = "claude-code", title = "Draft plan", msg = "Reading notes"),
            PaneStatusRecord("ask", "blocked", t1, kind = "question", title = "Release review", msg = "Which branch ships?"),
            PaneStatusRecord("tests", "done", t1, title = "Run tests"),
            PaneStatusRecord("bare", "error", t1),
        ))).isEmpty())
        val records = store.records("hostA", target)
        assertEquals(setOf("plan", "ask", "tests", "bare"), records.keys)
        assertEquals("Draft plan" to "Reading notes", words("plan"))
        assertEquals("Release review" to "Which branch ships?", words("ask"))
        assertEquals("Run tests" to null, words("tests"))
        assertEquals(null to null, words("bare"))
        // The rest of each record is kept as before.
        assertEquals(SeenReport("blocked", t1, "question"), records["ask"]!!.copy(title = null, msg = null))
        assertEquals("claude-code", records["plan"]!!.agent)

        // Another pane's snapshot, with a record of the same id, keeps to its own pane.
        val other = target.copy(block = "left")
        receive(PaneReport(other, baseline = listOf(PaneStatusRecord("plan", "working", t2, title = "Other plan", msg = "Elsewhere"))))
        assertEquals("Other plan" to "Elsewhere", words("plan", other))
        assertEquals("Draft plan" to "Reading notes", words("plan"))
        assertNull(words("ask", other))
    }

    @Test fun theCoresSnapshotDecodesWithTheWordsOfEachRecordAndOfItsPendingReports() {
        val pane = """{"session":"s1","window":"tab","block":"right"}"""
        // As PaneEvents.zig sends it: every field named, null where the record has none. A record
        // without the fields at all (an older core) decodes as well.
        val text = """{"target":$pane,"baseline":[
            {"id":"plan","state":"working","updatedAt":"$t1","kind":null,"agent":"claude-code","title":"Draft plan","msg":"Reading notes"},
            {"id":"ask","state":"blocked","updatedAt":"$t2","kind":"question","agent":null,"title":"Release review","msg":"Which branch ships?"},
            {"id":"bare","state":"done","updatedAt":null,"kind":null,"agent":null,"title":null,"msg":null},
            {"id":"old","state":"done","updatedAt":"$t1"}],
            "pending":[{"target":$pane,"id":"ask","state":"blocked","kind":"question","agent":null,"updatedAt":"$t2",
            "title":"Release review","msg":"Which branch ships?"}]}"""
        val report = decodePaneReport(text)!!
        assertEquals(listOf("Draft plan", "Release review", null, null), report.baseline!!.map { it.title })
        assertEquals(listOf("Reading notes", "Which branch ships?", null, null), report.baseline!!.map { it.msg })
        assertEquals("Release review", report.pending.single().title)

        // The pending report is announced once, with its words, and every record keeps its own.
        val alert = receive(report).single()
        assertEquals(PaneAlertKind.Blocked, alert.kind)
        assertEquals("Release review", alert.title)
        assertEquals("Which branch ships?", alert.message)
        assertEquals("Draft plan" to "Reading notes", words("plan"))
        assertEquals("Release review" to "Which branch ships?", words("ask"))
        assertEquals(null to null, words("bare"))
        assertEquals(null to null, words("old"))
    }

    @Test fun aNewerReportBringsItsOwnWordsAndAnOlderOneChangesNothing() {
        receive(live("ask", "working", t2, "Release review", "Reading the diff"))
        // Older than the kept record: held back, words and all.
        assertTrue(receive(live("ask", "blocked", t1, "Stale title", "Stale message", "question")).isEmpty())
        assertEquals("Release review" to "Reading the diff", words("ask"))
        assertEquals("working", store.records("hostA", target)["ask"]!!.state)
        // Newer: the record as it is now. A word it does not have is gone.
        val alert = receive(live("ask", "blocked", t3, msg = "Which branch ships?", kind = "question")).single()
        assertNull(alert.title)
        assertEquals("Which branch ships?", alert.message)
        assertEquals(null to "Which branch ships?", words("ask"))

        // The same state at a newer time: no alert, but the words follow.
        receive(live("plan", "working", t1, "Draft plan", "Reading notes"))
        assertTrue(receive(live("plan", "working", t2, "Draft plan", "Writing section 2")).isEmpty())
        assertEquals("Draft plan" to "Writing section 2", words("plan"))
        // Each record keeps its own words.
        assertEquals(null to "Which branch ships?", words("ask"))
    }

    @Test fun aRepeatedReportKeepsTheWordsItLeavesOutAndReplacesTheOnesItHas() {
        receive(live("ask", "blocked", t1, "Release review", "Which branch ships?", "question"))
        // The same version again, without words: nothing is lost, nothing is announced.
        assertTrue(receive(live("ask", "blocked", t1, kind = "question")).isEmpty())
        assertEquals("Release review" to "Which branch ships?", words("ask"))
        // Again, with a new message for that version: the later report's words.
        assertTrue(receive(live("ask", "blocked", t1, msg = "Ship main or a PR?", kind = "question")).isEmpty())
        assertEquals("Release review" to "Ship main or a PR?", words("ask"))
        // Another state at that time is no repeat: it is the record as it is now.
        assertEquals(PaneAlertKind.Done, receive(live("ask", "done", t1)).single().kind)
        assertEquals(null to null, words("ask"))

        // A report without a time cannot be told a repeat: it is the record as it is now too.
        receive(live("plan", "working", t1, "Draft plan", "Reading notes"))
        assertTrue(receive(live("plan", "working", null)).isEmpty())
        assertEquals(null to null, words("plan"))
    }

    @Test fun aSnapshotSampleThatRepeatsALiveReportGivesTheRecordItsWordsAndTheAlertKeepsTheLiveOnes() {
        store.customize("hostA", target, "Build") { true }
        val alerts = store.receive("hostA", PaneReport(target, baseline = listOf(
            PaneStatusRecord("ask", "blocked", t2, "question", title = "Release review", msg = "Ship main or a PR?"),
            PaneStatusRecord("plan", "working", t1, title = "Draft plan", msg = "Reading notes"),
        ), pending = listOf(
            live("ask", "working", t1, "Release review", "Reading the diff"),
            live("ask", "blocked", t2, msg = "Which branch ships?", kind = "question"),
            // The same report twice on the wire: announced once.
            live("ask", "blocked", t2, msg = "Which branch ships?", kind = "question"),
        )))
        assertEquals(listOf(PaneAlertKind.Working, PaneAlertKind.Blocked), alerts.map { it.kind })
        assertNull(alerts[1].title)
        assertEquals("Which branch ships?", alerts[1].message)
        // The snapshot answered after the live reports: its words are the record's, the title too.
        assertEquals("Release review" to "Ship main or a PR?", words("ask"))
        assertEquals("Draft plan" to "Reading notes", words("plan"))

        // A repeat of a report older than the kept record changes neither the record nor its words.
        val kept = PaneAlertStore(FakePrefs())
        receive(live("ask", "blocked", t3, "Release review", "Which branch ships?", "question"), kept)
        assertTrue(receive(PaneReport(target,
            baseline = listOf(PaneStatusRecord("ask", "blocked", t2, "question", title = "Stale title", msg = "Stale message")),
            pending = listOf(live("ask", "blocked", t2, "Stale title", "Stale message", "question"))), kept).isEmpty())
        assertEquals(Instant.parse(t3).toString(), kept.records("hostA", target)["ask"]!!.updatedAt)
        assertEquals("Release review" to "Which branch ships?", words("ask", from = kept))
    }

    @Test fun aRemovedRecordTakesItsWordsWithItAndAReplayCannotBringThemBack() {
        receive(live("ask", "blocked", t1, "Release review", "Which branch ships?", "question"))
        assertTrue(receive(PaneReport(target, removed = listOf("ask"))).isEmpty())
        assertEquals("clear", store.records("hostA", target)["ask"]!!.state)
        assertEquals(null to null, words("ask"))
        assertTrue(receive(live("ask", "blocked", t1, "Release review", "Which branch ships?", "question")).isEmpty())
        assertEquals(null to null, words("ask"))

        // A snapshot that no longer has a record clears it the same way.
        receive(live("plan", "working", t1, "Draft plan", "Reading notes"))
        receive(PaneReport(target, baseline = emptyList()))
        assertEquals("clear", store.records("hostA", target)["plan"]!!.state)
        assertEquals(null to null, words("plan"))
    }

    @Test fun theWordsStayOffTheDiskAndSavedRecordsLoadWithoutThem() {
        store.customize("hostA", target, "Build") { true }
        store.receive("hostA", live("ask", "blocked", t1, "Release review", "Which branch ships?", "question"))
        assertEquals("Release review" to "Which branch ships?", words("ask"))
        val saved = prefs.getString("paneSubscriptions", null)!!
        assertFalse(saved.contains("Release review"))
        assertFalse(saved.contains("Which branch ships?"))

        // After a restart the record is there without its words, and the next snapshot gives them back silently.
        store = PaneAlertStore(prefs)
        assertEquals(SeenReport("blocked", t1, "question"), store.records("hostA", target)["ask"])
        assertTrue(store.receive("hostA", PaneReport(target, baseline = listOf(
            PaneStatusRecord("ask", "blocked", t1, "question", title = "Release review", msg = "Which branch ships?"),
        ))).isEmpty())
        assertEquals("Release review" to "Which branch ships?", words("ask"))

        // Saved records load whether they name words or not, and any words they name are not taken.
        prefs.edit().putString("paneSubscriptions", """[{"token":"t","remote":"hostA",
            "target":{"session":"s1","window":"tab","block":"right"},"label":"Build","blocked":true,"seen":{
            "ask":{"state":"blocked","updatedAt":"$t1","kind":"question","title":"Saved title","msg":"Saved message"},
            "plan":{"state":"working","updatedAt":"$t1"}}}]""").commit()
        store = PaneAlertStore(prefs)
        assertEquals(setOf("ask", "plan"), store.records("hostA", target).keys)
        assertEquals(null to null, words("ask"))
        assertEquals(null to null, words("plan"))
    }
}
