package io.github.yhzion.velo.ui

import android.view.KeyEvent
import io.github.yhzion.velo.MacroStep

/** True if dispatch began, even if the target was lost partway through. Never queue the remainder. */
internal inline fun dispatchMacro(
    steps: List<MacroStep>, writable: () -> Boolean, text: (String) -> Unit,
    key: (code: Int, meta: Int, unicode: Int, action: Int) -> Unit,
): Boolean {
    var started = false
    for (step in steps) {
        if (!writable()) break
        started = true
        when (step) {
            is MacroStep.Text -> text(step.text)
            is MacroStep.Control -> text(step.bytes)
            is MacroStep.Key -> {
                key(step.code, step.meta, step.unicode, KeyEvent.ACTION_DOWN)
                if (!writable()) break
                key(step.code, step.meta, step.unicode, KeyEvent.ACTION_UP)
            }
        }
    }
    return started
}
