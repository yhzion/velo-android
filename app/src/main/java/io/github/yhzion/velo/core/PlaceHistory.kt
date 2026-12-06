package io.github.yhzion.velo.core

/**
 * A place Velo can show (#634): the tab [tab] of the session [session] on the remote [remote], which is the key of its
 * address ([Remote.url] by `hostKey`). A place without a tab is the session itself: a session that shows no tab, and
 * whichever of its tabs it shows once it has one.
 */
data class Place(val remote: String, val session: String, val tab: String? = null) {
    /**
     * Whether [shown] is this place shown: the same remote and session, and the same tab, or any tab of the
     * session for a place without one.
     */
    fun matches(shown: Place?): Boolean =
        shown != null && shown.remote == remote && shown.session == session && (tab == null || tab == shown.tab)
}

/**
 * Whether a place is still there (#634). A place that is only not known yet is skipped and kept; one that is gone
 * is dropped from the history when it is stepped over.
 */
enum class PlaceBeing {
    /** The remote is up and lists the session and the tab: it can be shown now. */
    There,
    /** Not known yet: the remote is down, or the session's tabs have not arrived. */
    Unknown,
    /** The remote was removed from the phone, or a remote that is up does not list the session or the tab. */
    Gone,
}

/** How many entries [PlaceHistory] keeps: more than a person tells apart, and few to look through. */
const val PlaceHistoryBound = 64

/**
 * How long the effect of a request of the person's is expected ([PlaceVisits]): its place shows within that of the
 * request. Later, a place that shows went there by another way.
 */
const val PlaceEchoMillis = 30_000L

/** Where a step goes: to the entry at [index], the place [place]. */
data class PlaceWay(val index: Int, val place: Place)

/**
 * The places a person visited, in the order they visited them, as a browser keeps its pages (#634). [visit]
 * appends a place and drops every entry ahead of the one the person last came to; a step goes to the entry before
 * the current one or the one after it, and [moveTo] commits it once it is shown. The screen may be at another
 * entry without the person going there ([follow]): then that is the current one, and nothing is written or dropped.
 * What is there is not known here: [being] says of a place whether it is [PlaceBeing.There], [PlaceBeing.Unknown] or
 * [PlaceBeing.Gone], and [PlaceVisits] feeds the visits. At most [bound] entries are kept, the oldest dropped first.
 */
class PlaceHistory(private val bound: Int = PlaceHistoryBound) {
    private val entries = ArrayList<Place>()
    /**
     * The entry the person is at: the last one visited, the one a step went to and was shown, or the one shown that
     * the list followed the screen to ([follow]).
     */
    private var at = -1
    /**
     * The entry the person last came to by a visit or a step. A visit drops what is ahead of it; the list following
     * the screen to another entry does not move it, so nothing is lost that way.
     */
    private var reached = -1

    /** The entry the person is at; null before the first visit. */
    val current: Place? get() = entries.getOrNull(at)

    /** No entry yet. */
    val isEmpty: Boolean get() = entries.isEmpty()

    /**
     * The person came to [place] by a visit, not by a step. Nothing changes while they are at that entry already:
     * shown again, or the entry a step went to, the entries ahead stay. Otherwise every entry ahead of the one
     * they last came to goes and [place] is appended, so the same place twice in a row is one entry. Whether the
     * history changed.
     */
    fun visit(place: Place): Boolean {
        if (place == current) return false
        while (entries.size > reached + 1) entries.removeAt(entries.size - 1)
        entries.add(place)
        at = entries.size - 1
        reached = at
        if (entries.size > bound) {
            entries.removeAt(0)
            at--
            reached--
        }
        return true
    }

    /**
     * The place a step on that side would go to: that of the nearest entry ahead of the current one ([forward]) or
     * behind it whose place is [PlaceBeing.There]. An entry whose place is not known yet is passed. Null when there
     * is none. Nothing is dropped and nothing moves: looking is [wayTo]'s part.
     */
    fun neighbour(forward: Boolean, being: (Place) -> PlaceBeing): Place? = wayTo(forward, being, drop = false)?.place

