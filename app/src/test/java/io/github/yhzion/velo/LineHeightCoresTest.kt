package io.github.yhzion.velo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.yhzion.velo.fidelity.CorePackage
import io.github.yhzion.velo.fidelity.ShadowVeloCore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Each core hears the terminal's line height as the effective `fontLineHeight` (#907): the font's own line height times
 * the person's factor, with its settings as it is made, and again when the font changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [ShadowVeloCore::class], instrumentedPackages = [CorePackage])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LineHeightCoresTest {
    private lateinit var app: AppController

    @Before fun start() {
        ShadowVeloCore.commands.clear()
        val (a, remote) = appWithOneRemote(ApplicationProvider.getApplicationContext<Application>())
        app = a
        awaitFirstDial(checkNotNull(app.connectionOf(remote)))
    }

    @After fun stop() {
        app.destroy()
        ShadowVeloCore.commands.clear()
    }

    /** Every `fontLineHeight` sent, as the number its setting carried. */
    private fun sent(): List<Float> = ShadowVeloCore.commands
        .filter { "\"fontLineHeight\"" in it }
        .map { it.substringAfter("\"value\":").substringBefore('}').toFloat() }

    @Test fun aCoreHearsTheFontsOwnLineHeightAtTheDefaultFactor() {
        assertEquals(1f, app.settings.lineHeightScale, 0f)
        assertEquals(listOf(effectiveLineHeight(app.rasterizer.lineHeight, 1f)), sent())
    }

    @Test fun aFontChangeSendsTheHeightAgainWithTheCurrentFactor() {
        app.settings.saveLineHeightScale(1.5f)
        ShadowVeloCore.commands.clear()
        app.pushFont()
        assertEquals(listOf(effectiveLineHeight(app.rasterizer.lineHeight, 1.5f)), sent())
        assertEquals(app.rasterizer.lineHeight * 1.5f, sent().single(), 0f)
    }
}
