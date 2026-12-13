package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Test

class TailnetStatusTest {
    @Test fun loggingWarningOnlyExplainsAStoppedNode() {
        val warning = "The local log is misconfigured: tailnet requires logging to be enabled. Remove --no-logs-no-support from tailscaled command line."
        fun status(backend: String, health: String) = parseTailnetStatus("""{"status":{"BackendState":"$backend"$health}}""")
        val warnings = ""","Health":["another warning","$warning"]"""
        assertEquals(TailnetState.NeedsLogs, status("Stopped", warnings))
        assertEquals(TailnetState.Starting, status("Starting", warnings))
        for (health in listOf("", ""","Health":null""", ""","Health":["log unavailable"]""", ""","Health":["${warning.uppercase()}"]""")) {
            assertEquals(TailnetState.Error("the node is stopped"), status("Stopped", health))
        }
    }

    @Test fun lockedOutHealthWarningMapsAnyBackendStateToLockedOutWithTheNodeKey() {
        val key = "nodekey:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        fun locked(backend: String, self: String = ""","Self":{"HostName":"velo","PublicKey":"$key"}""") =
            parseTailnetStatus("""{"status":{"BackendState":"$backend","AuthURL":"https://login.tailscale.com/abc","Health":["$TailnetLockedOutHealth"]$self}}""")
        for (backend in listOf("Running", "NeedsMachineAuth", "Starting", "Stopped", "NeedsLogin", "NoState")) {
            assertEquals(backend, TailnetState.LockedOut(key), locked(backend))
        }
        // Missing, null, or blank Self.PublicKey still produces LockedOut with an empty key.
        assertEquals(TailnetState.LockedOut(""), locked("Running", self = ""))
        assertEquals(TailnetState.LockedOut(""), locked("Running", self = ""","Self":null"""))
        assertEquals(TailnetState.LockedOut(""), locked("Running", self = ""","Self":{"HostName":"velo"}"""))
        assertEquals(TailnetState.LockedOut(""), locked("Running", self = ""","Self":{"PublicKey":"   "}"""))
        val zeroKey = "nodekey:" + "0".repeat(64)
        assertEquals(TailnetState.LockedOut(""), locked("Running", self = ""","Self":{"PublicKey":"$zeroKey"}"""))
    }

    @Test fun stoppedWithLoggingAndLockoutWarningsPrefersNeedsLogs() {
        val key = "nodekey:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val logWarn = "The local log is misconfigured: tailnet requires logging to be enabled. Remove --no-logs-no-support from tailscaled command line."
        for (order in listOf(listOf(logWarn, TailnetLockedOutHealth), listOf(TailnetLockedOutHealth, logWarn))) {
            val health = order.joinToString(",") { "\"$it\"" }
            assertEquals(
                "Stopped with both warnings keeps NeedsLogs so Turn on stays reachable",
                TailnetState.NeedsLogs,
                parseTailnetStatus("""{"status":{"BackendState":"Stopped","Health":[$health],"Self":{"PublicKey":"$key"}}}"""),
            )
            assertEquals(
                "Running with both warnings still maps to LockedOut",
                TailnetState.LockedOut(key),
                parseTailnetStatus("""{"status":{"BackendState":"Running","Health":[$health],"Self":{"PublicKey":"$key"}}}"""),
            )
        }
        // Stopped with only the lockout warning (no logging requirement) still maps to LockedOut.
        assertEquals(
            TailnetState.LockedOut(key),
            parseTailnetStatus("""{"status":{"BackendState":"Stopped","Health":["$TailnetLockedOutHealth"],"Self":{"PublicKey":"$key"}}}"""),
        )
    }

    @Test fun needsMachineAuthWithoutTheLockoutWarningKeepsTheAdminApprovalSentence() {
        for (health in listOf("", ""","Health":null""", ""","Health":[]""", ""","Health":["some other warning"]""")) {
            assertEquals(
                health,
                TailnetState.Error("waiting for the tailnet admin to approve this device"),
                parseTailnetStatus("""{"status":{"BackendState":"NeedsMachineAuth"$health}}"""),
            )
        }
    }

    @Test fun aLockedNodeMovesToRunningOnceTheLockoutWarningClears() {
        val key = "nodekey:abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        val locked = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":["$TailnetLockedOutHealth"],""" +
            """"Self":{"HostName":"velo","DNSName":"velo.tailnet.example.","PublicKey":"$key"}}}"""
        val signed = """{"status":{"BackendState":"Running","TailscaleIPs":["100.64.0.9"],"Health":[],""" +
            """"Self":{"HostName":"velo","DNSName":"velo.tailnet.example.","PublicKey":"$key"}}}"""
        assertEquals(TailnetState.LockedOut(key), parseTailnetStatus(locked))
        assertEquals(TailnetState.Running("velo.tailnet.example", listOf("100.64.0.9")), parseTailnetStatus(signed))
    }

