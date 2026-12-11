package io.github.yhzion.velo

import io.github.yhzion.velo.core.Remote
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val hopRemote = "ssh://alice@studio.example:2222"
private const val hopBastion = "ssh://ops@bastion.example"
private const val hopBastionPort = "bastion.example:22"
private const val hopFingerprint = "SHA256:47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU"
private const val hopPasswordText = "Enter the SSH password for ops on bastion.example."

/**
 * The pool's questions, as rexssh.Queue keeps them: each waits until it is answered or the pool takes it back. A test
 * gives them in order ([ask]), each with an id of its own; each key install is kept with the login it is for.
 */
private class HopQuestionPool : SshPool {
    private var last = 0L
    private val waiting = LinkedHashMap<Long, SshQuestion>()
    val answers = mutableListOf<Triple<Long, String, Boolean>>()
    val installs = mutableListOf<Pair<String, Long>>()

    fun ask(question: SshQuestion): SshQuestion = question.copy(id = ++last).also { waiting[it.id] = it }

    override fun questions(): String = Json.encodeToString(waiting.values.toList())
    override fun answer(id: Long, answer: String, ok: Boolean): Boolean {
        answers += Triple(id, answer, ok)
        return waiting.remove(id) != null
    }
    override fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int {
        installs += target to loginId
        return 0
    }
}

private class HopNotices : SshQuestions.Notices {
    val asked = mutableListOf<SshQuestion>()
    val cleared = mutableListOf<String>()
    override fun ask(question: SshQuestion) { asked += question }
    override fun clear(target: String) { cleared += target }
}

/**
 * A jump host's login on the app's side (#887): the pool logs in to the bastion for the remote reached through it, and
 * asks the bastion's questions under the bastion's own login. They are the remote's to have asked, answered and told of,
 * as long as a remote under way needs the bastion's login.
 */
class SshJumpHostQuestionsTest {
    private val pool = HopQuestionPool()
    private val secrets = SshSecrets(FakePrefs(), FakeSealer(), FakeKeys())
    private val notices = HopNotices()

    /** The questions of an app whose remotes [needing], and no others, have a connection open that needs the bastion's login. */
    private fun questions(vararg needing: String) = SshQuestions(pool, secrets, notices, background = { it.run() },
        through = { login -> if (login == hopBastion) needing.toList() else emptyList() })

