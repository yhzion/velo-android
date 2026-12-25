package io.github.yhzion.velo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the app does with a question from a remote, or its end (#657, [promptStep]): it shows one only with the switch on,
 * Velo on the phone's screen and a workspace there to show it, refuses another remote's question as busy while one is on
 * the phone, and closes the question on the phone only for the end of that remote's same call.
 */
class PromptStepTest {
    private class Link(override val live: Boolean = true) : PromptLink {
        override fun answered(call: String, answer: PromptAnswer) = Unit
        override fun declined(call: String, busy: Boolean) = Unit
    }

    private val mac = Link()
    private val linux = Link()
    private val pick = ScriptPrompt("1", kind = "pick", title = "Pick a fruit")
    private fun ended(call: String) = ScriptPrompt(call, ended = true)

    private fun step(prompt: ScriptPrompt, link: PromptLink, held: HeldPrompt? = null, enabled: Boolean = true, resumed: Boolean = true, hosts: Int = 1) =
        promptStep(prompt, link, held, enabled, resumed, hosts)

    @Test
    fun aQuestionIsShownOnlyWithTheSwitchOnVeloOnScreenAndAWorkspaceThere() {
        assertEquals(PromptStep.Show, step(pick, mac))
        assertEquals(PromptStep.Decline, step(pick, mac, enabled = false))
        assertEquals(PromptStep.Decline, step(pick, mac, resumed = false))
        assertEquals(PromptStep.Decline, step(pick, mac, hosts = 0))
    }

    @Test
    fun anotherRemotesQuestionOnThePhoneIsNotReplaced() {
        val shown = HeldPrompt(mac, pick, "Mac mini")
        assertEquals(PromptStep.Busy, step(ScriptPrompt("1", kind = "input", title = "Branch name"), linux, shown))
        // The same remote's core hands on a newer question only when the older one is over (#1385).
        assertEquals(PromptStep.Show, step(ScriptPrompt("2", kind = "pick", title = "Again"), mac, shown))
        // A question from a remote that went away is not on screen any more.
        assertEquals(PromptStep.Show, step(pick, linux, HeldPrompt(Link(live = false), pick, "Gone")))
        // Off, the question is declined, not refused as busy.
        assertEquals(PromptStep.Decline, step(pick, linux, shown, enabled = false))
    }

    @Test
    fun anEndClosesOnlyTheSameRemotesSameCall() {
        val shown = HeldPrompt(mac, pick, "Mac mini")
        assertEquals(PromptStep.Close, step(ended("1"), mac, shown))
        assertEquals(PromptStep.Ignore, step(ended("2"), mac, shown))
        // Another remote counts its calls on its own: its call "1" is not this one.
        assertEquals(PromptStep.Ignore, step(ended("1"), linux, shown))
        assertEquals(PromptStep.Ignore, step(ended("1"), mac, null))
        // An end is read whatever the switch says.
        assertEquals(PromptStep.Close, step(ended("1"), mac, shown, enabled = false, resumed = false, hosts = 0))
    }
}
