package io.github.yhzion.velo.ui

import androidx.compose.ui.platform.ViewConfiguration

/**
 * The phone's [ViewConfiguration] with [longPressTimeoutMillis] overridden for a JVM test (#792). Robolectric's
 * long-press timeout is Android's default, 400 ms, the same value a fixed fallback would give: a test that guards a
 * value coming from the phone's own setting wraps [androidx.compose.ui.platform.LocalViewConfiguration.current]
 * with another timeout and reads it back.
 */
class FakeViewConfiguration(
    private val base: ViewConfiguration,
    override val longPressTimeoutMillis: Long = 1_500,
) : ViewConfiguration by base
