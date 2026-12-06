package io.github.yhzion.velo.ui

/**
 * A tab row's swipe rule for a JVM test, which cannot load the core: the answers the test chose ([answer]), never the
 * rule again (`native/src/sidebar/TabSwipe.zig` and its tests hold it). It keeps what each question was asked with.
 */
internal class FakeTabSwipeRules(
    var answer: (shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float) -> TabSwipeStep =
        { _, _, _, _, _ -> TabSwipeStep(TabSwipe.Hidden, null) },
) : TabSwipeRules {
    /** One question: the arguments of [step]. */
    data class Asked(val shown: Boolean, val fromPx: Float, val toPx: Float, val revealPx: Float, val widthPx: Float)

    /** Each question, in order. */
    val asked = mutableListOf<Asked>()

    override fun step(shown: Boolean, fromPx: Float, toPx: Float, revealPx: Float, widthPx: Float): TabSwipeStep {
        asked += Asked(shown, fromPx, toPx, revealPx, widthPx)
        return answer(shown, fromPx, toPx, revealPx, widthPx)
    }
}
