package io.github.yhzion.velo.core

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
        val other = web.copy(rexHost = "host:b")
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(studio, other, true)
        val later = HostStore(prefs).savedForwards
        assertEquals(listOf(web, other), later.of(studio))
        assertEquals(emptyList<SavedForward>(), later.of(laptop))
        assertEquals("""[{"host":"localhost","port":5173,"localPort":41000},{"host":"localhost","port":5173,"localPort":41000,"rexHost":"host:b"}]""",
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

    @Test fun theyLeaveWhenTheirAddressReachesAnotherServer() {
        store.savedForwards.set(laptop, web, true)
        store.setRemoteHostId(lab, "host-new-laptop")
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of("host-new-laptop"))
        store.setRemoteHostId(lab, laptop)
        assertEquals("the person chooses again", emptyList<SavedForward>(), store.savedForwards.of(laptop))
    }

    @Test fun textThatIsNoListRestoresNothing() {
        for (text in listOf("{broken", """[{"host":"localhost","port":5173}]""", """[{"host":"localhost","port":1,"localPort":1,"callbackHost":"127.0.0.1"}]""")) {
            store.saveSavedForwardsText(studio, text)
            assertEquals(text, emptyList<SavedForward>(), store.savedForwards.of(studio))
        }
        store.savedForwards.set(studio, web, true)
        assertEquals(listOf(web), HostStore(prefs).savedForwards.of(studio))
    }

    @Test fun aSignInsForwardHasNothingToSave() {
        val forward = ForwardInfo("block:1", "::1", 3000, 41000, connections = 2, rexHost = "host:b", gone = true)
        assertEquals(SavedForward("::1", 3000, 41000, "host:b"), forward.toSaved())
        assertEquals("[::1]:3000 on another machine", forward.toSaved()!!.listed().label)
        assertNull(forward.copy(callbackHost = "127.0.0.1").toSaved())
    }
}
