package io.github.yhzion.velo.fidelity

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import java.util.IdentityHashMap

/**
 * Records what TalkBack hears from live-region accessibility events sent by a Compose view.
 *
 * When Compose dispatches a `TYPE_WINDOW_CONTENT_CHANGED` event through the host view's parent, this helper
 * snapshots the source node's live-region mode and subtree words right away so that a node which speaks and
 * later leaves the tree (before [liveEvents] or [readOut] runs) is not silently dropped. For a node whose
 * `liveRegion` semantics commit on the follow-up frame after layout triggers the event, [liveEvents] falls
 * back to inspecting the current node tree, as TalkBack does when handling the event asynchronously.
 */
internal class LiveSpeech(private val compose: ComposeTestRule) {
    private val manager = ApplicationProvider.getApplicationContext<Application>()
        .getSystemService(AccessibilityManager::class.java)
    private val snapshots = IdentityHashMap<AccessibilityEvent, Pair<Int, List<String>>>()
    private var attachedView: View? = null

    /** A screen reader is on, before anything is composed: Compose sends its events only then. */
    fun enableScreenReader() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /**
     * Watches [view]'s accessibility events at dispatch time and returns [view]. Safe to call on
     * recomposition: attaches once per [view] instance.
     */
    fun attach(view: View): View {
        if (attachedView === view) return view
        attachedView = view
        val parent = checkNotNull(view.parent as? ViewGroup) { "Expected Compose view to have a ViewGroup parent" }
        val previous = parent.accessibilityDelegate
        parent.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(
                host: ViewGroup,
                child: View,
                event: AccessibilityEvent,
            ): Boolean {
                if (child === view) resolve(view, event)?.let { snapshots[event] = it }
                return previous?.onRequestSendAccessibilityEvent(host, child, event)
                    ?: super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        return view
    }

    /** Lets Compose send the events it holds back (it sends them at most every 100 ms). */
    fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
    }

    /** Marks the current position in [AccessibilityManager]'s sent event log. */
    fun mark(): Int = shadowOf(manager).sentAccessibilityEvents.size

    /**
     * What TalkBack reads out of the events sent since [from]: each content change whose source node is a live
     * region, as the live-region mode together with the words of that node and of all its descendants (TalkBack
     * reads a live region's whole subtree).
     *
     * The same words twice are read once: TalkBack skips words it says, has queued or said less than a second ago,
     * and Compose sends the events of one change within a few hundred ms. A later move or notice comes after that
     * window on the phone; here it starts after [from].
     */
    fun liveEvents(from: Int): List<Pair<Int, List<String>>> = compose.runOnIdle {
        val view = attachedView
        shadowOf(manager).sentAccessibilityEvents.drop(from)
            .filter { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }
            .mapNotNull { event -> snapshots[event] ?: view?.let { resolve(it, event) } }
            // TalkBack skips words it says, has queued, or said less than a second ago, so identical events within one step collapse to one.
            .distinct()
    }

    /** The spoken word lists from [liveEvents] since [from], without the live-region mode. */
    fun readOut(from: Int): List<List<String>> = liveEvents(from).map { it.second }

    private fun resolve(view: View, event: AccessibilityEvent): Pair<Int, List<String>>? {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return null
        val id = sourceId(event).takeIf { it != Int.MAX_VALUE } ?: return null
        val provider = view.accessibilityNodeProvider ?: return null
        val info = provider.createAccessibilityNodeInfo(id) ?: return null
        if (info.liveRegion == View.ACCESSIBILITY_LIVE_REGION_NONE) return null
        return info.liveRegion to subtreeWords(provider, info)
    }

    /** The words of [info] and of every node under it, in tree order. */
    private fun subtreeWords(provider: AccessibilityNodeProvider, info: AccessibilityNodeInfo): List<String> {
        val words = Speech.words(info).toMutableList()
        for (c in 0 until info.childCount) {
            val id = Speech.childVirtualId(info, c) ?: continue
            provider.createAccessibilityNodeInfo(id)?.let { words += subtreeWords(provider, it) }
        }
        return words
    }

    /** The virtual view id of [event]'s source: the high half of its hidden source node id (Int.MAX_VALUE for none). */
    private fun sourceId(event: AccessibilityEvent): Int =
        (AccessibilityEvent::class.java.getMethod("getSourceNodeId").invoke(event) as Long ushr 32).toInt()
}
