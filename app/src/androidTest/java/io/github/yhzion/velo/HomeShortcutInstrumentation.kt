package io.github.yhzion.velo

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Bundle

/**
 * A home-screen shortcut's rules as they answer over JNI on a real device (#545), with the device's own core: the
 * address made and read back, an address that names a server refused, the steps of an opening, and the intent the
 * activity takes. It pins nothing and opens nothing: the launcher's dialog and the opening are checked by hand.
 *
 * `adb shell am instrument -w io.github.yhzion.velo.test/io.github.yhzion.velo.HomeShortcutInstrumentation`
 */
class HomeShortcutInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val report = StringBuilder()
        val result = runCatching { check(report) }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("shortcut", result.exceptionOrNull()?.let { "$it\n$report" } ?: "Home shortcut check passed\n$report")
        })
    }

    private fun check(report: StringBuilder) {
        val rules = NativeShortcutRules
        val tab = ShortcutTarget("remote:6f1c0a2e-1d4b", "session:00000000-0000-7000-9000-000000000002", "window:00000000-0000-7000-8000-0000000000a1")
        val address = rules.address(tab)
        check(address == "velo-shortcut://open/${tab.remote}/${tab.session}/${tab.tab}") { "address: $address" }
        check(rules.parse(address) == tab) { "parse: ${rules.parse(address)}" }
        val session = tab.copy(tab = null)
        check(rules.parse(rules.address(session)!!) == session) { "a session's address" }
        // Ids only: a server address where the remote's id goes makes no address, and is no address.
        check(rules.address(tab.copy(remote = "https://rex.example.ts.net")) == null) { "a server address was taken as a remote's id" }
        check(rules.parse("velo-shortcut://open/https:/rex.example.ts.net/${tab.session}") == null)
        check(rules.parse("$address?url=https://evil.example") == null)
        check(rules.lateMs == 20_000L) { "lateMs: ${rules.lateMs}" }
        report.append("address: $address\n")

        fun step(connected: Boolean, saved: List<String>, shown: String?, shownTab: String?, late: Boolean = false, tabs: List<String>? = listOf(tab.tab!!),
                 failureDial: Long? = null, sinceDial: Long = 0, target: ShortcutTarget = tab, screen: Boolean = true) =
            rules.open(ShortcutInput(target, saved, connected, failureDial = failureDial, sinceDial = sinceDial,
                waitedMs = if (late) rules.lateMs else 0, sessions = listOf(ShortcutSessionIn(tab.session!!, tabs)), session = shown, tab = shownTab,
                screen = screen))
        val saved = listOf(tab.remote)
        check(step(true, emptyList(), null, null)?.step == ShortcutStep.RemoteGone)
        check(step(false, saved, null, null)?.step == ShortcutStep.Wait)
        check(step(false, saved, null, null, late = true)?.step == ShortcutStep.Offline)
        check(step(true, saved, null, null)?.step == ShortcutStep.SelectTab)
        check(step(true, saved, tab.session, tab.tab)?.step == ShortcutStep.Ready)
        val gone = step(true, saved, null, null, tabs = listOf("window:other"))
        check(gone?.step == ShortcutStep.TabGone && gone.choices == listOf(ShortcutChoice(tab.session!!, "window:other"))) { "a gone tab: $gone" }
        // A Try Again that started with dial 4 takes its own dial's failure, not an earlier one's (#555 review).
        check(step(false, saved, null, null, failureDial = 3, sinceDial = 4)?.step == ShortcutStep.Wait)
        check(step(false, saved, null, null, failureDial = 4, sinceDial = 4)?.step == ShortcutStep.Offline)
        // A session shown before its screen came is not open yet: it is selected again, which asks for its screen when
        // none is on its way (#558). With its screen, and no tab, it is open.
        check(step(true, saved, tab.session, null, tabs = null, target = session)?.step == ShortcutStep.SelectSession)
        check(step(true, saved, tab.session, null, tabs = emptyList(), target = session)?.step == ShortcutStep.Ready)
        // Shown with its tabs known (its follow's) but without its own screen: selected again, not open, a tab
        // shortcut's session too.
        check(step(true, saved, tab.session, null, target = session, screen = false)?.step == ShortcutStep.SelectSession) { "a shown session without its own screen" }
        check(step(true, saved, tab.session, null, screen = false)?.step == ShortcutStep.SelectSession) { "a tab's shown session without its own screen" }
        // A session not shown whose tabs did not come is selected again, which asks for its screen: its tab is not
        // asked for before its tabs are known (#545, 56f3922b; this line still said SelectTab, #558).
        check(step(true, saved, null, null, tabs = null)?.step == ShortcutStep.SelectSession) { "a session not shown without its tabs" }
        report.append("open: remoteGone, wait, offline, selectTab, ready and tabGone with its choice; dials, a session's screen, the shown one's own\n")

        // The intent the shortcut carries is taken; one with another action or a server address is not.
        val intent = Intent(targetContext, MainActivity::class.java).setAction(HomeShortcuts.OPEN).setData(Uri.parse(address))
        check(HomeShortcuts.address(intent, rules) == address)
        check(HomeShortcuts.address(Intent(intent).setAction(Intent.ACTION_VIEW), rules) == null)
        check(HomeShortcuts.address(Intent(intent).setData(Uri.parse("https://rex.example.ts.net")), rules) == null)
        val pins = targetContext.getSystemService(ShortcutManager::class.java)?.isRequestPinShortcutSupported
        report.append("intent: taken only with its action and an address; this launcher pins shortcuts: $pins\n")
    }
}
