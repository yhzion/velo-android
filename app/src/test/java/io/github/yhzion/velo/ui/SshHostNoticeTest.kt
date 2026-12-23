package io.github.yhzion.velo.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Magnifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import io.github.yhzion.velo.FakeKeys
import io.github.yhzion.velo.FakePrefs
import io.github.yhzion.velo.FakeSealer
import io.github.yhzion.velo.SshPool
import io.github.yhzion.velo.SshQuestion
import io.github.yhzion.velo.SshQuestions
import io.github.yhzion.velo.SshSecrets
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.HostActivityRule
import io.github.yhzion.velo.fidelity.LiveSpeech
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import io.github.yhzion.velo.fidelity.Speech
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme
import io.github.yhzion.velo.ui.theme.veloSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

private const val ADDRESS = "https://example.org/approve"
private const val ONE_LINK = "Approve on your other device:\n$ADDRESS"
private const val TWO_LINKS = "Approve at $ADDRESS (help: http://example.org/help)"
private const val TWO_HTTPS = "Approve at $ADDRESS or https://example.org/other"
private const val LONG_ADDRESS = "$ADDRESS/0123456789abcdef0123456789abcdef0123456789abcdef"
private const val WRAPPED = "Approve at $LONG_ADDRESS"
private const val HTTP_ONLY = "Approve at http://example.org/approve"
private const val OTHER_SCHEMES = "Try ssh://example.org or intent://example.org or https://bank.example@example.org"
private const val NO_LINK = "Read this on your other device"
private const val NO_BROWSER = "No app on this phone opens https links."
private const val REFUSED = "This phone did not let Velo open the link."

/** Forty lines, the only address in the last one. */
private val LONG_MESSAGE = (1..39).joinToString("") { "%02d\n".format(it) } + ADDRESS

