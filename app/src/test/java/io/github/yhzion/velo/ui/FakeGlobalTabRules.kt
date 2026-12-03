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
) : GlobalTabRules {
    /** The input of each [order] question, in order. */
    val inputs = mutableListOf<String>()

    override fun order(input: String): GlobalOrder {
        inputs += input
        return order
    }

    override fun feel(fromGroup: Int, toGroup: Int) = feels(fromGroup, toGroup)
}