    /**
     * Where a step on that side goes: the nearest entry ahead of the current one ([forward]) or behind it whose
     * place is [PlaceBeing.There]. Every entry passed over whose place is [PlaceBeing.Gone] is dropped (with
     * [drop]); one whose place is only not known yet is kept. Null when there is none: then too the gone entries
     * passed over are dropped, and the current entry does not move.
     */
    fun wayTo(forward: Boolean, being: (Place) -> PlaceBeing, drop: Boolean = true): PlaceWay? {
        var i = at + if (forward) 1 else -1
        while (i in entries.indices) {
            when (being(entries[i])) {
                PlaceBeing.There -> return PlaceWay(i, entries[i])
                PlaceBeing.Unknown -> i += if (forward) 1 else -1
                PlaceBeing.Gone -> if (drop) {
                    entries.removeAt(i)
                    // One dropped behind the entry reached moves that, and one behind the current entry moves that.
                    if (i <= reached) reached--
                    if (i < at) at--
                    if (!forward) i--
                } else {
                    i += if (forward) 1 else -1
                }
            }
        }
        return null
    }

    /**
     * The step that [wayTo] named landed: the place of the entry at [index] is shown, so the person is at that
     * entry, as they would be by a visit. Nothing is appended and nothing is dropped; the entries ahead of it stay,
     * as going back and forward again must find them. Between the two the history does not change: no other
     * navigation is on its way then.
     */
    fun moveTo(index: Int) {
        at = index
        reached = index
    }

    /**
     * The entry at [index] is shown and no navigation of the person's brought them there: they are at it now, as a
     * step would have put them without one having been taken. Nothing is written, and the entry they last came to
     * stays, so that a visit from here drops nothing that was ahead of it. Whether it moved.
     */
    fun follow(index: Int): Boolean {
        if (index == at) return false
        at = index
        return true
    }

    /** The entry nearest the current one that is [place] shown (the current one first), or -1 when none is. */
    fun nearest(place: Place): Int {
        if (at in entries.indices && entries[at].matches(place)) return at
        var behind = at - 1
        var ahead = at + 1
        while (behind in entries.indices || ahead in entries.indices) {
            if (behind in entries.indices && entries[behind].matches(place)) return behind
            if (ahead in entries.indices && entries[ahead].matches(place)) return ahead
            behind--
            ahead++
        }
        return -1
    }
}

/** How many New Tab and New Session presses are kept while their answers are out: more than a person makes at once. */
private const val PressBound = 8

/** How many effects of the person's requests are kept, each to show once: as many as presses. */
private const val EffectBound = 8

/**
 * The history of the places visited, fed with the local navigation of the person and with what the app shows.
 * Nothing is written for a place that merely appears: a step of the server's, a tab another client selected, a tab
 * closed by an agent. The list is where the screen is, though: when such a place is an entry of it, the person is at
 * that entry ([PlaceHistory.follow]). A navigation of the person's ([wentToRemote], [navigated], [step]) is an
 * intent, and the intent is committed when its place is shown ([shown]): a visit appends it, a step moves the history
 * to the entry stepped to.
 *
 * One intent is on its way at a time. A new one ends the one before, and makes every request of the person's out
 * older than it: its effect, showing within [PlaceEchoMillis] of its request, is an echo, which moves nothing, unless
 * a navigation of theirs is on its way to that place: that lands. While an intent is on its way no step is offered
 * ([canStep]), so one press after the other lands in their order.
 * An intent not shown within a while is given up by the app ([giveUp]): it no longer holds steps back, and the list
 * follows the screen meanwhile. It still lands when its place shows, however late, until another intent replaces it;
 * a step lands on nothing dropped, so a slow arrival costs no entry. One that asked nothing of a remote, which
 * nothing can answer, is forgotten after a while ([forget]).
 *
 * A new tab, or a new session, is known by the id the remote's answer named ([created]), which reports the number
 * the op was sent with ([tag]), never by being the next place the remote did not have: what an answer names belongs
 * to the one press it was asked for, and is no visit once the person went elsewhere. Presses of one kind wait
 * together: New Tab twice before the first tab shows makes two visits.
 * Main thread only: nothing guards the fields.
 */
