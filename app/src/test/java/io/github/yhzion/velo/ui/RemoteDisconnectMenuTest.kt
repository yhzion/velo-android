package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The menus of a remote the user disconnected (#630): what they offer, in which order, and what its row and the offer
 * say. The lists are the pure functions of [MenuModel]; how the sidebar and Settings act on them is
 * [RemoteDisconnectUiTest].
 */
class RemoteDisconnectMenuTest {

    @Test
    fun aConnectedRemoteOffersDisconnectAfterDetailsAndBeforeRemove() {
        for (status in listOf("connected", "idle", "reconnecting", "error")) {
            val menu = remoteMenu(status, removed = false, ssh = true, up = true, down = true)
            val last = menu.takeLast(3)
            assertEquals(status, listOf(RemoteAction.Details, RemoteAction.Disconnect, RemoteAction.Remove), last.map { it.action })
            assertEquals(status, listOf("SSH details", "Disconnect", "Remove Remote…"), last.map { it.label })
            // Disconnect asks nothing, and needs no connection: it loses nothing.
            assertTrue(status, last[1].enabled)
        }
        // The saved list in Settings has it in the same place.
        val saved = savedRemoteMenu(ssh = false, up = false, down = false)
        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Disconnect", "Remove Remote…"), saved.map { it.label })
        assertTrue(saved.single { it.action == RemoteAction.Disconnect }.enabled)
    }

    @Test
    fun aDisconnectedRemoteOffersConnectAndNoNewSessionAndNoDisconnect() {
        // Whatever a state would say of it: a disconnected remote has no connection.
        for (status in listOf("connected", "idle", "error")) {
            val menu = remoteMenu(status, removed = false, up = true, down = true, disconnected = true)
            assertEquals(status, listOf(RemoteAction.Rename, RemoteAction.ChangeIcon, RemoteAction.MoveUp, RemoteAction.MoveDown,
                RemoteAction.Details, RemoteAction.Connect, RemoteAction.Remove), menu.map { it.action })
            assertEquals(status, listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "Details", "Connect", "Remove Remote…"), menu.map { it.label })
            assertTrue(status, menu.all { it.enabled })
        }
        // In Settings, the same without the move's places to go.
        assertEquals(listOf("Rename…", "Change Icon…", "Move Up", "Move Down", "SSH details", "Connect", "Remove Remote…"),
            savedRemoteMenu(ssh = true, up = true, down = true, disconnected = true).map { it.label })
        // Only Disconnect and New Session give way to Connect: everything else a connected remote's menu holds stays.
        val connected = remoteMenu("connected", removed = false, up = true, down = true).map { it.action }
        val disconnected = remoteMenu("connected", removed = false, up = true, down = true, disconnected = true).map { it.action }
        assertEquals(listOf(RemoteAction.NewSession, RemoteAction.Disconnect), connected - disconnected)
        assertEquals(listOf(RemoteAction.Connect), disconnected - connected)
    }

    @Test
    fun theRemovedRemoteHasNoMenuHoweverItIsAsked() {
        assertTrue(remoteMenu("connected", removed = true, disconnected = true).isEmpty())
    }

    @Test
    fun aDisconnectedRowSaysDisconnectedWhateverItsStateWouldSay() {
        for (status in listOf("idle", "connecting", "connected", "reconnecting", "error")) {
            assertEquals(status, "Disconnected", remoteRowNote(status, removed = false, disconnected = true))
            // Not even a waiting SSH login's words: a disconnected remote has no login under way.
            assertEquals(status, "Disconnected", remoteRowNote(status, removed = false, needsAnswer = true, disconnected = true))
        }
        // A remote with a connection is as before.
        assertNull(remoteRowNote("connected", removed = false))
        assertEquals("connecting…", remoteRowNote("idle", removed = false))
        assertEquals("needs your answer", remoteRowNote("idle", removed = false, needsAnswer = true))
    }

    @Test
    fun theOfferNamesTheRemoteAndItsTwoButtons() {
        assertEquals("\"Studio\" is disconnected.", disconnectedOfferText("Studio"))
        assertEquals("\"Remote\" is disconnected.", disconnectedOfferText(""))
        assertEquals("Connect", ConnectRemoteCommand)
        assertEquals("Disconnect", DisconnectRemoteCommand)
        assertEquals("Not now", NotNowCommand)
    }
}