    @Test fun aJumpHostsQuestionIsAskedForTheRemoteReachedThroughIt() {
        // The bastion is a saved remote the user disconnected: its own login is closed, and on its own its question is dropped.
        val noRoute = SshQuestions(pool, secrets, notices)
        noRoute.disconnected(hopBastion)
        pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 7))
        noRoute.poll()
        assertNull(noRoute.pending.value)
        pool.answer(1, "", false) // the closed login's question is got rid of, as the pool does

        // A remote under way is reached through the bastion: the question of its chain is asked.
        val questions = questions(hopRemote)
        questions.disconnected(hopBastion)
        val asked = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 7))
        questions.poll()
        assertEquals(asked, questions.pending.value)
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
        assertEquals(listOf(asked), notices.asked)
    }

    @Test fun withNoRemoteUnderWayBehindItAJumpHostsQuestionIsNotAsked() {
        val questions = questions(hopRemote)
        questions.disconnected(hopBastion)
        questions.disconnected(hopRemote)
        val key = pool.ask(SshQuestion(0, "hostkey", hopBastion, hopBastionPort, keyType = "ssh-ed25519", fingerprint = hopFingerprint))
        pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText))
        // A list read now is handled now: nothing is answered, asked or noticed for the bastion.
        questions.handle(parseQuestions(pool.questions())!!, questions.loginsNow())
        assertNull(questions.pending.value)
        assertTrue(notices.asked.isEmpty())
        assertTrue(pool.answers.isEmpty())

        // The remote is opened again: the bastion's questions are its login's again.
        questions.opened(hopRemote)
        questions.poll()
        assertEquals(key, questions.pending.value)
    }

    @Test fun aRemoteThatConnectedTellsItsJumpHostsSo() {
        val questions = questions(hopRemote)
        // The bastion's key is the user's to trust, and its password to give: to save once it logged in, and to install
        // the phone key with.
        val key = pool.ask(SshQuestion(0, "hostkey", hopBastion, hopBastionPort, keyType = "ssh-ed25519", fingerprint = hopFingerprint))
        questions.poll()
        questions.answer(key.id, "", ok = true, savePassword = false, installKey = false)
        assertEquals(Triple(key.id, SSH_TRUST, true), pool.answers.last())
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 9))
        questions.poll()
        questions.answer(password.id, "s3cret", ok = true, savePassword = true, installKey = true)
        assertFalse(secrets.hasPassword(hopBastion)) // a password is kept only once it logged in

        // The remote connected, so the bastion's login did: the password is saved, and the key installed on that login.
        questions.connected(hopRemote, hops = listOf(hopBastion))
        assertEquals("s3cret", secrets.password(hopBastion))
        assertEquals(listOf(hopBastion to 9L), pool.installs)
        // Told again, nothing happens twice.
        questions.connected(hopRemote, hops = listOf(hopBastion))
        assertEquals(1, pool.installs.size)
    }

    @Test fun aRemoteTakenAwaySettlesTheJumpHostNoRemoteNeedsAnyMore() {
        val questions = questions(hopRemote)
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))
        questions.poll()
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)

        // The remote is disconnected while the bastion's question waits: the pool drops the login the remote's chain made
        // to the bastion, and its question and its wait go with it.
        questions.disconnected(hopRemote, hops = listOf(hopBastion))
        assertNull(questions.pending.value)
        assertTrue(questions.needsAnswer.value.isEmpty())
        assertEquals(listOf(hopRemote, hopBastion), notices.cleared) // the remote's own, and the bastion's
        // A list read before, handled now, asks it for nobody.
        questions.handle(listOf(password), questions.loginsNow())
        assertNull(questions.pending.value)
    }

    @Test fun aJumpHostAnotherRemoteIsReachedThroughKeepsItsQuestion() {
        val other = "ssh://bob@inner.example"
        val questions = questions(hopRemote, other)
        pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText))
        questions.poll()
        assertNotNull(questions.pending.value)

        // One of the two remotes goes: the other still waits for the answer.
        questions.disconnected(hopRemote, hops = listOf(hopBastion))
        assertNotNull(questions.pending.value)
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
        // The last one goes.
        questions.disconnected(other, hops = listOf(hopBastion))
        assertNull(questions.pending.value)
        assertTrue(questions.needsAnswer.value.isEmpty())
    }

    @Test fun aJumpHostThatIsARemoteUnderWayKeepsItsOwnQuestion() {
        // The bastion is a remote under way itself, beside the one reached through it.
        val questions = questions(hopRemote, hopBastion)
        pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText))
        questions.poll()
        // The remote through the bastion is removed; the bastion's own remote is under way, and waits for the answer.
        questions.removed(hopRemote, hops = listOf(hopBastion))
        assertNotNull(questions.pending.value)
        questions.disconnected(hopBastion)
        assertNull(questions.pending.value)
    }

    @Test fun theRemoteOfALoginIsTheOneWhoseAddressItIsOrTheFirstOneReachedThroughIt() {
        val lab = Remote(id = "remote:lab", label = "Lab", url = hopRemote)
        val web = Remote(id = "remote:web", label = "Web", url = "https://web.example")
        val saved = listOf(lab, web)
        val hopsOf = { url: String -> if (url == hopRemote) listOf(hopBastion) else emptyList() }
        assertEquals(web, remoteOfLogin("https://web.example", saved, hopsOf))
        assertEquals(lab, remoteOfLogin(" SSH://alice@Studio.Example:2222 ", saved, hopsOf))
        assertEquals(lab, remoteOfLogin(hopBastion, saved, hopsOf)) // the remote reached through the bastion
        assertNull(remoteOfLogin("ssh://ops@other.example", saved, hopsOf))
        assertNull(remoteOfLogin(hopBastion, listOf(web), hopsOf))
        // A remote whose own address it is comes first, whoever else is reached through it.
        val both = listOf(Remote(id = "remote:bastion", label = "Bastion", url = hopBastion), lab)
        assertEquals("Bastion", remoteOfLogin(hopBastion, both, hopsOf)?.label)
        // One with a connection open comes first, of either kind: that remote raised the question and is under way, and a
        // notice naming one that is not would offer to connect that one.
        val idle = Remote(id = "remote:idle", label = "Idle", url = "ssh://alice@idle.example")
        val idleHops = { url: String -> if (url == hopRemote || url == idle.url) listOf(hopBastion) else emptyList() }
        assertEquals("Idle, none being connected", "Idle", remoteOfLogin(hopBastion, listOf(idle, lab), idleHops)?.label)
        assertEquals("Lab", remoteOfLogin(hopBastion, listOf(idle, lab), idleHops) { it == lab }?.label)
        assertEquals("Lab, the bastion's own remote not being connected", "Lab", remoteOfLogin(hopBastion, both, hopsOf) { it == lab }?.label)
    }

    @Test fun aJumpHostsQuestionReadBeforeItsRemoteWasDisconnectedIsAskedForNobody() {
        // The bastion is typed: it has no remote of its own whose closing would say that its login is no login under way.
        val questions = questions(hopRemote)
        questions.opened(hopRemote)
        val atRead = questions.loginsNow()
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))

        // The remote is disconnected after that read and before it is handled (#630): the question is asked for nobody,
        // and waits for no answer.
        questions.disconnected(hopRemote, hops = listOf(hopBastion))
        questions.handle(listOf(password), atRead)
        assertNull(questions.pending.value)
        assertTrue(questions.needsAnswer.value.isEmpty())
        assertTrue(notices.asked.isEmpty())

        // Connected again, a chain through the bastion asks its own question.
        questions.opened(hopRemote)
        questions.handle(listOf(password.copy(id = 7)), questions.loginsNow())
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
    }

    @Test fun aLateAnswerReconnectsTheRemoteThatRaisedTheQuestionNotTheHop() {
        val reconnected = mutableListOf<String>()
        val questions = SshQuestions(pool, secrets, notices, background = { it.run() },
            reconnect = { reconnected += it },
            through = { login -> if (login == hopBastion) listOf(hopRemote) else emptyList() },
            remoteOf = { target -> if (target == hopBastion) hopRemote else null })
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))
        questions.poll()
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)

        // The pool took the question back (its connection ended) before the person answered.
        pool.answer(password.id, "", false)
        questions.answer(password.id, "seekrit", ok = true, savePassword = true, installKey = false)
        assertEquals(listOf(hopRemote), reconnected)
    }

    @Test fun aJumpHostsQuestionStaysForTheRemoteStillReachedThroughItWhenTheHopOwnRemoteIsDisconnected() {
        // The bastion is a remote too, and under way; the password asked under its name is waited for by the other
        // remote's chain through it.
        val open = mutableListOf(hopBastion, hopRemote)
        val questions = SshQuestions(pool, secrets, notices, background = { it.run() },
            through = { login -> if (login == hopBastion) open.toList() else emptyList() })
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))
        questions.poll()
        assertEquals(hopBastion, questions.pending.value?.target)

        // The bastion's own remote is disconnected, as the person may do seeing the question under its name: the
        // question cannot be told from the chain's, and is left for the remote still reached through the bastion.
        open -= hopBastion
        questions.disconnected(hopBastion)
        assertEquals(hopBastion, questions.pending.value?.target)
        assertTrue(hopBastion in questions.needsAnswer.value)
        assertFalse(pool.answers.toString(), pool.answers.any { !it.third })

        // The last remote through it gone: what is asked under its name is declined.
        open -= hopRemote
        questions.disconnected(hopRemote, hops = listOf(hopBastion))
        assertNull(questions.pending.value)
        assertEquals(listOf(Triple(password.id, "", false)), pool.answers)
    }

    @Test fun aJumpHostsQuestionIsAskedThoughTheRouteNoLongerNamesItOnceTheRemoteCameBack() {
        // The typed bastion was closed with an earlier disconnect of the remote. The remote is opened again, and the chain
        // of its next dial goes by the route as it was then and asks the bastion's password; meanwhile the bastion is
        // taken out of the route, so no remote under way needs its login by the store's lights.
        val open = mutableListOf<String>()
        val questions = SshQuestions(pool, secrets, notices, background = { it.run() },
            through = { login -> if (login == hopBastion) open.toList() else emptyList() })
        questions.disconnected(hopRemote, hops = listOf(hopBastion))
        questions.opened(hopRemote, listOf(hopBastion))
        open += hopRemote
        val atRead = questions.loginsNow()
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))
        open -= hopRemote

        questions.handle(listOf(password), atRead)
        assertEquals(hopBastion, questions.pending.value?.target)
        assertTrue(hopBastion in questions.needsAnswer.value)
    }

    @Test fun aWithdrawnQuestionOfADisconnectedJumpHostSettlesNeedsAnswerAndNotice() {
        // Gate (a jump host of Lab) is asking its own password while Lab is open (e.g. already connected).
        // Disconnecting Gate leaves the question alone because Lab rides through it; once the pool's Forget withdraws
        // Gate's own question, the next poll settles needsAnswer and clears its notification (#887 review 3, P3).
        val open = mutableListOf(hopBastion, hopRemote)
        val questions = SshQuestions(pool, secrets, notices, background = { it.run() },
            through = { login -> if (login == hopBastion) open.toList() else emptyList() })
        val password = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, loginId = 3))
        questions.poll()
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
        assertEquals(listOf(password), notices.asked)

        open -= hopBastion
        questions.disconnected(hopBastion)
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
        assertTrue("not settled yet while the question may be Lab's", notices.cleared.isEmpty())

        // The pool's Forget withdraws Gate's own login's question (Lab did not ask it): next poll settles Gate.
        pool.answer(password.id, "", false)
        questions.poll()
        assertNull(questions.pending.value)
        assertTrue("needsAnswer must not linger on Gate after its question was withdrawn", questions.needsAnswer.value.isEmpty())
        assertEquals(listOf(hopBastion), notices.cleared)

        // Reconnecting Gate starts clean with no stale needsAnswer.
        questions.opened(hopBastion)
        open += hopBastion
        assertTrue(questions.needsAnswer.value.isEmpty())

        // By contrast, a non-disconnected remote whose question the pool withdraws (a Retry, #786) stays in needsAnswer.
        val retry = pool.ask(SshQuestion(0, "password", hopBastion, hopPasswordText, retry = true, loginId = 4))
        questions.poll()
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
        pool.answer(retry.id, "", false)
        questions.poll()
        assertEquals(setOf(hopBastion), questions.needsAnswer.value)
    }
}
