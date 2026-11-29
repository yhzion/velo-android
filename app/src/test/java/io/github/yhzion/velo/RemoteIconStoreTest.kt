package io.github.yhzion.velo

import io.github.yhzion.velo.core.Remote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Each saved remote's icon and This Device's (#318): kept on the phone, read back from lists saved before icons existed. */
class RemoteIconStoreTest {
    private val url = "https://build-server.tailnet.example"

    @Test fun aListSavedBeforeIconsReadsWithNoIconChosen() {
        val prefs = FakePrefs()
        prefs.edit().putString("remotes", """[{"id":"remote:1","label":"build-server","url":"$url"}]""").apply()
        assertEquals(listOf(Remote("remote:1", "build-server", url, icon = "")), HostStore(prefs).remotes())
    }

    @Test fun anIconHoldsNowAndAtTheNextLaunch() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        val remote = store.saveRemote("build-server", url)!!
        val other = store.saveRemote("nas", "https://nas.tailnet.example")!!
        assertEquals("", remote.icon)

        store.setRemoteIcon(remote.id, "server")

        assertEquals(listOf("server", ""), store.remotes().map { it.icon })
        assertEquals(listOf("server", ""), HostStore(prefs).remotes().map { it.icon })
        // Its name, its URL and its place stay.
        assertEquals(listOf(remote.copy(icon = "server"), other), HostStore(prefs).remotes())
    }

    @Test fun anUnknownRemoteChangesNothing() {
        val prefs = FakePrefs()
        val store = HostStore(prefs)
        store.saveRemote("build-server", url)
        val before = prefs.all
        store.setRemoteIcon("remote:gone", "server")
        assertEquals(before, prefs.all)
    }

    @Test fun renamingKeepsTheIcon() {
        val store = HostStore(FakePrefs())
        val remote = store.saveRemote("build-server", url)!!
        store.setRemoteIcon(remote.id, "storage")
        store.renameRemote(remote.id, "nas")
        assertEquals(Remote(remote.id, "nas", remote.url, "storage"), store.remotes().single())
    }

    @Test fun thisDeviceIsThePhoneUntilTheUserChooses() {
        val prefs = FakePrefs()
        assertEquals("phone", Settings(prefs).deviceIcon)
        // Reading the default writes nothing: a changed default reaches a user who never chose.
        assertFalse(prefs.contains("deviceIcon"))
    }

    @Test fun thisDevicesIconHoldsNowAndAtTheNextLaunch() {
        val prefs = FakePrefs()
        val settings = Settings(prefs)
        settings.saveDeviceIcon("tablet")
        assertEquals("tablet", settings.deviceIcon)
        assertEquals("tablet", Settings(prefs).deviceIcon)
    }
}
