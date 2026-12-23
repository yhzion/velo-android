package io.github.yhzion.velo.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.github.yhzion.velo.CoreEnv
import io.github.yhzion.velo.GlyphRasterizer
import io.github.yhzion.velo.HostConnection
import io.github.yhzion.velo.HostStore
import io.github.yhzion.velo.Settings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Replay the IMEs' calls (no keyboard install or network required). Capture writes where the
 * bound pane would call the core, not from the Editable: duplicated writes leave it looking fine. */
internal fun Instrumentation.exerciseModifierLockReplay() {
    val activity = startActivitySync(Intent(targetContext, StartPreviewActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    try {
        val focused = CountDownLatch(1)
        runOnMainSync {
            val decor = activity.window.decorView
            if (decor.hasWindowFocus()) focused.countDown()
            else decor.viewTreeObserver.addOnWindowFocusChangeListener { if (it) focused.countDown() }
        }
        check(focused.await(10, TimeUnit.SECONDS)) { "No window focus for IME replay" }
        val test = FutureTask { replayMatrix(activity) }
        runOnMainSync(test)
        test.get() // Report main-thread assertions to the instrumentation runner.
    } finally {
        runOnMainSync { activity.finish() }
    }
}

private enum class Bar { Absent, Idle, LockedThenReleased }

private fun replayMatrix(activity: Activity) {
    val prefs = activity.getSharedPreferences("modifier-lock-ime-replay", Context.MODE_PRIVATE)
    val settings = Settings(prefs)
    val env = CoreEnv(emptyArray(), 1f, 1f, GlyphRasterizer(activity.assets), settings, HostStore(prefs))
    val writes = mutableListOf<String>()
    val host = object : HostConnection("ws://127.0.0.1:1", env, initiallyParked = true, waitForNode = true, onConnectivityChanged = {}) {
        override fun sendText(block: String, text: String): Boolean {
            check(block == "pane")
            writes.add(text)
            return true
        }
        override fun key(block: String, keyCode: Int, meta: Int, unicode: Int, action: Int, plain: Int) {
            error("Unexpected key $keyCode meta=$meta unicode=$unicode action=$action to $block instead of IME text")
        }
    }
    fun replay(bar: Bar, buttonOnly: Boolean, softKeyboardAllowed: Boolean = true): List<String> {
        writes.clear()
        settings.saveKeyboardButtonOnly(buttonOnly)
        val view = TerminalInputView(activity)
        activity.setContentView(view)
        view.onActivityResumed()
        view.connection = host
        view.target = { "pane" }
        view.workspaceAcceptsInput = true
        view.refreshEditorTarget()
        view.terminalKeyboardAllowed = softKeyboardAllowed
        view.focusAfterPaneTap(focused = true, tapOpensKeyboard = softKeyboardAllowed && !settings.keyboardButtonOnly)
        if (settings.keyboardButtonOnly) view.showTerminalKeyboard() // the keyboard button
        check(view.acceptsFocusedInput)
        val ime = view.onCreateInputConnection(EditorInfo())
        try {
            if (bar != Bar.Absent) {
                var now = 1000L
                val modifiers = BarModifiers(NativeModifierLockRules, { now }, ViewConfiguration.getDoubleTapTimeout().toLong())
                view.onStickyConsumed = { modifiers.used(); view.stickyMeta = stickyMeta(modifiers.latched) }
                if (bar == Bar.LockedThenReleased) {
                    fun tap() { modifiers.applyTap(modifiers.tapped("Ctrl"), view); now += 10 }
                    tap(); tap()
                    check(modifiers.locked == setOf("Ctrl") && takesComposedKey(view.stickyMeta))
                    tap()
                    check(modifiers.latched.isEmpty() && view.stickyMeta == 0)
                }
            }
            ime.gboardKorean(writes)
            ime.samsungComposing()
            return writes.toList()
        } finally {
            ime.closeConnection()
            view.hideTerminalKeyboard()
            view.disconnectInput()
        }
    }
    try {
        val baseline = replay(Bar.Absent, false)
        check(baseline.joinToString("") == "1한글 2하 ls") { "Incorrect reference writes: $baseline" }
        check(replay(Bar.Absent, false, softKeyboardAllowed = false) == baseline) { "Hiding the soft keyboard changed composition writes" }
        for (buttonOnly in listOf(false, true)) for (bar in listOf(Bar.Idle, Bar.LockedThenReleased)) {
            val actual = replay(bar, buttonOnly)
            check(actual == baseline) { "$bar, buttonOnly=$buttonOnly: expected writes $baseline, got $actual" }
        }
    } finally {
        host.destroy()
        activity.deleteSharedPreferences("modifier-lock-ime-replay")
    }
}

private fun InputConnection.gboardKorean(writes: List<String>) {
    check(commitText("1", 1)) // context already before the cursor when the next composition starts
    for (preedit in listOf("ㅎ", "하", "한", "한ㄱ", "한그", "한글", "한글ㄴ")) {
        check(setComposingText(preedit, 1))
    }
    check(deleteSurroundingText(1, 0)) // backspace over the uncommitted final jamo, not on the remote
    check(getTextBeforeCursor(8, 0).toString() == "한글")
    check(writes == listOf("1")) { "Hangul escaped preedit: $writes" }
    check(commitText("한글", 1))
    check(finishComposingText()) // must not duplicate the commit
    check(commitText(" ", 1))
}

private fun InputConnection.samsungComposing() {
    check(commitText("2", 1))
    check(getTextBeforeCursor(64, 0).toString() == "2")
    check(setComposingRegion(0, 1)) // Samsung reuses the preceding digit; don't send it again.
    check(setComposingText("2ㅎ", 1))
    check(setComposingText("2하", 1))
    check(finishComposingText())
    check(commitText(" ", 1))
    check(setComposingText("l", 1))
    check(setComposingText("ls", 1))
    check(finishComposingText()) // predicting Latin keyboards can finish without any commitText
}
