package io.github.yhzion.velo.core

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val studio = "host-studio"
private const val laptop = "host-laptop"

/** What the phone keeps of the forwards to restore (#1421): for each server its own, while a saved remote reaches it. */
class SavedForwardsTest {
    private val prefs = FakePrefs()
    private val store = HostStore(prefs)
    private val web = SavedForward("localhost", 5173, 41000)

    private fun remote(url: String, server: String): String = store.saveRemote("", url)!!.id.also { store.setRemoteHostId(it, server) }

    private val atHome = remote("https://studio.home.example", studio)
    private val onTailnet = remote("https://studio.tailnet.example", studio)
    private val lab = remote("https://lab-laptop.tailnet.example", laptop)

    @Test fun eachServerKeepsItsOwnAndALaterStoreReadsThem() {
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        val other = web.copy(rexHost = "host:b", localPort = 41001)
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(studio, other, true)
        val later = HostStore(prefs).savedForwards
        assertEquals(listOf(web, other), later.of(studio))
        assertEquals(emptyList<SavedForward>(), later.of(laptop))
        assertEquals("""[{"host":"localhost","port":5173,"localPort":41000},{"host":"localhost","port":5173,"localPort":41001,"rexHost":"host:b"}]""",
            store.savedForwardsText(studio))
    }

    @Test fun aServerThatDoesNotSayWhatItIsKeepsNone() {
        for (unknown in listOf(null, "")) {
            store.savedForwards.set(unknown, web, true)
            assertEquals(emptyList<SavedForward>(), store.savedForwards.of(unknown))
        }
    }

    @Test fun oneTargetIsKeptOnOnePortOfThePhoneAndOnlyThatOneIsForgotten() {
        store.savedForwards.set(studio, web, true)
        val moved = web.copy(localPort = 5173)
        store.savedForwards.set(studio, moved, true)
        assertEquals(listOf(moved), store.savedForwards.of(studio))
        store.savedForwards.set(studio, web, false)
        assertEquals("the same target on another port of the phone is another forward", listOf(moved), store.savedForwards.of(studio))
        store.savedForwards.set(studio, moved, false)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        assertNull(store.savedForwardsText(studio))
    }

    /** One port of the phone holds one forward: the one chosen last is restored there. */
    @Test fun onePortOfThePhoneIsKeptForOneForward() {
        store.savedForwards.set(studio, web, true)
        val other = SavedForward("localhost", 3000, 41000, rexHost = "host:b")
        store.savedForwards.set(studio, other, true)
        assertEquals(listOf(other), store.savedForwards.of(studio))
    }

    /** A kill right after the tap must neither bring a stopped port back nor lose one just chosen. */
    @Test fun aChoiceIsWrittenBeforeItIsDone() {
        prefs.flush()
        store.savedForwards.set(studio, web, true)
        prefs.crash()
        assertEquals(listOf(web), HostStore(prefs).savedForwards.of(studio))
        store.savedForwards.set(studio, web, false)
        prefs.crash()
        assertEquals(emptyList<SavedForward>(), HostStore(prefs).savedForwards.of(studio))
    }

    /** A full disk: the choice holds while Velo runs, the person hears that no more is sure, and the next one is written again. */
    @Test fun aChoiceThatCannotBeWrittenIsSaid() {
        store.savedForwards.set(studio, web, true)
        var said = 0
        store.savedForwards.unwritten = { said++ }
        prefs.commitsFail = true
        store.savedForwards.set(studio, web, false)
        assertEquals(1, said)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        prefs.commitsFail = false
        // The person says it again, as with Stop after the switch: it is written now, though nothing else changes.
        store.savedForwards.forget(ForwardInfo("block:1", "localhost", 5173, 41000, server = studio))
        prefs.crash()
        assertEquals(1, said)
        assertEquals(emptyList<SavedForward>(), HostStore(prefs).savedForwards.of(studio))
    }

    @Test fun aRemovalThatCannotBeWrittenIsSaidWhenItWouldBringForwardsBack() {
        var said = 0
        store.savedForwards.unwritten = { said++ }
        store.savedForwards.set(laptop, web, true)
        prefs.commitsFail = true
        store.removeRemote(atHome)
        assertEquals("none were kept for its server", 0, said)
        store.removeRemote(lab)
        assertEquals(1, said)
    }

    @Test fun aRowThatReadTheListReadsItAgainAfterAChange() {
        val row by derivedStateOf { store.savedForwards.of(studio) }
        assertEquals(emptyList<SavedForward>(), row)
        store.savedForwards.set(studio, web, true)
        assertEquals(listOf(web), row)
    }

    @Test fun aChangeIsHeardBeforeAndAfterItIsKept() {
        val heard = mutableListOf<Pair<Boolean, List<SavedForward>>>()
        val watcher = SavedForwards.Watcher { server, forward, kept ->
            assertEquals(studio to web, server to forward)
            heard += kept to store.savedForwards.of(studio)
        }
        store.savedForwards.watch(watcher)
        store.savedForwards.set(studio, web, true)
        assertEquals(listOf(false to emptyList(), true to listOf(web)), heard)
        store.savedForwards.set(studio, web, true)
        store.savedForwards.unwatch(watcher)
        store.savedForwards.set(studio, web, false)
        assertEquals("nothing changed, then nobody listens", 2, heard.size)
    }

