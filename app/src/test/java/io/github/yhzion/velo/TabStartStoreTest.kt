package io.github.yhzion.velo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each saved remote's shells and commands for New Tab with… (#672): kept on the phone by the remote's id. */
class TabStartStoreTest {
    private val fish = TabStart("Fish", TabStart.Kind.Shell, "fish")
    private val dev = TabStart("Dev server", TabStart.Kind.Command, "npm run dev")
    private val wsl = TabStart("WSL", TabStart.Kind.Shell, "wsl.exe")

    @Test fun entriesAreKeptPerRemoteInOrderAndReadBackAtTheNextLaunch() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        val nas = store.saveRemote("nas", "https://nas.tailnet.example")!!

        assertTrue(store.addTabStart(build.id, fish))
        assertTrue(store.addTabStart(build.id, dev))
        assertTrue(store.addTabStart(nas.id, wsl))

        assertEquals(listOf(fish, dev), HostStore(prefs).tabStarts(build.id))
        assertEquals(listOf(wsl), HostStore(prefs).tabStarts(nas.id))
    }

    @Test fun anEntryIsTrimmedAndABlankNameIsItsValue() {
        val store = HostStore(FakePrefs())
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        assertTrue(store.addTabStart(build.id, TabStart("  ", TabStart.Kind.Command, "  htop -d 5 ")))
        assertEquals(listOf(TabStart("htop -d 5", TabStart.Kind.Command, "htop -d 5")), store.tabStarts(build.id))
    }

    @Test fun aBlankValueADuplicateOrAnUnknownRemoteAddsNothing() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        store.addTabStart(build.id, fish)
        val before = prefs.all

        assertFalse(store.addTabStart(build.id, TabStart("Empty", TabStart.Kind.Shell, " ")))
        // The same shell under another name is the same entry; the same word as a command is another.
        assertFalse(store.addTabStart(build.id, TabStart("Friendly", TabStart.Kind.Shell, "fish")))
        assertFalse(store.addTabStart("remote:gone", dev))
        assertEquals(before, prefs.all)
        assertTrue(store.addTabStart(build.id, TabStart("fish -c", TabStart.Kind.Command, "fish")))
    }

    @Test fun entriesMoveOnePlaceAndStayAtTheEnds() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        for (s in listOf(fish, dev, wsl)) store.addTabStart(build.id, s)

        store.moveTabStart(build.id, 2, up = true)
        assertEquals(listOf(fish, wsl, dev), HostStore(prefs).tabStarts(build.id))
        store.moveTabStart(build.id, 0, up = false)
        assertEquals(listOf(wsl, fish, dev), HostStore(prefs).tabStarts(build.id))
        store.moveTabStart(build.id, 0, up = true)
        store.moveTabStart(build.id, 2, up = false)
        assertEquals(listOf(wsl, fish, dev), HostStore(prefs).tabStarts(build.id))
    }

    @Test fun removingAnEntryKeepsTheOthers() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        for (s in listOf(fish, dev, wsl)) store.addTabStart(build.id, s)

        store.removeTabStart(build.id, 1)
        store.removeTabStart(build.id, 7)
        assertEquals(listOf(fish, wsl), HostStore(prefs).tabStarts(build.id))
    }

    @Test fun removingTheRemoteRemovesItsEntriesOnly() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val build = store.saveRemote("build", "https://build.tailnet.example")!!
        val nas = store.saveRemote("nas", "https://nas.tailnet.example")!!
        store.addTabStart(build.id, fish)
        store.addTabStart(nas.id, wsl)

        store.removeRemote(build.id)

        assertEquals(emptyList<TabStart>(), HostStore(prefs).tabStarts(build.id))
        assertFalse(prefs.all.keys.any { build.id in it })
        assertEquals(listOf(wsl), HostStore(prefs).tabStarts(nas.id))
    }

    @Test fun anEntrySendsItsValueAsShellOrCommand() {
        assertArrayEquals(arrayOf("session" to "session:a", "shell" to "fish"), newTabWithArgs("session:a", fish))
        assertArrayEquals(arrayOf("session" to null, "command" to "npm run dev"), newTabWithArgs(null, dev))
    }
}
