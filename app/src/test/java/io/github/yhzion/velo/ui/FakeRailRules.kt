package io.github.yhzion.velo.ui

/**
 * Rail side rules for a JVM test, which cannot load the core: the answers the test chose, never the rules again
 * (`native/src/input/RailSide.zig` and its tests hold them). It keeps the sensor answer each question was asked with.
 */
class FakeRailRules(
    /** What [shownAction] gives for a saved action; one not listed is given back as it is. */
    var shown: Map<RailSwitchAction, RailSwitchAction> = emptyMap(),
    var onLeft: Boolean = false,
    var flipped: RailFlip = RailFlip(RailPosition.Right, onLeft = false),
    var active: RailSwitchAction? = null,
    /** What [unselectable] gives for an action; one not listed can be picked. */
    var unselectable: Map<RailSwitchAction, RailUnselectable> = emptyMap(),
) : RailRules {
    /** The `shakeAvailable` of each [shownAction], [activeAction] and [unselectable] question, in order. */
    val askedWithSensor = mutableListOf<Boolean>()

    override fun effectiveOnLeft(position: RailPosition, savedOnLeft: Boolean) = onLeft
    override fun flip(position: RailPosition, onLeft: Boolean) = flipped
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