class PlaceVisits(
    val history: PlaceHistory = PlaceHistory(),
    private val onChange: () -> Unit = {},
    private val now: () -> Long = { 0L },
) {
    /**
     * A navigation of the person's, from its intent until its place is shown. [step] names the entry a step goes to
     * and [place] the place it asks for; [making] is set for a New Tab or a New Session. [asked]: a request went to a
     * remote for it. [made] is when it was made ([now]). Once it was given up [blocking] is false: it no longer
     * holds steps back.
     */
    private class Going(val landed: (Place) -> Boolean, val step: Int?, blocking: Boolean, val place: Place? = null, val making: Making? = null) {
        var blocking = blocking
        var asked = false
        var made = 0L
    }

    /**
     * The place a request of the person's asked for, whose effect is still to show: the request was cancelled
     * before its place showed ([start]), or it landed at once, its place being shown already ([arrive]). Shown
     * within [PlaceEchoMillis] of the request, it is that request taking effect. Of every request but the newest it
     * is an echo ([echo]), which moves nothing; of the newest, it is where the screen is, as any place shown. Until
     * it shows, the screen may still move ([inFlight]). The remote tells an echo from a place another client went
     * to no way, so that is held once too. A navigation of the person's on its way to that place lands first, and
     * spends the effect.
     */
    private class Effect(val place: Place, val made: Long, var echo: Boolean)

    /**
     * What New Tab, or New Session, presses of one kind wait for on [remote]: a tab of [session], or with none a
     * session. [places] are those the answers named, in the order they came: the intent lands on the first that is
     * shown, and those named after it go on as intents of their own (from [from]).
     */
    private class Making(val remote: String, val session: String?, val places: MutableList<Place> = ArrayList(1)) {
        var from = 0

        /** Whether presses of [remote] and [session] are the same kind as these. */
        fun sameKind(remote: String, session: String?) = this.remote == remote && this.session == session

        /** Whether what an answer names is of this kind: a tab of [session], or a session with none. */
        fun takes(place: Place) = place.remote == remote &&
            (if (session == null) place.tab == null else place.session == session && place.tab != null)

        fun lands(shown: Place): Boolean {
            for (i in from until places.size) if (places[i].matches(shown)) return true
            return false
        }
    }

    /** A press of New Tab, or of New Session: the making its answer names a place of ([created]), and whether that answer came. */
    private class Press(val making: Making, var answered: Boolean = false)

    /** The place shown now, as far as this was told ([shown]); null while none is. */
    var shown: Place? = null
        private set
    private var pending: Going? = null
    /** The effects of the person's requests still to show, oldest first ([Effect]). */
    private val effects = ArrayList<Effect>()
    /** Each New Tab and New Session press, by the number its op was sent with ([tag]). */
    private val presses = LinkedHashMap<Long, Press>()
    private var lastTag = 0L
    private var ownDepth = 0
    private var waits = 0

    /** Counts the intents made: the app times each from its own. */
    val waitId: Int get() = waits

    /** Whether a navigation is on its way, before it is given up. */
    val waiting: Boolean get() = pending?.blocking == true

    /** Whether a navigation given up is still kept, to land when its place shows late. */
    val owed: Boolean get() = pending?.blocking == false

    /**
     * Whether the screen may still move by a navigation of the person's: one given up whose place did not show, or
     * a request whose effect is still to show ([Effect]). What is shown then is not where the screen stays, so a
     * place gone to is asked for from the remote although it looks shown.
     */
    val inFlight: Boolean
        get() {
            dropSpent()
            return owed || effects.isNotEmpty()
        }

    /** A number for the op of a New Tab or a New Session, which the core's answer names again ([created]). */
    fun tag(): Long = ++lastTag

    /**
     * Whether Previous place ([forward] false) or Next place can go now: no navigation is on its way, and the
     * history has an entry on that side whose place is there ([PlaceHistory.neighbour]).
     */
    fun canStep(forward: Boolean, being: (Place) -> PlaceBeing): Boolean =
        !waiting && history.neighbour(forward, being) != null

    /** The app shows [place], or nothing (null). */
    fun shown(place: Place?) {
        if (place == shown) return
        shown = place
        // Nothing drawn says of no place: an echo expected still is.
        if (place == null) return
        dropSpent()
        // A navigation of the person's on its way to this place lands first: their going there is no echo, and
        // nothing more is expected of the place.
        val going = pending
        if (going != null && going.landed(place)) {
            effects.removeAll { it.place.matches(place) }
            return land(going, place)
        }
        // The effect of an older request of theirs, showing once: an echo, which moves nothing.
        val effect = effects.indexOfFirst { it.place.matches(place) }
        if (effect >= 0 && effects.removeAt(effect).echo) return
        // A navigation on its way to another place, not given up: the way to it.
        if (going != null && going.blocking) return
        follow(place)
    }

    /** The person went to the remote [remote]: whichever place it shows is a visit when it shows. */
    fun wentToRemote(remote: String) {
        if (ownDepth > 0) return
        start(Going({ it.remote == remote }, null, blocking = true))
    }

    /**
     * An intent of the person's went to the core of the remote [remote], whose state without its titles is [state]:
     * `selectWindow` shows the tab [window] of the session [session], or of the shown session; `selectSession` shows
     * [session]; `newWindow` makes a tab in [session], or the shown one, and `newSession` a session, each known by
     * the id its answer names ([created]) for the number [tag] the op was sent with. The place it shows is a visit.
     * Another op shows no other place. Each asks the remote for its place, so it is kept until that shows.
     */
    fun navigated(remote: String, state: UiState, op: String, session: String?, window: String?, tag: Long? = null) {
        if (ownDepth > 0) return
        when (op) {
            "selectWindow" -> {
                val shownSession = session ?: state.session ?: return
                val tab = window ?: return
                wentTo(Place(remote, shownSession, tab))
            }
            "selectSession" -> session?.let { wentTo(Place(remote, it)) }
            // Without a session to make it in, the core sends nothing; without a number, no answer could name it.
            "newWindow" -> if (tag != null) wentToNew(remote, session ?: state.session ?: return, tag)
            "newSession" -> if (tag != null) wentToNew(remote, null, tag)
        }
    }

    /**
     * The core's answer to the op sent with the number [tag] names what the remote [remote] made: the tab [window]
     * of the session [session], or the session itself ([window] null). It belongs to the press that sent it. While
     * that press's intent is on its way, or was given up, the place is a visit when it is shown. No press waits for
     * the answer (the person went elsewhere since, or it is no press of theirs): what was made is no visit.
     */
    fun created(tag: Long, remote: String, session: String, window: String?) {
        val place = Place(remote, session, window)
        val press = presses[tag] ?: return
        val making = press.making
        if (!making.takes(place)) return
        press.answered = true
        making.places += place
        // The navigation on its way is a press of this kind: it lands when one of the places named shows. Any other
        // ended every press (start).
        val going = pending
        if (going != null && going.making === making) arrive(going) else offer(making)
    }

    /**
     * Previous place ([forward] false) or Next place. The history says where the step goes ([PlaceHistory.wayTo]):
     * the entry it does not move to until the place is shown. Null when a navigation is on its way, or no entry on
     * that side is there.
     */
    fun step(forward: Boolean, being: (Place) -> PlaceBeing): Place? {
        if (waiting) return null
        val way = history.wayTo(forward, being)
        // Entries gone may have been dropped.
        onChange()
        val target = way ?: return null
        val going = Going({ target.place.matches(it) }, way.index, blocking = true, place = target.place)
        going.asked = true
        start(going)
        return target.place
    }

    /** The place an intent went to did not show in time. The history stays as it was; the intent may still land. */
    fun giveUp() {
        val going = pending ?: return
        if (!going.blocking) return
        going.blocking = false
        onChange()
    }

    /**
     * A navigation given up that asked nothing of a remote is kept no longer: a place that shows from now is not
     * its. The history stays as it was.
     */
    fun forget() {
        val going = pending ?: return
        if (going.blocking || going.asked) return
        pending = null
        onChange()
    }

    /**
     * [navigate] shows a place for the history itself (a step): what it sends is no navigation of the person's, so
     * [navigated] and [wentToRemote] tell nothing while it runs.
     */
    fun own(navigate: () -> Unit) {
        ownDepth++
        try {
            navigate()
        } finally {
            ownDepth--
        }
    }

    /** The person went to [place]: a tab by `selectWindow`, a session without a tab by `selectSession`. */
    private fun wentTo(place: Place) {
        val going = Going({ place.matches(it) }, null, blocking = true, place = place)
        going.asked = true
        start(going)
    }

    /** A new tab of [session] on [remote], or with none a new session: the op was sent with the number [tag]. */
    private fun wentToNew(remote: String, session: String?, tag: Long) {
        dropAnswered()
        // Presses of one kind wait together: an earlier one whose answer named a place goes on with this one.
        val making = presses.values.firstOrNull { it.making.sameKind(remote, session) }?.making ?: Making(remote, session)
        presses[tag] = Press(making)
        while (presses.size > PressBound) presses.remove(presses.keys.first())
        val going = Going(making::lands, null, blocking = true, making = making)
        going.asked = true
        start(going, keep = { it === making })
    }

    /**
     * [going] is the navigation on its way now. It ends the one before: every request of the person's out is older
     * from here, so its effect, showing late, is an echo; the place the one before asked a remote for is kept a
     * while for that. So it ends every press whose answer did not come, but those [keep] names.
     */
    private fun start(going: Going, keep: (Making) -> Boolean = { false }) {
        for (effect in effects) effect.echo = true
        // What a press made is no place anyone went to: shown, it is no visit, and moves nothing.
        pending?.let { before -> if (before.making == null) before.place?.let { effects += Effect(it, before.made, echo = true) } }
        dropSpent()
        while (effects.size > EffectBound) effects.removeAt(0)
        if (presses.isNotEmpty()) presses.entries.removeAll { !keep(it.value.making) }
        pending = going
        going.made = now()
        waits++
        arrive(going)
        onChange()
    }

    /**
     * [going]'s place is shown already: the navigation is over, and it lands now. A request went for it all the
     * same, and its effect is still to show that place once more ([Effect]).
     */
    private fun arrive(going: Going) {
        val at = shown
        if (at == null || !going.landed(at)) return
        val place = going.place
        if (going.asked && place != null && going.making == null) effects += Effect(place, going.made, echo = false)
        land(going, at)
    }

    /** [going]'s place [place] is shown: the navigation is over, and it lands now. */
    private fun land(going: Going, place: Place) {
        // A press of its kind is still without its answer: the intent goes on for it, the place that showed a visit all the same.
        if (presses.values.none { it.making === going.making && !it.answered }) pending = null
        val step = going.step
        if (step != null) {
            history.moveTo(step)
        } else {
            history.visit(place)
            // Made after the one that landed: each is a visit when it is shown.
            val making = going.making
            if (making != null) {
                making.from = making.places.indexOfFirst { it.matches(place) } + 1
                dropAnswered()
                if (making.from < making.places.size && pending == null) {
                    pending = Going(making::lands, null, blocking = false, making = making)
                    waits++
                }
            }
        }
        onChange()
    }

    /** The screen shows [place] with no navigation of the person's holding it back: the list starts with it, or is where the screen is when that is an entry of it. */
    private fun follow(place: Place?) {
        if (place == null) return
        if (history.isEmpty) {
            if (history.visit(place)) onChange()
            return
        }
        val index = history.nearest(place)
        if (index >= 0 && history.follow(index)) onChange()
    }

    /** A tab, or session, made for a press whose own intent is over: a visit when it is shown, as one given up is; it holds nothing back. */
    private fun offer(making: Making) {
        val going = Going(making::lands, null, blocking = false, making = making)
        pending = going
        going.made = now()
        waits++
        arrive(going)
        onChange()
    }

    /** The effects expected no longer: older than [PlaceEchoMillis]. */
    private fun dropSpent() {
        val limit = now() - PlaceEchoMillis
        effects.removeAll { it.made < limit }
    }

    /** Presses whose making has no place left to show, and no answer to wait for. */
    private fun dropAnswered() {
        presses.entries.removeAll { it.value.answered && it.value.making.from >= it.value.making.places.size }
    }
}
