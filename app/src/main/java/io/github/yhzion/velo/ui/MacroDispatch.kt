package io.github.yhzion.velo.ui

import android.view.KeyEvent
import io.github.yhzion.velo.MacroStep

/** Only parser-bounded steps; never queue the remainder for a future target or paste answer. */
internal inline fun dispatchMacro(
    steps: List<MacroStep>, writable: () -> Boolean, text: (String) -> Unit,
    key: (code: Int, meta: Int, unicode: Int, action: Int) -> Unit,
) {
    for (step in steps) {
        if (!writable()) return
        when (step) {
            is MacroStep.Text -> text(step.text)
            is MacroStep.Control -> text(step.bytes)
            is MacroStep.Key -> {
                key(step.code, step.meta, step.unicode, KeyEvent.ACTION_DOWN)
                if (!writable()) return
                key(step.code, step.meta, step.unicode, KeyEvent.ACTION_UP)
            }
        }
    }
}
