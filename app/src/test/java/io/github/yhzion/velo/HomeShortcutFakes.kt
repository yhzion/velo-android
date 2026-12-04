package io.github.yhzion.velo

import android.content.Context
import io.github.yhzion.velo.core.Remote
import io.github.yhzion.velo.ui.FakeRailRules
import io.github.yhzion.velo.ui.FakeRailShake
import io.github.yhzion.velo.ui.FakeRailTapJudges

/**
 * A shortcut's rules for a JVM test, which cannot load the core's (`Shortcut.zig`): every address names [target], and
 * [step] answers each input, which [inputs] keeps in the order the gate asked.
 */
internal class RecordingShortcutRules(
    private val target: () -> ShortcutTarget,
    private val step: (ShortcutInput) -> ShortcutOpening,
) : ShortcutRules {
    val inputs = mutableListOf<ShortcutInput>()
    override fun address(target: ShortcutTarget): String? = null
    override fun parse(address: String): ShortcutTarget = target()
    override fun open(input: ShortcutInput): ShortcutOpening {
        inputs += input
        return step(input)
    }
    override val lateMs: Long = 20_000
}

/** Waits for [conn]'s first dial, which runs on the CA export's thread once the export ends. */
internal fun awaitFirstDial(conn: HostConnection) {
    val until = System.currentTimeMillis() + 5_000
    while (conn.dials < 1L && System.currentTimeMillis() < until) Thread.sleep(5)
    check(conn.dials == 1L) { "the first dial did not run: ${conn.dials}" }
}

/** An app with one saved remote, its connection over [io.github.yhzion.velo.fidelity.ShadowVeloCore]. */
internal fun appWithOneRemote(context: Context): Pair<AppController, Remote> {
    val app = AppController(context, FakeRailRules(), FakeRailTapJudges()::make, FakeRailShake(), FakeKeySoundCore())
    app.addRemote("Studio", "https://studio.example.com")
    return app to app.saved.single()
}
