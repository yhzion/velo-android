package io.github.yhzion.velo.ui

// A stand-in until #379 lands: when it does, replace this rule with KeyLayoutNative's key-group rule
// (native/src/input) and delete this table. It is the colour table of #381, kept in Kotlin for now.

/** What a key of the key bar is for, which picks its keycap's colours (Caps board, #381). */
enum class KeyCapGroup { Escape, Base, Modifier, Navigation }

/**
 * The group of [key]: Esc alone, the modifiers, the keys that move the cursor, and every other key,
 * also one the app does not know, with the keys that type and edit.
 */
fun keyCapGroup(key: String): KeyCapGroup = when (keyGroup(key)) {
    KeyGroup.Modifiers -> KeyCapGroup.Modifier
    KeyGroup.Navigation -> KeyCapGroup.Navigation
    KeyGroup.Editing -> if (key == "Esc") KeyCapGroup.Escape else KeyCapGroup.Base
}