    @Test fun tailnetLockSignCommandAppendsTheRotationKeyWhenKnownAndFallsBackOtherwise() {
        val key = "nodekey:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val rotation = "tlpub:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        assertEquals("tailscale lock sign $key $rotation", tailnetLockSignCommand(key, rotation))
        assertEquals("tailscale lock sign $key $rotation", tailnetLockSignCommand("  $key  ", "  $rotation  "))
        assertEquals("tailscale lock sign $key", tailnetLockSignCommand(key))
        assertEquals("tailscale lock sign $key", tailnetLockSignCommand(key, ""))
        assertEquals("tailscale lock sign $key", tailnetLockSignCommand(key, "   "))
        assertEquals(null, tailnetLockSignCommand(""))
        assertEquals(null, tailnetLockSignCommand("", rotation))
        assertEquals(null, tailnetLockSignCommand("   ", rotation))
        assertEquals(null, tailnetLockSignCommand("nodekey:" + "0".repeat(64), rotation))
    }

    @Test fun lockStatusAddsRotationKeyAndMissingNodeKeyAndFallsBackSilentlyWhenAbsent() {
        val key = "nodekey:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val rotation = "tlpub:fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val locked = TailnetState.LockedOut(key)
        val both = applyTailnetLockStatus(locked, """{"node_key":"$key","public_key":"$rotation"}""") as TailnetState.LockedOut
        assertEquals(TailnetState.LockedOut(key, rotation), both)
        assertEquals("tailscale lock sign $key $rotation", tailnetLockSignCommand(both.nodeKey, both.rotationKey))

        val onlyNode = applyTailnetLockStatus(locked, """{"node_key":"$key","public_key":""}""") as TailnetState.LockedOut
        assertEquals(TailnetState.LockedOut(key, ""), onlyNode)
        assertEquals("tailscale lock sign $key", tailnetLockSignCommand(onlyNode.nodeKey, onlyNode.rotationKey))

        // Status without Self.PublicKey can still pick up both keys from tka/status.
        val filledFromLock = applyTailnetLockStatus(TailnetState.LockedOut(""), """{"node_key":"$key","public_key":"$rotation"}""")
        assertEquals(TailnetState.LockedOut(key, rotation), filledFromLock)

        // Neither key known: command stays null so the "not known yet" sentence is shown.
        val neither = applyTailnetLockStatus(TailnetState.LockedOut(""), """{"node_key":"","public_key":""}""") as TailnetState.LockedOut
        assertEquals(TailnetState.LockedOut("", ""), neither)
        assertEquals(null, tailnetLockSignCommand(neither.nodeKey, neither.rotationKey))

        // Failed, blank, or unreadable lock status leaves the one-argument state intact with no error.
        for (bad in listOf(null, "", "   ", "not json", "[]")) {
            assertEquals(locked, applyTailnetLockStatus(locked, bad))
        }
        // Non-LockedOut states are untouched.
        assertEquals(TailnetState.Running("velo", emptyList()), applyTailnetLockStatus(TailnetState.Running("velo", emptyList()), """{"node_key":"$key","public_key":"$rotation"}"""))

        // All-zero Self.PublicKey is treated as unknown; tka/status node_key is preferred when usable.
        val zeroKey = "nodekey:" + "0".repeat(64)
        val otherKey = "nodekey:1111111111111111111111111111111111111111111111111111111111111111"
        assertEquals(
            TailnetState.LockedOut(key, rotation),
            applyTailnetLockStatus(TailnetState.LockedOut(zeroKey), """{"node_key":"$key","public_key":"$rotation"}"""),
        )
        assertEquals(
            TailnetState.LockedOut(otherKey, rotation),
            applyTailnetLockStatus(TailnetState.LockedOut(key), """{"node_key":"$otherKey","public_key":"$rotation"}"""),
        )
        val zeroBoth = applyTailnetLockStatus(TailnetState.LockedOut(zeroKey), """{"node_key":"$zeroKey","public_key":"$rotation"}""") as TailnetState.LockedOut
        assertEquals(TailnetState.LockedOut("", rotation), zeroBoth)
        assertEquals(null, tailnetLockSignCommand(zeroBoth.nodeKey, zeroBoth.rotationKey))

        // Transient failed read keeps the previous rotation key while the node key matches, and drops it if the key changes.
        val good = TailnetState.LockedOut(key, rotation)
        assertEquals(good, applyTailnetLockStatus(TailnetState.LockedOut(key), null, previous = good))
        assertEquals(good, applyTailnetLockStatus(TailnetState.LockedOut(key), "not json", previous = good))
        assertEquals(TailnetState.LockedOut(otherKey, ""), applyTailnetLockStatus(TailnetState.LockedOut(otherKey), null, previous = good))
        assertEquals(TailnetState.LockedOut("", ""), applyTailnetLockStatus(TailnetState.LockedOut(zeroKey), null, previous = good))
        // A subsequent good read replaces the retained key.
        val nextRotation = "tlpub:1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef"
        assertEquals(
            TailnetState.LockedOut(key, nextRotation),
            applyTailnetLockStatus(TailnetState.LockedOut(key), """{"node_key":"$key","public_key":"$nextRotation"}""", previous = good),
        )
    }

