package io.github.yhzion.velo.ui

/**
 * The order of every tab for a JVM test, which cannot load the core: the answers the test chose, never the order's
 * rules again (`native/src/rex/GlobalTabs.zig` and its tests hold them). It keeps the input of each [order] question.
 * [feels] defaults to what the core answers today; a test of the feel itself should set it.
 */
class FakeGlobalTabRules(
    /** What [order] gives. */
    var order: GlobalOrder = GlobalOrder.Empty,
    /** What [feel] gives for two groups; by default the core's own answer, tick inside a group. */
    var feels: (fromGroup: Int, toGroup: Int) -> PassFeel = { from, to -> if (from == to) PassFeel.Tick else PassFeel.Boundary },
    /** What [cardWants] gives; by default the core's own answer, on screen and at rest or wanting already. */
    var wants: (onScreen: Boolean, rested: Boolean, wanted: Boolean) -> Boolean = { onScreen, rested, wanted -> onScreen && (wanted || rested) },
    /** What [cardFace] gives; by default the core's own answer, the tile until every pane is ready and has drawn. */
    var faces: (wanted: Boolean, ready: Boolean, drawn: Boolean) -> CardFace = { wanted, ready, drawn ->
        if (!wanted || !ready) CardFace.Tile else if (drawn) CardFace.Panes else CardFace.Covered
    },
    /** What [cardLook] gives; by default the core's own answer: ready 1, drawn 2, fresh 4. */
    var looks: (was: CardLook, allReady: Boolean, remade: Boolean, advanced: Boolean, shown: Boolean) -> CardLook = { was, allReady, remade, advanced, shown ->
        when {
            !allReady -> CardLook.None
            !was.ready || remade -> CardLook(1 or 4 or if (shown && !remade) 2 else 0)
            else -> CardLook(1 or if (was.drawn || advanced) 2 else 0)
        }
    },
) : GlobalTabRules {
    /** The input of each [order] question, in order. */
    val inputs = mutableListOf<String>()

    override fun order(input: String): GlobalOrder {
        inputs += input
        return order
    }

    override fun feel(fromGroup: Int, toGroup: Int) = feels(fromGroup, toGroup)

    override fun cardWants(onScreen: Boolean, rested: Boolean, wanted: Boolean) = wants(onScreen, rested, wanted)

    override fun cardFace(wanted: Boolean, ready: Boolean, drawn: Boolean) = faces(wanted, ready, drawn)

    override fun cardLook(was: CardLook, allReady: Boolean, remade: Boolean, advanced: Boolean, shown: Boolean) = looks(was, allReady, remade, advanced, shown)
}