    @Test fun theyLeaveWithTheLastRemoteThatReachesTheirServer() {
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(laptop, web, true)
        store.removeRemote(atHome)
        assertEquals("another address still reaches it", listOf(web), store.savedForwards.of(studio))
        store.removeRemote(onTailnet)
        store.savedForwards.set(studio, web, true)
        remote("https://studio.tailnet.example", studio)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        assertEquals(listOf(web), store.savedForwards.of(laptop))
    }

    /** A kill right after the removal must not bring the remote back with its forwards. */
    @Test fun aRemovedRemoteIsGoneBeforeItsRemovalIsDone() {
        store.savedForwards.set(laptop, web, true)
        store.removeRemote(lab)
        prefs.crash()
        assertNull(HostStore(prefs).findRemote(lab))
        assertEquals(emptyList<SavedForward>(), HostStore(prefs).savedForwards.of(laptop))
    }

    /** Connect after a Disconnect asks the address again which server it reaches (#855): the same one still has its forwards. */
    @Test fun theyStayWhileTheirAddressIsAskedAgain() {
        store.savedForwards.set(laptop, web, true)
        store.setRemoteHostId(lab, "")
        assertEquals(listOf(web), store.savedForwards.of(laptop))
        assertEquals(laptop, store.lastServer(store.findRemote(lab)!!))
        store.setRemoteHostId(lab, laptop)
        assertEquals(listOf(web), store.savedForwards.of(laptop))
        // Another server answers, or the remote goes before any does.
        store.setRemoteHostId(lab, "")
        store.setRemoteHostId(lab, "host-new-laptop")
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(laptop))
        store.savedForwards.set("host-new-laptop", web, true)
        store.setRemoteHostId(lab, "")
        store.removeRemote(lab)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of("host-new-laptop"))
    }

    @Test fun theyLeaveWhenTheirAddressReachesAnotherServer() {
        store.savedForwards.set(laptop, web, true)
        store.setRemoteHostId(lab, "host-new-laptop")
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of("host-new-laptop"))
        store.setRemoteHostId(lab, laptop)
        assertEquals("the person chooses again", emptyList<SavedForward>(), store.savedForwards.of(laptop))
    }

    /** The app is killed right after another server answered (#1421): the address can reach the last one again, which must open nothing. */
    @Test fun whatLeavesWithAnotherServerIsWrittenAtOnceAndSaidWhenItCannotBe() {
        var said = 0
        store.savedForwards.unwritten = { said++ }
        store.savedForwards.set(laptop, web, true)
        store.setRemoteHostId(lab, "host-new-laptop")
        prefs.crash()
        val next = HostStore(prefs)
        assertEquals(emptyList<SavedForward>(), next.savedForwards.of(laptop))
        assertEquals("host-new-laptop", next.lastServer(next.findRemote(lab)!!))
        assertEquals(0, said)
        prefs.commitsFail = true
        store.setRemoteHostId(lab, laptop)
        assertEquals("nothing was kept for the one that left", 0, said)
        prefs.commitsFail = false
        store.savedForwards.set(laptop, web, true)
        prefs.commitsFail = true
        store.setRemoteHostId(lab, "host-new-laptop")
        assertEquals(1, said)
    }

    @Test fun textThatIsNoListRestoresNothing() {
        for (text in listOf("{broken", """[{"host":"localhost","port":5173}]""", """[{"host":"localhost","port":1,"localPort":1,"callbackHost":"127.0.0.1"}]""")) {
            store.saveSavedForwardsText(studio, text)
            assertEquals(text, emptyList<SavedForward>(), store.savedForwards.of(studio))
        }
        store.savedForwards.set(studio, web, true)
        assertEquals(listOf(web), HostStore(prefs).savedForwards.of(studio))
    }

    @Test fun aSignInsForwardAndOneOfAnUnknownServerHaveNothingToSave() {
        val forward = ForwardInfo("block:1", "::1", 3000, 41000, connections = 2, rexHost = "host:b", gone = true, server = studio)
        assertEquals(SavedForward("::1", 3000, 41000, "host:b"), forward.toSaved())
        assertEquals("[::1]:3000 on another machine", forward.toSaved()!!.listed().label)
        assertNull(forward.copy(callbackHost = "127.0.0.1").toSaved())
        assertNull(forward.copy(server = null).toSaved())
        store.savedForwards.set(studio, forward.toSaved()!!, true)
        assertEquals(listOf(true, false, false), listOf(forward, forward.copy(server = laptop), forward.copy(server = null)).map(store.savedForwards::restores))
    }

    /** What a question was asked about, by the time it is answered (#1421). */
    @Test fun aForwardIsTheOneMadeAgainForItOnItsServer() {
        val asked = ForwardInfo("block:1", "localhost", 5173, 41000, server = studio)
        val again = asked.copy(block = "block:2")
        assertEquals(listOf(true, true), listOf(asked.copy(connections = 3), again).map { it.isNow(asked) })
        val others = listOf(again.copy(server = laptop), again.copy(localPort = 5173), again.copy(rexHost = "host:b"), again.copy(callbackHost = "127.0.0.1"))
        assertEquals(others.map { false }, others.map { it.isNow(asked) })
        assertEquals("no server says that they are the same", false, again.copy(server = null).isNow(asked.copy(server = null)))
        // Its own tunnel, whose server said since then which one it is. A block of another server can have the same id.
        assertEquals(true, asked.isNow(asked.copy(server = null)))
        assertEquals(listOf(false, false), listOf(asked.copy(server = laptop), asked.copy(port = 3000)).map { it.isNow(asked) })
    }
}