/**
 * The dialog with what a host wrote while its login waits, and the web links in it (#1328). Which parts of a message
 * are links is the core's rule (`rex/HostLinks.zig`, tested with `zig build test`), whose stand-in rows hold the
 * messages used here; these check what the dialog does with them. The host is not trusted: only the person opens one.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w393dp-h894dp-420dpi", shadows = [ShadowVeloCore::class, SshHostNoticeTest.NoMagnifier::class], instrumentedPackages = [CorePackage])
class SshHostNoticeTest {
    /** The magnifier over a selection's end: Robolectric gives its window no surface to draw on. */
    @Implements(Magnifier::class)
    class NoMagnifier {
        @Suppress("unused") @Implementation fun show(x: Float, y: Float, magnifierX: Float, magnifierY: Float) = Unit
        @Suppress("unused") @Implementation fun show(x: Float, y: Float) = Unit
        @Suppress("unused") @Implementation fun update() = Unit
        @Suppress("unused") @Implementation fun dismiss() = Unit
    }

    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(HostActivityRule()).around(compose)
    private val app get() = RuntimeEnvironment.getApplication()
    private val pool = object : SshPool {
        override fun questions(): String? = null
        override fun answer(id: Long, answer: String, ok: Boolean): Boolean = error("notice sent an answer")
        override fun installKeyForLogin(target: String, loginId: Long, publicLine: String, timeoutMs: Int): Int = error("notice installed a key")
    }
    private val questions = SshQuestions(pool, SshSecrets(FakePrefs(), FakeSealer(), FakeKeys()))
    private var shown = 0L

    /** Shows the dialog with [message], in place of the one before; [context] stands in for the activity's from the first on. */
    private fun show(message: String, context: (Context) -> Context = { it }) {
        questions.handle(listOf(SshQuestion(++shown, "notice", "ssh://alice@studio", message)))
        if (shown == 1L) compose.setContent {
            CompositionLocalProvider(LocalContext provides context(LocalContext.current)) {
                VeloTheme(size = UiSize.Medium) { SshQuestionDialog(questions) }
            }
        }
        compose.onNodeWithText(message).assertExists()
        assertEquals("nothing opens by itself", emptyList<String>(), opened())
    }

    /** The addresses opened since the last look, as the other app gets them. */
    private fun opened(): List<String> {
        compose.waitForIdle()
        return generateSequence { shadowOf(app).nextStartedActivity }.filter { it.action != Intent.ACTION_MAIN }.map {
            assertEquals(Intent.ACTION_VIEW, it.action)
            assertEquals("only an app that takes links from a browser", setOf(Intent.CATEGORY_BROWSABLE), it.categories)
            it.dataString.orEmpty()
        }.toList()
    }

    /** [message] as it is drawn. */
    private fun drawn(message: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val text = compose.onNodeWithText(message).fetchSemanticsNode()
        compose.runOnIdle { text.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        return layouts.single()
    }

    /** Where the person sees the middle of [part] in [message]: of the first one there, or of the [last]. */
    private fun place(message: String, part: String, last: Boolean = false): Offset {
        val start = if (last) message.lastIndexOf(part) else message.indexOf(part)
        return drawn(message).getBoundingBox(start + part.length / 2).center
    }

    private fun tap(message: String, part: String, last: Boolean = false) {
        val at = place(message, part, last)
        compose.onNodeWithText(message).performTouchInput { click(at) }
    }

    /** Lets a double tap's time pass, on the app's clock and on the one that times the touches: the next tap is one of its own. */
    private fun later() {
        val ms = ViewConfiguration.getDoubleTapTimeout().toLong()
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
    }

    /** Presses the key [code] as a hardware keyboard does: the dialog's window gets it. */
    private fun press(code: Int) {
        val window = ShadowDialog.getLatestDialog()
        compose.runOnUiThread { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window.dispatchKeyEvent(KeyEvent(action, code)) }
        compose.waitForIdle()
    }

    /** What Tab reaches in the dialog, in order: a button by its label, a link of the message by the address that Enter opens. */
    private fun stops(): List<String> = List(10) {
        press(KeyEvent.KEYCODE_TAB)
        val button = listOf("Hide", "Open", "Copy message").find { compose.onAllNodes(hasText(it) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        if (button == "Hide" || button == "Copy message") return@List button
        press(KeyEvent.KEYCODE_ENTER)
        later()
        val address = opened().also { assertTrue("at most one page at a stop: $it", it.size <= 1) }.firstOrNull()
        if (button != null) assertEquals("Enter on Open", ADDRESS, address)
        button ?: address
    }.filterNotNull().distinct()

    /** The dialog's window as it is drawn now. */
    private fun picture(): Bitmap {
        compose.waitForIdle()
        val view = ShadowDialog.getLatestDialog().window!!.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { compose.runOnUiThread { view.draw(Canvas(it)) } }
    }

    private fun copied() = app.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()

    private fun dialogView(): View = (compose.onNodeWithText("Copy message").fetchSemanticsNode().root as ViewRootForTest).view

    /** Each link of [message] in TalkBack's list of links, with what a click there does. */
    private fun spokenLinks(message: String): List<Pair<String, () -> Unit>> {
        val view = dialogView()
        val info = Speech.node(view, compose.onNodeWithText(message).fetchSemanticsNode().id)
        // The framework looks for the span a service clicks in the text the node was given, not in the copy the service has.
        val text = AccessibilityNodeInfo::class.java.getMethod("getOriginalText").invoke(info) as? Spanned
            ?: return emptyList()
        return text.getSpans(0, text.length, ClickableSpan::class.java).sortedBy(text::getSpanStart).map { span ->
            text.substring(text.getSpanStart(span), text.getSpanEnd(span)) to { compose.runOnUiThread { span.onClick(view) } }
        }
    }

    private fun assertNothingLogged(vararg secrets: String) {
        val lines = ShadowLog.getLogs().map { "${it.tag}: ${it.msg} ${it.throwable?.stackTraceToString().orEmpty()}" }
        for (secret in secrets) assertEquals("logged: $secret", emptyList<String>(), lines.filter { secret in it })
    }

    @Test fun copyAndHideAreLocalActionsNotLoginAnswers() {
        show(ONE_LINK)
        compose.onNodeWithText("alice@studio").assertExists()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("Log in").assertDoesNotExist()
        compose.onNodeWithText("Copy message").performClick()
        assertEquals(ONE_LINK, copied())
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText(ONE_LINK).assertDoesNotExist()
        assertEquals(emptyList<String>(), opened())
    }

    @Test fun aTapOnALinkOpensItsAddressAndTheDialogStays() {
        show(TWO_LINKS)
        tap(TWO_LINKS, ADDRESS)
        assertEquals(listOf(ADDRESS), opened())
        later()
        tap(TWO_LINKS, "http://example.org/help")
        assertEquals(listOf("http://example.org/help"), opened())
        compose.onNodeWithText(TWO_LINKS).assertExists()
    }

    @Test fun theLinksAndNothingElseLookLikeLinks() {
        for ((message, links) in listOf(TWO_LINKS to listOf(ADDRESS, "http://example.org/help"), OTHER_SCHEMES to emptyList(), NO_LINK to emptyList())) {
            show(message)
            val text = drawn(message).layoutInput
            assertEquals(message, links, text.text.spanStyles.map { message.substring(it.start, it.end) })
            for (look in text.text.spanStyles) {
                assertEquals(TextDecoration.Underline, look.item.textDecoration)
                assertNotEquals("a color of its own", text.style.color, look.item.color)
                assertEquals("the color of a button of words", drawn("Open").layoutInput.style.color, look.item.color)
            }
        }
    }

    @Test fun openIsThereForTheOneHttpsAddressAndOpensIt() {
        for (message in listOf(ONE_LINK, TWO_LINKS, "🔑 승인: $ADDRESS.")) {
            show(message)
            compose.onNodeWithText("Open").performClick()
            assertEquals(message, listOf(ADDRESS), opened())
            compose.onNodeWithText(message).assertExists()
            later()
        }
        for (message in listOf(NO_LINK, HTTP_ONLY, TWO_HTTPS, OTHER_SCHEMES)) {
            show(message)
            compose.onNodeWithText("Open").assertDoesNotExist()
            compose.onNodeWithText("Copy message").assertExists()
        }
    }

    @Test fun anAddressOfAnotherSchemeStaysText() {
        show(OTHER_SCHEMES)
        for (address in listOf("ssh://example.org", "intent://example.org", "https://bank.example@example.org")) tap(OTHER_SCHEMES, address)
        assertEquals(emptyList<String>(), opened())
        assertEquals(emptyList<String>(), spokenLinks(OTHER_SCHEMES).map { it.first })
    }

    @Test fun aDoubleTapOpensALinkOnce() {
        show(ONE_LINK)
        for ((what, press) in listOf("the link" to { tap(ONE_LINK, ADDRESS) }, "Open" to { compose.onNodeWithText("Open").performClick(); Unit })) {
            press()
            press()
            assertEquals(what, listOf(ADDRESS), opened())
            later()
            // The second tap selected the word under it, as in any text: a tap ends that first.
            if (what == "the link") {
                press()
                assertEquals("the tap that ends the selection", emptyList<String>(), opened())
                later()
            }
            press()
            assertEquals("$what, later", listOf(ADDRESS), opened())
            later()
        }
    }

    @Test fun anAddressWrittenInCapitalsOpensToo() {
        show("HTTPS://Example.org/approve")
        compose.onNodeWithText("Open").performClick()
        // Android compares a scheme letter by letter: no browser takes "HTTPS".
        assertEquals(listOf("https://Example.org/approve"), opened())
    }

    @Test fun withoutABrowserTheDialogSaysSoAndKeepsTheMessage() {
        show(ONE_LINK)
        for (open in listOf({ compose.onNodeWithText("Open").performClick(); Unit }, { tap(ONE_LINK, ADDRESS) })) {
            shadowOf(app).checkActivities(true)
            open()
            compose.onNodeWithContentDescription(NO_BROWSER).assertExists()
            compose.onNodeWithText("Copy message").performClick()
            assertEquals(ONE_LINK, copied())
            later()
            shadowOf(app).checkActivities(false)
            open()
            assertEquals(listOf(ADDRESS), opened())
            compose.onNodeWithContentDescription(NO_BROWSER).assertDoesNotExist()
            later()
        }
    }

    @Test fun talkBackSaysThatNoAppOpensTheLink() {
        val live = LiveSpeech(compose)
        live.enableScreenReader()
        show(ONE_LINK)
        live.attach(dialogView())
        live.settle()
        val before = live.mark()
        shadowOf(app).checkActivities(true)
        compose.onNodeWithText("Open").performClick()
        live.settle()
        assertEquals(listOf(listOf(NO_BROWSER)), live.readOut(before))
    }

    @Test fun aRefusedLinkIsSaidInTheDialogAndNeverLogged() {
        var refuses = true
        show(ONE_LINK) { base ->
            object : ContextWrapper(base) {
                override fun startActivity(intent: Intent) {
                    if (refuses) throw SecurityException("not allowed: ${intent.dataString}")
                    super.startActivity(intent)
                }
            }
        }
        for (open in listOf({ tap(ONE_LINK, ADDRESS) }, { compose.onNodeWithText("Open").performClick(); Unit })) {
            refuses = true
            open()
            compose.onNodeWithContentDescription(REFUSED).assertExists()
            compose.onNodeWithText("Copy message").performClick()
            assertEquals(ONE_LINK, copied())
            later()
            refuses = false
            open()
            assertEquals(listOf(ADDRESS), opened())
            compose.onNodeWithContentDescription(REFUSED).assertDoesNotExist()
            later()
        }
        assertNothingLogged("example.org")
    }

    @Test fun anOpenedLinkIsNeverLogged() {
        show(ONE_LINK)
        compose.onNodeWithText("Open").performClick()
        assertEquals(listOf(ADDRESS), opened())
        assertNothingLogged("example.org", "alice")
    }

    @Test fun keysTypedForTheTerminalOpenNothing() {
        val tab = KeyEvent.KEYCODE_TAB
        val enter = KeyEvent.KEYCODE_ENTER
        for (keys in listOf(listOf(enter), listOf(KeyEvent.KEYCODE_SPACE), listOf(tab, enter), listOf(tab, tab, enter), listOf(tab, tab, tab, enter))) {
            show(ONE_LINK)
            keys.forEach(::press)
            assertEquals("$keys", emptyList<String>(), opened())
        }
        show(TWO_LINKS)
        assertEquals("before a touch", listOf("Hide", "Copy message"), stops())
    }

    @Test fun afterATouchTheKeysReachEachLinkAndOpen() {
        show(TWO_LINKS)
        compose.onNodeWithText("alice@studio").performTouchInput { click() }
        assertEquals(listOf(ADDRESS, "http://example.org/help", "Hide", "Open", "Copy message"), stops())
    }

    @Test fun theKeyHighlightLiesOnTheAddressAlone() {
        for ((message, address) in listOf(TWO_LINKS to ADDRESS, WRAPPED to LONG_ADDRESS)) {
            show(message)
            compose.onNodeWithText("alice@studio").performTouchInput { click() }
            val before = picture()
            press(KeyEvent.KEYCODE_TAB)
            later() // the highlight fades in
            val after = picture()
            fun changed(x: Int, y: Int) = before.getPixel(x, y) != after.getPixel(x, y)

            // On a line that goes on it reaches the edge of the text, as a selection does.
            val text = drawn(message)
            val corner = compose.onNodeWithText(message).fetchSemanticsNode().positionInWindow
            val first = message.indexOf(address)
            val last = first + address.length - 1
            val lines = (text.getLineForOffset(first)..text.getLineForOffset(last)).map { line ->
                val left = if (line == text.getLineForOffset(first)) text.getBoundingBox(first).left else 0f
                val right = if (line == text.getLineForOffset(last)) text.getBoundingBox(last).right else text.size.width.toFloat()
                Rect(left, text.getLineTop(line), right, text.getLineBottom(line)).translate(corner)
            }
            assertEquals("$address wraps", address == LONG_ADDRESS, lines.size > 1)
            for (line in lines) for (x in listOf(line.left + 2, line.right - 3)) assertTrue("over $address at $x of $line", changed(x.toInt(), line.top.toInt() + 2))
            val beside = (0 until before.height).flatMap { y -> (0 until before.width).filter { x -> changed(x, y) }.map { x -> Offset(x + 0.5f, y + 0.5f) } }
                .filter { at -> lines.none { it.inflate(1f).contains(at) } }
            assertEquals("beside $address", emptyList<Offset>(), beside.take(5))
        }
    }

    @Test fun withAnAccessibilityServiceTheKeysReachEachLinkAtOnce() {
        val manager = app.getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        try {
            show(TWO_LINKS)
            assertEquals(listOf(ADDRESS, "http://example.org/help", "Hide", "Open", "Copy message"), stops())
        } finally {
            shadowOf(manager).setEnabled(false)
        }
    }

    @Test fun backHidesTheMessageAndOpensNothing() {
        show(ONE_LINK)
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText(ONE_LINK).assertDoesNotExist()
        assertEquals(emptyList<String>(), opened())
    }

    @Test fun eachLoginAndEachNewMessageOpensItsOwnAddress() {
        val second = SshQuestion(2, "notice", "ssh://bob@b", "https://b.example/2")
        val instead = SshQuestion(3, "notice", "ssh://bob@b", "https://b.example/3")
        questions.handle(listOf(SshQuestion(1, "notice", "ssh://alice@a", "https://a.example/1"), second))
        compose.setContent { VeloTheme(size = UiSize.Medium) { SshQuestionDialog(questions) } }
        compose.onNodeWithText("alice@a").assertExists()
        compose.onNodeWithText("Hide").performClick()
        compose.onNodeWithText("bob@b").assertExists()
        compose.onNodeWithText("Open").performClick()
        assertEquals(listOf("https://b.example/2"), opened())
        questions.handle(listOf(instead))
        compose.onNodeWithText("Open").performClick()
        assertEquals("the message that took its place", listOf("https://b.example/3"), opened())
        questions.handle(emptyList())
        compose.onNodeWithText("Open").assertDoesNotExist()
        assertEquals(emptyList<String>(), opened())
    }

    @Test @Config(qualifiers = "w344dp-h882dp-420dpi", fontScale = 2f) fun inANarrowWindowLargeTextLeavesRoomForAll() = assertAllFits()

    @Test @Config(qualifiers = "w880dp-h344dp-land-420dpi", fontScale = 2f) fun inALowWindowLargeTextLeavesRoomForAll() = assertAllFits()

    /** Every button stands on the screen with its whole label, over a message that scrolls to its last line, where its address is. */
    private fun assertAllFits() {
        show(LONG_MESSAGE)
        val screen = compose.onNodeWithText("Hide").fetchSemanticsNode().root!!.semanticsOwner.rootSemanticsNode.boundsInRoot
        val message = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        fun assertButtons() {
            for (label in listOf("Hide", "Open", "Copy message")) {
                val button = compose.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.runOnIdle { button.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
                assertFalse("$label is cut", layouts.single().let { it.didOverflowHeight || it.isLineEllipsized(it.lineCount - 1) })
                assertEquals("$label is on the screen", button.boundsInRoot, button.boundsInRoot.intersect(screen))
                assertEquals("$label is whole", button.size.height.toFloat(), button.boundsInRoot.height, 1f)
                assertTrue("$label is under the message", button.boundsInRoot.top >= message.bottom)
            }
        }
        fun address(): Rect {
            val top = compose.onNodeWithText(LONG_MESSAGE).fetchSemanticsNode().positionInRoot
            val text = drawn(LONG_MESSAGE)
            return text.getPathForRange(LONG_MESSAGE.indexOf(ADDRESS), LONG_MESSAGE.length).getBounds().translate(top)
        }
        assertButtons()
        assertTrue("the address is further down", address().top > message.bottom)
        repeat(12) { compose.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        assertButtons()
        val whole = address()
        assertTrue("$whole is in $message", whole.top >= message.top && whole.bottom <= message.bottom && whole.left >= message.left && whole.right <= message.right)
        assertEquals("a swipe opens nothing", emptyList<String>(), opened())
        shadowOf(app).checkActivities(true)
        for (time in 1..2) {
            repeat(12) { compose.onNode(hasScrollAction()).performTouchInput { swipeDown() } }
            compose.onNodeWithContentDescription(NO_BROWSER).assertIsNotDisplayed()
            compose.onNodeWithText("Open").performClick()
            compose.waitForIdle()
            val line = compose.onNodeWithContentDescription(NO_BROWSER).assertIsDisplayed().fetchSemanticsNode()
            assertEquals("the line is whole, time $time", line.size.height.toFloat(), line.boundsInRoot.height, 1f)
            assertButtons()
            later()
        }
    }

    @Test fun talkBackFindsEachLinkByItsWholeAddress() {
        show(TWO_LINKS)
        val links = spokenLinks(TWO_LINKS)
        assertEquals(listOf(ADDRESS, "http://example.org/help"), links.map { it.first })
        links[1].second()
        assertEquals(listOf("http://example.org/help"), opened())
        compose.onNodeWithText("Open")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Open $ADDRESS")))
    }

    /** The key stops of the links ([stops]) are for keys alone: a screen reader has the links in the text. */
    @Test fun talkBackStopsOnceAtTheMessageAndAtEachButton() {
        show(TWO_LINKS)
        val stops = compose.runOnIdle { Speech.focusableNodes(dialogView()).map { it.second } }
        assertEquals(listOf("This host is waiting", "alice@studio", TWO_LINKS, "Hide", "Open $ADDRESS", "Copy message").map(::listOf), stops)
    }

    @Test fun aLongPressSelectsAlsoOnALinkAndOpensNothing() {
        for ((word, selected) in listOf("device" to "device", "example" to "example.org", "approve" to "approve")) {
            show(ONE_LINK)
            val at = place(ONE_LINK, word)
            compose.onNodeWithText(ONE_LINK).performTouchInput { longClick(at) }
            assertEquals(word, emptyList<String>(), opened())
            compose.onNodeWithText(ONE_LINK).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
            compose.waitForIdle()
            assertEquals(selected, copied())
        }
    }

    @Test fun aTapWhileTextIsSelectedOnlyEndsTheSelection() {
        show(ONE_LINK)
        val device = place(ONE_LINK, "device")
        compose.onNodeWithText(ONE_LINK).performTouchInput { longClick(device) }
        later()
        tap(ONE_LINK, ADDRESS)
        assertEquals("the tap that ends the selection", emptyList<String>(), opened())
        later()
        compose.onNodeWithText(ONE_LINK).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        compose.waitForIdle()
        assertEquals("nothing is selected any more", null, copied())
        tap(ONE_LINK, ADDRESS)
        assertEquals("the next one", listOf(ADDRESS), opened())
    }

    @Test fun aLongPressBesideAShortLineSelectsToo() {
        show(ONE_LINK)
        compose.onNodeWithText(ONE_LINK).performTouchInput { longClick(Offset(right - 1, bottom - 1)) }
        compose.onNodeWithText(ONE_LINK).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        compose.waitForIdle()
        assertEquals("approve", copied())
        val block = compose.onNode(hasScrollAction()).fetchSemanticsNode().size.width
        val padding = with(compose.density) { veloSizes(UiSize.Medium).rowPadding.roundToPx() }
        assertEquals("the text is as wide as its block", block - 2 * padding, compose.onNodeWithText(ONE_LINK).fetchSemanticsNode().size.width)
    }

    @Test fun anAddressThatWrapsTakesATapOnEachOfItsLines() {
        show(WRAPPED)
        assertTrue("on lines of their own", place(WRAPPED, "example").y < place(WRAPPED, "abcdef", last = true).y)
        for (last in listOf(false, true)) {
            tap(WRAPPED, if (last) "abcdef" else "example", last)
            assertEquals(listOf(LONG_ADDRESS), opened())
            later()
        }
    }

    @Test fun onlyAnAddressItselfTakesATap() {
        show(ONE_LINK)
        tap(ONE_LINK, "device")
        val end = place(ONE_LINK, "e", last = true)
        compose.onNodeWithText(ONE_LINK).performTouchInput { click(end + Offset(end.y, 0f)) }
        assertEquals("the word above it, and the blank after it", emptyList<String>(), opened())
        show(TWO_LINKS)
        val from = place(TWO_LINKS, ADDRESS)
        val to = place(TWO_LINKS, "http://example.org/help")
        compose.onNodeWithText(TWO_LINKS).performTouchInput { swipe(from, to, 100) }
        assertEquals("a finger that comes down on one and leaves the other", emptyList<String>(), opened())
        // All of its last letter, and nothing of the blank before its first.
        val first = TWO_LINKS.indexOf(ADDRESS)
        for ((letter, address) in listOf(first - 1 to emptyList(), first + ADDRESS.length - 1 to listOf(ADDRESS))) {
            val edge = drawn(TWO_LINKS).getBoundingBox(letter).centerRight - Offset(1f, 0f)
            compose.onNodeWithText(TWO_LINKS).performTouchInput { click(edge) }
            assertEquals("the right edge of letter $letter", address, opened())
        }
        // A short button takes a touch near it too, which a link's key stop ([stops]) must not.
        show(LONG_MESSAGE)
        repeat(12) { compose.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        val scroller = compose.onNode(hasScrollAction()).fetchSemanticsNode().positionInRoot
        val text = compose.onNodeWithText(LONG_MESSAGE).fetchSemanticsNode()
        val edge = text.positionInRoot + drawn(LONG_MESSAGE).getBoundingBox(LONG_MESSAGE.length - 1).bottomLeft - scroller
        val dp = compose.density.density
        for (beside in listOf(Offset(0f, 3 * dp), Offset(0f, 6 * dp), Offset(0f, 10 * dp))) {
            compose.onNode(hasScrollAction()).performTouchInput { click(edge + beside) }
            assertEquals("${beside.y / dp} dp under the address", emptyList<String>(), opened())
            later()
        }
        tap(LONG_MESSAGE, ADDRESS)
        assertEquals(listOf(ADDRESS), opened())
    }

    @Test fun aMouseClickOpensALink() {
        show(ONE_LINK)
        val at = place(ONE_LINK, ADDRESS)
        compose.onNodeWithText(ONE_LINK).performMouseInput { click(at) }
        assertEquals(listOf(ADDRESS), opened())
    }
}
