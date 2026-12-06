package io.github.yhzion.velo.ui

import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sidebar's folds as Velo keeps them (#668): the settings read them at start and write each change, so a new
 * [Settings] over the same preferences (a restart) has them; and they cross to the core and back as
 * `native/src/sidebar/Folds.zig` reads and writes them (its own tests use the same text).
 */
class SidebarFoldsStoreTest {
    private val mac = "remote:mac"
    private val nas = "remote:nas"

    @Test fun aRestartHasTheFoldsTheLastRunSaved() {
        val prefs = FakePrefs()
        val before = Settings(prefs).sidebarFolds
        assertTrue("the app's folds outlive the sidebar", before.lasting)
        assertEquals("nothing folded until something is", Folds(), before.value)
        before.set(Folds().withSession(mac, "session:a", true).withSession(mac, "session:b c", true).withSession(nas, "session:a", true)
            .copy(remotes = setOf(nas)))

        val after = Settings(prefs).sidebarFolds.value
        assertEquals(setOf(nas), after.remotes)
        // A session is its remote's: the same id folded on another remote is another fold. An id with a space is whole.
        assertEquals(setOf("session:a", "session:b c"), after.sessionsOf(mac))
        assertEquals(setOf("session:a"), after.sessionsOf(nas))
        assertEquals(setOf("remote:mac session:a", "remote:mac session:b c", "remote:nas session:a"), prefs.getStringSet("foldedSessions", null))
        assertEquals(setOf(nas), prefs.getStringSet("foldedRemotes", null))
    }

    @Test fun anUnfoldIsSavedAndAnEntryWithoutItsRemoteIsNone() {
        val prefs = FakePrefs()
        prefs.edit().putStringSet("foldedSessions", setOf("remote:mac session:a", "session:alone", " session:b")).apply()
        val folds = Settings(prefs).sidebarFolds
        assertEquals(Folds(sessions = mapOf(mac to setOf("session:a"))), folds.value)
        folds.set(folds.value.withSession(mac, "session:a", false))
        assertEquals("the last unfold leaves the remote no entry", Folds(), folds.value)
        assertEquals(Folds(), Settings(prefs).sidebarFolds.value)
    }

    @Test fun aSidebarGivenNoFoldsKeepsItsOwnAndSavesNothing() {
        val folds = SidebarFolds(Folds(remotes = setOf(mac)))
        assertFalse(folds.lasting)
        val state = SidebarState(folds)
        state.collapsed = state.collapsed - mac
        assertEquals(Folds(), folds.value)
        // The same folds again change nothing and write nothing.
        val saved = mutableListOf<Folds>()
        val lasting = SidebarFolds(save = { saved += it })
        lasting.set(Folds())
        lasting.set(Folds(remotes = setOf(nas)))
        lasting.set(Folds(remotes = setOf(nas)))
        assertEquals(listOf(Folds(remotes = setOf(nas))), saved)
    }

    @Test fun theFoldsCrossToTheCoreAsFoldsZigReadsThem() {
        val input = foldsInput(
            listOf(FoldRemote(mac, listOf("session:a")), FoldRemote(nas, null)),
            Folds(remotes = setOf(mac), sessions = mapOf(mac to setOf("session:a"), nas to setOf("session:x"))),
        )
        assertEquals(
            """{"remotes":[{"remote":"remote:mac","sessions":["session:a"]},{"remote":"remote:nas","sessions":null}],""" +
                """"folded":{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:a"},""" +
                """{"remote":"remote:nas","session":"session:x"}]}}""",
            input,
        )
        // The answer `Folds.zig`'s own test expects of it.
        assertEquals(Folds(remotes = setOf(mac), sessions = mapOf(mac to setOf("session:a"))),
            foldsOutput("""{"remotes":["remote:mac"],"sessions":[{"remote":"remote:mac","session":"session:a"}]}"""))
        assertEquals(Folds(), foldsOutput("""{"remotes":[],"sessions":[]}"""))
        assertNull("an answer of another shape is none", foldsOutput("""{"remotes":[]}"""))
        assertNull(foldsOutput("not json"))
    }
}