    @Test fun stoppedNodeIsOff() = assertEquals(TailnetState.Off, parseTailnetStatus("{}"))

    @Test fun needsLoginCarriesTheLoginUrl() = assertEquals(
        TailnetState.NeedsLogin("https://login.tailscale.com/abc123"),
        parseTailnetStatus("""{"status":{"BackendState":"NeedsLogin","AuthURL":"https://login.tailscale.com/abc123","Self":null}}"""),
    )

    @Test fun needsLoginBeforeTheUrlIsStarting() = assertEquals(
        TailnetState.Starting,
        parseTailnetStatus("""{"status":{"BackendState":"NeedsLogin","AuthURL":""}}"""),
    )

    private val running = """{"status":{"BackendState":"Running","TailscaleIPs":["192.0.2.9"],"Self":{"HostName":"velo"}}}"""
    private val loginWithoutUrl = """{"status":{"BackendState":"NeedsLogin","AuthURL":""}}"""
    private val loginWithUrl = """{"status":{"BackendState":"NeedsLogin","AuthURL":"https://login.tailscale.com/abc123"}}"""

    @Test fun theFirstStartWithoutAnAddressIsStarting() =
        assertEquals(TailnetState.Starting, parseTailnetStatus(loginWithoutUrl, loggedInBefore = false))

    @Test fun aNodeThatRanAndNeedsLoginAgainWithoutAnAddressIsLoggedOut() {
        var loggedIn = false
        val first = parseTailnetStatus(running, loggedIn)
        assertEquals(TailnetState.Running("velo", listOf("192.0.2.9")), first)
        loggedIn = loggedInSince(loggedIn, first)
        assertEquals(TailnetState.LoggedOut, parseTailnetStatus(loginWithoutUrl, loggedIn))
    }

