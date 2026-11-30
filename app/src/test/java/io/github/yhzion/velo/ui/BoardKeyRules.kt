package io.github.yhzion.velo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import io.github.yhzion.velo.ui.theme.UiSize
import io.github.yhzion.velo.ui.theme.VeloTheme

/**
 * The key groups of the Caps board's table (#381), for a test that draws keycaps: a JVM test cannot ask the core, so
 * the answers are written out. A key not listed is [KeyCapGroup.Base], as [FakeKeyLayoutRules] answers.
 */
val BoardKeyGroups: Map<String, KeyCapGroup> =
    mapOf("Esc" to KeyCapGroup.Escape) +
        listOf("Ctrl", "Alt", "Shift").associateWith { KeyCapGroup.Modifier } +
        listOf("Left", "Down", "Up", "Right", "Home", "End", "PgUp", "PgDn").associateWith { KeyCapGroup.Navigation }

/**
 * Key layout rules that answer the board's groups ([BoardKeyGroups]) and nothing else of note: what a test that only
 * draws the key bar provides as [LocalKeyLayoutRules]. One for all, so that providing it again changes nothing.
 */
val BoardKeyRules: KeyLayoutRules = FakeKeyLayoutRules(groups = BoardKeyGroups)

/**
 * Typing group rules that dim nothing and say nothing of the phone: what a test that only draws the Keyboard settings
 * provides as [LocalTypingFeelRules] (#402).
 */
val BoardTypingRules: TypingFeelRules = FakeTypingFeelRules()

/** [content] with [BoardKeyRules], and [BoardTypingRules] for a test that draws the Keyboard settings. */
@Composable
fun WithBoardKeyRules(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalKeyLayoutRules provides BoardKeyRules, LocalTypingFeelRules provides BoardTypingRules, content = content)
}

/** [VeloTheme] at [size] with [BoardKeyRules]: the theme of a test that draws the key bar. */
@Composable
fun BoardTheme(size: UiSize = UiSize.Medium, content: @Composable () -> Unit) {
    WithBoardKeyRules { VeloTheme(size, content = content) }
}
