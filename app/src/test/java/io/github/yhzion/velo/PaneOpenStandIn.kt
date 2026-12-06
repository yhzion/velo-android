package io.github.yhzion.velo

/**
 * The core's `PaneOpen.open` (`native/src/rex/PaneOpen.zig`) as a JVM test's stand-in, for a test that drives an
 * opening through [openPane] and cannot load the core: asked with the remote's state, it answers as the core does.
 * The rule's own cases are the core's tests.
 */
internal class StandInPaneOpenRules : PaneOpenRules {
    override fun open(input: PaneOpenInput): OpenPaneStep? {
        val target = input.target
        val tab = input.windows.firstOrNull { it.id == target.window }
        return when {
            !input.connected -> OpenPaneStep.Wait
            target.session !in input.sessions -> OpenPaneStep.Gone
            input.session != target.session || input.windows.isEmpty() -> OpenPaneStep.SelectSession
            tab == null -> OpenPaneStep.Gone
            target.block in tab.minimized -> OpenPaneStep.Restore
            target.block !in tab.blocks -> OpenPaneStep.Gone
            input.window != target.window -> OpenPaneStep.SelectWindow
            tab.zoomed != null && tab.zoomed != target.block -> OpenPaneStep.Unzoom
            input.focused != target.block -> OpenPaneStep.Focus
            else -> OpenPaneStep.Ready
        }
    }
}
