package io.github.yhzion.velo.core

import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.HostStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val studio = "https://studio.tailnet.example"
private const val laptop = "https://lab-laptop.tailnet.example"

/** What the phone keeps of the forwards to restore (#1421): for each remote its own, until the remote goes. */
class SavedForwardsTest {
    private val prefs = FakePrefs()
    private val store = HostStore(prefs).also { it.saveRemote("Studio", studio); it.saveRemote("Laptop", laptop) }
    private val web = SavedForward("localhost", 5173, 41000)

    @Test fun eachRemoteKeepsItsOwnAndALaterStoreReadsThem() {
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        val other = web.copy(rexHost = "host:b")
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(studio, other, true)
        val later = HostStore(prefs).savedForwards
        assertEquals(listOf(web, other), later.of(studio))
        assertEquals("by its id too", listOf(web, other), later.of(store.findRemote(studio)!!.id))
        assertEquals(emptyList<SavedForward>(), later.of(laptop))
    }

    @Test fun oneTargetIsKeptOnceAndForgottenWhateverPortOfThePhoneItHas() {
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(studio, web.copy(localPort = 5173), true)
        assertEquals(listOf(web.copy(localPort = 5173)), store.savedForwards.of(studio))
        store.savedForwards.set(studio, web, false)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        assertNull(store.savedForwardsText(studio))
    }

    @Test fun theyLeaveWithTheirRemoteAndAreNotThereWhenItIsSavedAgain() {
        store.savedForwards.set(studio, web, true)
        store.savedForwards.set(laptop, web, true)
        store.removeRemote(store.findRemote(studio)!!.id)
        store.savedForwards.set(studio, web, true)
        store.saveRemote("Studio", studio)
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        assertEquals(listOf(web), store.savedForwards.of(laptop))
    }

    @Test fun textThatIsNoListRestoresNothing() {
        store.saveSavedForwardsText(studio, "{broken")
        assertEquals(emptyList<SavedForward>(), store.savedForwards.of(studio))
        store.savedForwards.set(studio, web, true)
        assertEquals(listOf(web), HostStore(prefs).savedForwards.of(studio))
    }

    @Test fun aSignInsForwardHasNothingToSave() {
        val forward = ForwardInfo("block:1", "::1", 3000, 3000, connections = 2, rexHost = "host:b", gone = true)
        assertEquals(SavedForward("::1", 3000, 3000, "host:b"), forward.toSaved())
        assertEquals("[::1]:3000 on another machine", forward.toSaved()!!.label)
        assertNull(forward.copy(callbackHost = "127.0.0.1").toSaved())
    }
}