    @Test fun aNodeThatNeededLoginWithAnAddressAndThenLostItIsLoggedOut() {
        val first = parseTailnetStatus(loginWithUrl, loggedInBefore = false)
        assertEquals(TailnetState.LoggedOut, parseTailnetStatus(loginWithoutUrl, loggedInSince(false, first)))
    }

    @Test fun needsLoginWithAnAddressIsNeedsLoginWhateverCameBefore() {
        for (before in listOf(false, true))
            assertEquals(TailnetState.NeedsLogin("https://login.tailscale.com/abc123"), parseTailnetStatus(loginWithUrl, before))
    }

    @Test fun onlyRunningAndNeedsLoginWithAnAddressCountAsLoggedIn() {
        assertEquals(true, loggedInSince(false, TailnetState.Running("n", emptyList())))
        assertEquals(true, loggedInSince(false, TailnetState.NeedsLogin("https://login.example/abc123")))
        for (now in listOf(TailnetState.Off, TailnetState.Starting, TailnetState.Error("x")))
            assertEquals(now.toString(), false, loggedInSince(false, now))
    }

    @Test fun beingLoggedOutDoesNotForgetThatTheNodeWasLoggedIn() {
        assertEquals(true, loggedInSince(true, TailnetState.LoggedOut))
        assertEquals(true, loggedInSince(true, TailnetState.Starting))
    }

    @Test fun runningHasNameAndAddresses() = assertEquals(
        TailnetState.Running("velo.tailnet.example", listOf("192.0.2.9", "2001:db8:1::9")),
        parseTailnetStatus(
            """{"status":{"BackendState":"Running","TailscaleIPs":["192.0.2.9","2001:db8:1::9"],""" +
                """"Self":{"HostName":"velo","DNSName":"velo.tailnet.example."}}}""",
        ),
    )

    @Test fun aNodeStillStartingIsStarting() = assertEquals(
        TailnetState.Starting,
        parseTailnetStatus("""{"status":{"BackendState":"NoState"}}"""),
    )

    @Test fun anUnreadableStatusIsAnError() = assertEquals(
        TailnetState.Error("Velo couldn't read the node status."),
        parseTailnetStatus("""{"statusError":"register at https://hs.example/register/private","status":null}"""),
    )
}

class LogoutFailedStateTest {
    @Test fun theReasonSurvivesClosingTheTemporaryNode() = assertEquals(
        TailnetState.Error("Logout failed. Velo couldn't reach the control server. Check your connection and try again."),
        logoutFailedState(LogoutFailure.Control),
    )
}

class RedialTest {
    private val running = TailnetState.Running("velo.tailnet.example", listOf("192.0.2.9"))
    private val login = TailnetState.NeedsLogin("https://login.example/abc123")

    @Test fun aNodeThatComesToRunRedialsEveryConnection() {
        for (was in listOf(TailnetState.Off, TailnetState.Starting, login, TailnetState.LockedOut("nodekey:abc"), TailnetState.Error("x")))
            assertEquals(was.toString(), Redial.All, redialOn(was, running))
    }

    @Test fun aRunningNodeWithNewAddressesRedialsNothing() =
        assertEquals(Redial.None, redialOn(running, running.copy(ips = listOf("192.0.2.10"))))

    @Test fun aNodeThatStopsStartingWithoutRunningLetsTheWaitingOnesDial() {
        for (now in listOf(login, TailnetState.LockedOut("nodekey:abc"), TailnetState.Error("the node is stopped"), TailnetState.Off))
            assertEquals(now.toString(), Redial.Waiting, redialOn(TailnetState.Starting, now))
    }

    @Test fun aNodeThatStartsOrLeavesRunningRedialsNothing() {
        assertEquals(Redial.None, redialOn(TailnetState.Off, TailnetState.Starting))
        assertEquals(Redial.None, redialOn(running, TailnetState.Starting))
        assertEquals(Redial.None, redialOn(running, TailnetState.Off))
        assertEquals(Redial.None, redialOn(login, TailnetState.Error("x")))
    }
}
