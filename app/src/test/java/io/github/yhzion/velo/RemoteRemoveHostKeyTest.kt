package io.github.yhzion.velo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.core.SshRouteDraft
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

private const val studio = "ssh://alice@studio.example:2222"
private const val studioOtherUser = "ssh://root@studio.example:2222"
private const val studioOtherPort = "ssh://alice@studio.example:2223"
private const val studioHostPort = "studio.example:2222"
private const val macHostPort = "mac.example:2222"
private const val trusted = "ssh-ed25519 SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"

/**
 * R74.11 of the Rex releases: removing a host forgets its trusted SSH host key unless another saved host
 * reaches the same computer (#795). The key is kept by `host:port` and shared by every login to that
 * computer, so it goes only with the last remote that would land there, and the next login to that
 * computer asks to trust its key again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
class RemoteRemoveHostKeyTest {
    private lateinit var context: Context
    private lateinit var app: AppController

    @Before fun start() {
        context = ApplicationProvider.getApplicationContext()
        app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
    }

    @After fun stop() {
        if (::app.isInitialized) app.destroy()
    }

    /** Every value the phone keeps for SSH logins, as one text: a removal that forgets nothing leaves it the same. */
    private fun sshPrefsText(): String =
        context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE).all.entries.joinToString("\n") { (k, v) -> "$k=$v" }

    @Test fun removingTheOnlyRemoteOfAComputerForgetsItsHostKey() {
        app.addRemote("Studio", studio)
        app.sshSecrets.trustHostKey(studioHostPort, trusted)
        app.sshSecrets.trustHostKey(macHostPort, trusted)

        app.removeRemote(app.saved.single().id)

        assertNull("the key of the removed remote's computer goes", app.sshSecrets.hostKey(studioHostPort))
        assertEquals("another computer's key stays", trusted, app.sshSecrets.hostKey(macHostPort))
    }

    @Test fun removingOneOfTwoRemotesToTheSameComputerKeepsItsHostKey() {
        // The same host and port under another user: one key, one computer, so the key stays for the other.
        app.addRemote("Studio", studio)
        app.addRemote("Studio root", studioOtherUser)
        app.sshSecrets.trustHostKey(studioHostPort, trusted)

        app.removeRemote(app.saved.first { it.url == studio }.id)

        assertEquals(listOf(studioOtherUser), app.saved.map { it.url })
        assertEquals("the other saved remote reaches the same computer, so its key stays", trusted, app.sshSecrets.hostKey(studioHostPort))

        // Its last remote now: the key goes with it.
        app.removeRemote(app.saved.single().id)
        assertNull(app.sshSecrets.hostKey(studioHostPort))
    }

    @Test fun removingARemoteThatIsNotAnSshLoginForgetsNoHostKey() {
        // Its authority spells the very `host:port` the trusted key is kept under, and no ssh remote is left there: a
        // rule that reads the authority without asking whether the remote is an ssh login would forget a key this
        // remote never used.
        app.addRemote("Web", "https://studio.example:2222")
        app.sshSecrets.trustHostKey(studioHostPort, trusted)
        app.sshSecrets.trustHostKey(macHostPort, trusted)
        val before = sshPrefsText()

        app.removeRemote(app.saved.single().id)

        assertEquals(emptyList<String>(), app.saved.map { it.url })
        assertEquals("nothing the phone keeps for SSH logins changed", before, sshPrefsText())
        assertEquals("an https remote keeps every host key", trusted, app.sshSecrets.hostKey(studioHostPort))
    }

    @Test fun anotherPortOfTheSameComputerIsNotTheSameHostKey() {
        // The key is kept by host and port, so a remote on another port of that host is another key: it keeps none.
        app.addRemote("Studio", studio)
        app.addRemote("Studio 2223", studioOtherPort)
        app.sshSecrets.trustHostKey(studioHostPort, trusted)

        app.removeRemote(app.saved.first { it.url == studio }.id)

        assertNull("another port is not the same computer", app.sshSecrets.hostKey(studioHostPort))
        assertEquals(listOf(studioOtherPort), app.saved.map { it.url })
    }

    @Test fun theRuleNamesTheHostPortOnlyForTheLastRemoteThatReachesIt() {
        assertEquals(studioHostPort, forgottenHostPort(studio, emptyList()))
        assertNull("a saved remote to the same user and port keeps it", forgottenHostPort(studio, listOf(Remote("remote:a", "A", studio))))
        assertNull("so does another user's", forgottenHostPort(studio, listOf(Remote("remote:b", "B", studioOtherUser))))
        assertEquals("another port is another key", studioHostPort, forgottenHostPort(studio, listOf(Remote("remote:c", "C", studioOtherPort))))
        assertEquals("another computer is another key", studioHostPort, forgottenHostPort(studio, listOf(Remote("remote:d", "D", "ssh://alice@mac.example:2222"))))
        assertNull("an https remote forgets no host key", forgottenHostPort("https://web.example.com", emptyList()))
        assertNull("a socket path is not an ssh login", forgottenHostPort("/tmp/rex.sock", emptyList()))
        // A remaining remote whose route reaches it as a jump host keeps it too (#887): the chain through it goes on
        // using the key and the password saved for that login. Named as typed, without the scheme, it counts the same.
        val lab = Remote("remote:lab", "Lab", "ssh://alice@lab.example")
        val viaStudio = { url: String -> if (url == lab.url) listOf("alice@" + studioHostPort) else emptyList() }
        assertNull("a remaining remote's route names it", forgottenHostPort(studio, listOf(lab), viaStudio))
        assertEquals("a route that names another host of it does not", "studio.example:2223", forgottenHostPort(studioOtherPort, listOf(lab), viaStudio))
        assertEquals("one no remaining route names is forgotten", studioHostPort, forgottenHostPort(studio, listOf(lab)) { emptyList() })
        // The password saved for a login is kept only while a saved remote still uses that login: the login itself, or
        // the jump host of a saved remote's route (#887). A password is saved per login, user included: another user's
        // remote to the same computer keeps the key, not this password.
        assertTrue("another user's remote to the same computer keeps the key, not this login's password",
            forgetsSavedPassword(studio, listOf(Remote("remote:root", "Root", studioOtherUser))) { emptyList() })
        assertTrue("a route naming another user of it keeps neither",
            forgetsSavedPassword(studio, listOf(lab)) { listOf(studioOtherUser) })
        assertFalse("a route naming the login itself keeps it", forgetsSavedPassword(studio, listOf(lab)) { listOf(studio) })
        assertFalse("the login itself, saved still, keeps it", forgetsSavedPassword(studio, listOf(Remote("remote:a", "A", studio))) { emptyList() })
        assertTrue("with no remote using the login", forgetsSavedPassword(studio, listOf(lab)) { emptyList() })
        assertTrue("a login whose host:port cannot be computed", forgetsSavedPassword("/tmp/rex.sock", emptyList()) { emptyList() })
    }

    @Test fun removingAJumpHostsOwnRemoteKeepsItsKeyWhileAnotherRemotesRouteNamesIt() {
        app.addRemote("Studio", studio)
        app.addRemote("Lab", "ssh://alice@lab.example", SshRouteDraft(jumps = listOf(studio)))
        app.sshSecrets.trustHostKey(studioHostPort, trusted)

        app.removeRemote(app.saved.first { it.url == studio }.id)

        assertNull("only its own remote is gone", app.saved.firstOrNull { it.url == studio })
        assertEquals("the jump host's key stays for the route that names it", trusted, app.sshSecrets.hostKey(studioHostPort))

        // The last remote reached through it gone, the key goes.
        app.removeRemote(app.saved.single().id)
        assertNull(app.sshSecrets.hostKey(studioHostPort))
    }

    @Test fun aRemovedRemoteKeepsItsSavedPasswordOnlyWhileARemainingRemoteUsesItsLogin() {
        val prefs = context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE)
        // A password as the app keeps it, without the Keystore: what hasPassword reads is this entry.
        fun savePassword() = prefs.edit().putString("ssh:password:$studio", "kept").commit()
        app.addRemote("Studio", studio)
        app.addRemote("Lab", "ssh://alice@lab.example", SshRouteDraft(jumps = listOf(studio)))
        savePassword()

        // Removed while Lab's route names its login: the password stays for the chain through it.
        app.removeRemote(app.saved.single { it.url == studio }.id)
        assertTrue("a remaining route names the login", app.sshSecrets.hasPassword(studio))

        // The last remote whose route names the login gone, it goes.
        app.removeRemote(app.saved.single().id)
        assertFalse(app.sshSecrets.hasPassword(studio))

        // Removed while only another user's remote to the same computer is left: that is another login.
        app.addRemote("Studio", studio)
        app.addRemote("Studio, root", studioOtherUser)
        savePassword()
        app.removeRemote(app.saved.single { it.url == studio }.id)
        assertEquals(listOf(studioOtherUser), app.saved.map { it.url })
        assertFalse("another user's remote keeps the key, not this login's password", app.sshSecrets.hasPassword(studio))
    }

    @Test fun sshQuestionsLogsThroughTheAppLogSink() {
        ShadowLog.clear()
        val prefs = context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString("ssh:password:$studio", "kept").commit()
        // A key login (hostkey question, no password question) forgets the saved password and logs why to velo.ssh.
        app.sshQuestions.handle(listOf(SshQuestion(1, "hostkey", studio, studioHostPort, keyType = "ssh-ed25519", fingerprint = "SHA256:abc")))
        app.sshQuestions.connected(studio)
        val messages = ShadowLog.getLogsForTag("velo.ssh").map { it.msg }
        assertTrue("expected key-login log in velo.ssh, got $messages", messages.any { it.contains("saved password forgotten") })
    }

    @Test fun removingARemoteForgetsItsHopLoginPasswordThoughAnotherUserKeepsTheHostKey() {
        val prefs = context.getSharedPreferences(SshSecrets.PREFS, Context.MODE_PRIVATE)
        val opsBastion = "ssh://ops@bastion.example"
        val rootBastion = "ssh://root@bastion.example"
        val bastionHostPort = "bastion.example:22"
        val labUrl = "ssh://alice@lab.example"
        val lab2Url = "ssh://alice@lab2.example"
        fun saveHopPassword() = prefs.edit().putString("ssh:password:$opsBastion", "kept").commit()

        // Review 3 P2 scenario: Lab (route [ops@bastion]) + Root (ssh://root@bastion). Removing Lab keeps bastion:22's
        // host key for Root, but forgets ops@bastion's password because no remaining remote or route uses ops@bastion.
        app.addRemote("Lab", labUrl, SshRouteDraft(jumps = listOf("ops@bastion.example")))
        app.addRemote("Root", rootBastion)
        app.sshSecrets.trustHostKey(bastionHostPort, trusted)
        saveHopPassword()
        app.removeRemote(app.saved.single { it.url == labUrl }.id)
        assertEquals("Root still reaches bastion:22, so its host key stays", trusted, app.sshSecrets.hostKey(bastionHostPort))
        assertFalse("no remaining remote or route uses ops@bastion", app.sshSecrets.hasPassword(opsBastion))

        // While another saved remote's route still names ops@bastion, removing Lab keeps ops@bastion's password;
        // removing that last remote forgets it even though Root still keeps bastion:22's host key.
        app.addRemote("Lab", labUrl, SshRouteDraft(jumps = listOf("ops@bastion.example")))
        app.addRemote("Lab2", lab2Url, SshRouteDraft(jumps = listOf("ops@bastion.example")))
        saveHopPassword()
        app.removeRemote(app.saved.single { it.url == labUrl }.id)
        assertTrue("Lab2's route still names ops@bastion", app.sshSecrets.hasPassword(opsBastion))
        app.removeRemote(app.saved.single { it.url == lab2Url }.id)
        assertEquals("Root still keeps bastion:22's host key", trusted, app.sshSecrets.hostKey(bastionHostPort))
        assertFalse("last route naming ops@bastion is gone", app.sshSecrets.hasPassword(opsBastion))
    }
}
