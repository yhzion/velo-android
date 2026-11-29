package io.github.yhzion.velo.ui

/**
 * Rail side rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/RailSide.zig` and its tests hold them). It keeps the sensor answer each question was asked with.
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
) : RailRules {
    /** The `shakeAvailable` of each [shownAction], [activeAction] and [unselectable] question, in order. */
    val askedWithSensor = mutableListOf<Boolean>()
    /** The settings each [flip] was asked for, in order. */
    val flipsAsked = mutableListOf<RailFlip>()

    override fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean) = sides[RailFlip(position, savedOnLeft)] ?: onLeft
    override fun flip(position: RailPosition, onLeft: Boolean): RailFlip {
        flipsAsked += RailFlip(position, onLeft)
        return flipped
    }
    override fun activeAction(position: RailPosition, action: RailSwitchAction, shakeAvailable: Boolean): RailSwitchAction? {
        askedWithSensor += shakeAvailable
        return active
    }
    override fun shownAction(action: RailSwitchAction, shakeAvailable: Boolean): RailSwitchAction {
        askedWithSensor += shakeAvailable
        return shown[action] ?: action
    }
    override fun unselectable(action: RailSwitchAction, shakeAvailable: Boolean): RailUnselectable {
        askedWithSensor += shakeAvailable
        return unselectable[action] ?: RailUnselectable.None
    }
}
