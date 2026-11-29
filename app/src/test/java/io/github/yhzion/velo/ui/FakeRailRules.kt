package io.github.yhzion.velo.ui

/**
 * Rail side rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/RailSide.zig` and its tests hold them). It keeps the sensor code each question was asked with.
 */
class FakeRailRules(
    /** What [shownAction] gives for a saved action; one not listed is given back as it is. */
    var shown: Map<RailSwitchAction, RailSwitchAction> = emptyMap(),
    /** What [effectiveOnLeft] gives for settings not in [sides]. */
    var onLeft: Boolean = false,
    /** What [effectiveOnLeft] gives for the settings listed: a position and the saved side, as a [RailFlip]. */
    var sides: Map<RailFlip, Boolean> = emptyMap(),
    var flipped: RailFlip = RailFlip(RailPosition.Right, onLeft = false),
    var active: RailSwitchAction? = null,
    /** What [unselectable] gives for an action; one not listed can be picked. */
    var unselectable: Map<RailSwitchAction, RailUnselectable> = emptyMap(),
    /** The picks [savesPick] says are not saved, as (saved, picked); every other pick is saved. */
    var unsavedPicks: Set<Pair<RailSwitchAction, RailSwitchAction>> = emptySet(),
    /** What [enter] gives; null gives back the saved side. */
    var entered: Boolean? = null,
) : RailRules {
    /** The `shakeSensor` of each [shownAction], [activeAction], [unselectable] and [savesPick] question, in order. */
    val askedWithSensor = mutableListOf<Int>()
    /** The settings each [flip] was asked for, in order. */
    val flipsAsked = mutableListOf<RailFlip>()
    /** The (from, to, saved side) of each [enter] question, in order. */
    val entersAsked = mutableListOf<Triple<RailPosition, RailPosition, Boolean>>()

    override fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean) = sides[RailFlip(position, savedOnLeft)] ?: onLeft
    override fun flip(position: RailPosition, onLeft: Boolean): RailFlip {
        flipsAsked += RailFlip(position, onLeft)
        return flipped
    }
    override fun activeAction(position: RailPosition, action: RailSwitchAction, shakeSensor: Int): RailSwitchAction? {
        askedWithSensor += shakeSensor
        return active
    }
    override fun shownAction(action: RailSwitchAction, shakeSensor: Int): RailSwitchAction {
        askedWithSensor += shakeSensor
        return shown[action] ?: action
    }
    override fun unselectable(action: RailSwitchAction, shakeSensor: Int): RailUnselectable {
        askedWithSensor += shakeSensor
        return unselectable[action] ?: RailUnselectable.None
    }
    override fun savesPick(saved: RailSwitchAction, picked: RailSwitchAction, shakeSensor: Int): Boolean {
        askedWithSensor += shakeSensor
        return (saved to picked) !in unsavedPicks
    }
    override fun enter(from: RailPosition, to: RailPosition, savedOnLeft: Boolean): Boolean {
        entersAsked += Triple(from, to, savedOnLeft)
        return entered ?: savedOnLeft
    }
}
