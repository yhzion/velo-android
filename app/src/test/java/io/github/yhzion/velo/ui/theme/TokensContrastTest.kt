package io.github.yhzion.velo.ui.theme

import io.github.yhzion.velo.TerminalPalette
import io.github.yhzion.velo.TerminalRole
import io.github.yhzion.velo.terminalContrast
import io.github.yhzion.velo.terminalPresets
import io.github.yhzion.velo.ui.FloatingAlpha
import io.github.yhzion.velo.ui.moveMarks
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** WCAG 2.x relative luminance of an opaque sRGB colour. */
private fun luminance(c: Color): Double {
    fun linear(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
}

/** WCAG 2.x contrast ratio, 1 (the same) to 21 (black on white). */
private fun contrast(a: Color, b: Color): Double {
    require(a.alpha == 1f && b.alpha == 1f) { "Composite translucent colours before checking contrast" }
    val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (hi + 0.05) / (lo + 0.05)
}

/** One colour on another, by name, so a failure says which pair. */
private class Pair(val what: String, val on: String, val fg: Color, val bg: Color)

/** A surface group as it is drawn: a name and the fills its content can sit on. */
private class Drawn(val name: String, val c: SurfaceColors, val surfaces: List<Color>, val textOnGlass: Boolean, val rows: Boolean = true)

class TokensContrastTest {
    private val production = listOf("dark" to VeloPalettes.dark, "light" to VeloPalettes.light)
    private val appearances = production + ("reference light" to ReferencePalettes.light)

    /** Every ninth of each channel: 729 colours, the corners of the colour cube among them. */
    private val anyColour: List<Color> = buildList {
        for (r in 0..8) for (g in 0..8) for (b in 0..8) add(Color(r / 8f, g / 8f, b / 8f))
    }

    /**
     * The surface groups and the raised card, which keeps the colours of the sheet
     * or the sidebar it stands on. An overlay shows a blur of the terminals through its fill, and
     * a terminal can show any colour: its surface is taken over every colour of [anyColour], as
     * the material the app draws ([VeloColors.overlayOver]).
     */
    private fun groups(colors: VeloColors): List<Drawn> = listOfNotNull(
        Drawn("backdrop", colors.backdrop, listOf(colors.backdrop.surface), textOnGlass = false),
        Drawn("sidebar", colors.sidebar, listOf(colors.sidebar.surface), textOnGlass = true),
        Drawn("chrome", colors.chrome, listOf(colors.chrome.surface), textOnGlass = true),
        // The opaque fallback and the actual material. A menu drops the outer dim layer,
        // but Glass.kt still applies the same matrix to its captured background.
        Drawn("overlay", colors.overlay, listOf(colors.overlay.surface) + anyColour.map(colors::overlayOver), textOnGlass = true),
        Drawn("sheet", colors.sheet, listOf(colors.sheet.surface), textOnGlass = true),
        if (colors !== ReferencePalettes.light)
            Drawn("settings nav", colors.settingsNav, listOf(colors.settingsNav.surface), textOnGlass = true) else null,
        // The old reference makes no provision for a card on its black sidebar.
        Drawn("card on the sheet", colors.sheet, listOf(colors.raised), textOnGlass = true, rows = false),
        if (colors !== ReferencePalettes.light)
            Drawn("card on the sidebar", colors.sidebar, listOf(colors.sidebar.raised), textOnGlass = true, rows = false) else null,
    )

    /** Every place text is drawn: body, secondary and destructive text on a surface, on glass and on a selected row. */
    private fun textPairs(g: Drawn): List<Pair> = buildList {
        val c = g.c
        for (s in g.surfaces) {
            add(Pair("text", "surface", c.text, s))
            add(Pair("secondary", "surface", c.secondary, s))
            add(Pair("dangerText", "surface", c.dangerText, s))
        }
        add(Pair("text", "selected", c.text, c.selected))
        add(Pair("secondary", "selected", c.secondary, c.selected))
        // The glyph of a capsule icon that is on is drawn with this pair too: the Activity eye (#660).
        add(Pair("onAccent", "accent", c.onAccent, c.accent))
        add(Pair("onDanger", "danger", c.onDanger, c.danger))
        if (g.textOnGlass) {
            add(Pair("onGlass", "glass", c.onGlass, c.glass))
            add(Pair("onGlass", "glassSelected", c.onGlass, c.glassSelected))
            add(Pair("secondary", "glass", c.secondary, c.glass))
            add(Pair("placeholder", "glass", c.placeholder, c.glass))
        }
    }

    /** Every icon or mark that says something by itself: the state colours, and the glyph of an icon-only control. */
    private fun markPairs(g: Drawn): List<Pair> = buildList {
        val c = g.c
        val states = listOf("accent" to c.accent, "ok" to c.ok, "warning" to c.warning, "danger" to c.danger)
        for ((name, color) in states) {
            for (s in g.surfaces) add(Pair(name, "surface", color, s))
            add(Pair(name, "selected", color, c.selected))
            if (g.textOnGlass) add(Pair(name, "glass", color, c.glass))
        }
        add(Pair("onGlass", "glass", c.onGlass, c.glass))
        add(Pair("onGlass", "glassSelected", c.onGlass, c.glassSelected))
    }

    /** The pairs below [least], each once with its worst ratio (an overlay has hundreds of surfaces). */
    private fun failures(least: Double, pairs: (Drawn) -> List<Pair>): List<String> = buildList {
        for ((appearance, colors) in appearances) for (g in groups(colors)) {
            val worst = LinkedHashMap<String, Double>()
            for (p in pairs(g)) {
                val ratio = contrast(p.fg, p.bg)
                if (ratio < least) worst.merge("$appearance ${g.name}: ${p.what} on ${p.on}", ratio, ::minOf)
            }
            for ((pair, ratio) in worst) add("$pair is %.2f".format(ratio))
        }
    }

    @Test fun theContrastFunctionAgreesWithKnownRatios() {
        assertEquals(21.0, contrast(Color.Black, Color.White), 0.001)
        assertEquals(1.0, contrast(Color(0xFF336FB1), Color(0xFF336FB1)), 0.001)
        // #767676 is the lightest grey that passes 4.5 on white; #777777 is the first that fails.
        assertEquals(4.54, contrast(Color(0xFF767676), Color.White), 0.005)
        assertEquals(4.48, contrast(Color(0xFF777777), Color.White), 0.005)
    }

    @Test fun everyTextReachesFourPointFiveOnWhatItIsDrawnOn() {
        assertEquals(emptyList<String>(), failures(4.5, ::textPairs))
    }

    @Test fun everyMarkThatCarriesMeaningReachesThree() {
        assertEquals(emptyList<String>(), failures(3.0, ::markPairs))
    }

    @Test fun aParagraphOnACardOrADialogIsReadable() {
        for ((appearance, colors) in appearances) {
            val ratio = contrast(colors.textOnRaised, colors.raised)
            assertTrue("$appearance textOnRaised on raised is %.2f".format(ratio), ratio >= 4.5)
        }
    }

    @Test fun eachConfiguredCardKeepsItsOwnBodyAndSupportingTextReadable() {
        // An override may change just one card. The sheet aliases above cannot catch it.
        for ((name, colors) in production) for (group in groups(colors).filter { it.rows }) {
            val c = group.c
            for ((role, ink) in listOf("text" to c.text, "textOnRaised" to c.textOnRaised)) {
                val ratio = contrast(ink, c.raised)
                assertTrue("$name ${group.name} $role on raised is $ratio", ratio >= 4.5)
            }
        }
    }

    @Test fun aCardStandsOutOfTheSheetByItsEdge() {
        // The card's fill is a step above the sheet; its border, the divider, is what draws its shape.
        for ((appearance, colors) in appearances) {
            val ratio = maxOf(contrast(colors.raised, colors.sheet.surface), contrast(colors.sheet.divider, colors.raised))
            assertTrue("$appearance raised %.3f".format(ratio), ratio >= 1.1)
        }
    }

    @Test fun aSelectedRowShowsOnItsSurface() {
        // The Duo's own pill is this faint: 1.12 on the sidebar. Below 1.1 it cannot be seen.
        for ((appearance, colors) in appearances) for (g in groups(colors).filter { it.rows }) for (s in g.surfaces) {
            val ratio = contrast(g.c.selected, s)
            assertTrue("$appearance ${g.name}: selected on its surface is %.3f".format(ratio), ratio >= 1.1)
        }
    }

    @Test fun aSelectedRowIsOnOneSideOfAnOverlayWhateverIsBehindIt() {
        // Lighter than the overlay over one colour and darker over another would mean that it vanishes somewhere between.
        for ((appearance, colors) in appearances) {
            val sides = anyColour.map { luminance(colors.overlay.selected) > luminance(colors.overlayOver(it)) }
            assertEquals("$appearance overlay", 1, sides.distinct().size)
        }
    }

    @Test fun anOverlayIsItsMeasuredColourOverTheGroundItWasMeasuredOn() {
        // The sheet of the iOS app reads #2E323E over a dimmed terminal and #ECEDF1 over a dimmed grey: the anchors.
        for ((appearance, colors) in appearances) {
            val scrim = colors.scrim.alpha
            fun undimmed(v: Float) = v / (1 - scrim)
            val behind = Color(undimmed(colors.overlayAnchor.red), undimmed(colors.overlayAnchor.green), undimmed(colors.overlayAnchor.blue))
            assertTrue(appearance, contrast(colors.overlayOver(behind), colors.overlay.surface) < 1.02)
        }
    }

    @Test fun whatIsBehindAnOverlayShowsInIt() {
        // A blur that cannot be seen is no blur. Red, green and blue behind an overlay give fills
        // that differ by 15 % of a channel or more (at a 10 % share of the picture they differed by 6 % and
        // a capture showed next to nothing); black and white give two fills as well.
        fun apart(a: Color, b: Color) = maxOf(kotlin.math.abs(a.red - b.red), kotlin.math.abs(a.green - b.green), kotlin.math.abs(a.blue - b.blue))
        for ((appearance, colors) in appearances) {
            val fills = listOf(Color.Red, Color.Green, Color.Blue).map { colors.overlayOver(it) }
            for (a in fills.indices) for (b in a + 1 until fills.size) {
                assertTrue("$appearance: fills $a and $b are %.3f apart".format(apart(fills[a], fills[b])), apart(fills[a], fills[b]) >= 0.15f)
            }
            val grey = apart(colors.overlayOver(Color.Black), colors.overlayOver(Color.White))
            assertTrue("$appearance: over black and over white are %.3f apart".format(grey), grey >= 0.04f)
        }
    }

    @Test fun aGlassControlShowsOnItsSurfaceByItsFillOrItsEdge() {
        for ((appearance, colors) in appearances) for (g in groups(colors)) for (s in g.surfaces) {
            val ratio = maxOf(contrast(g.c.glass, s), contrast(g.c.glassEdge, s))
            assertTrue("$appearance ${g.name}: glass on its surface is %.3f".format(ratio), ratio >= 1.25)
        }
    }

    @Test fun aSelectedCellShowsInsideItsGlass() {
        for ((appearance, colors) in appearances) for (g in groups(colors)) {
            val ratio = contrast(g.c.glassSelected, g.c.glass)
            assertTrue("$appearance ${g.name}: glassSelected on glass is %.3f".format(ratio), ratio >= 1.1)
        }
    }

    /** #1188: Dark's sidebar pill reaches 1.30 or more on its surface while its secondary text still reaches 4.5. */
    @Test fun darkSidebarSelectedStandsOutWhileSecondaryReads() {
        val dark = VeloPalettes.dark
        val selected = contrast(dark.sidebar.selected, dark.sidebar.surface)
        assertTrue("dark sidebar selected %.3f".format(selected), selected >= 1.30)
        val secondary = contrast(dark.sidebar.secondary, dark.sidebar.selected)
        assertTrue("dark secondary on selected %.3f".format(secondary), secondary >= 4.5)
    }

    @Test fun disabledTextIsDimmerThanSecondaryAndStillThere() {
        for ((appearance, colors) in appearances) for (g in groups(colors)) for (s in g.surfaces) {
            val disabled = contrast(g.c.disabled, s)
            assertTrue("$appearance ${g.name}: disabled %.2f".format(disabled), disabled < contrast(g.c.secondary, s) && disabled >= 1.8)
        }
    }

    @Test fun disabledButtonsStayVisibleOnTheirActualFills() {
        // Regular disabled buttons use selected, dialog actions and switches use glass.
        // Only unavailable controls qualify. Explanations and tappable rows are ordinary text.
        for ((name, palette) in production) for (g in groups(palette).filter { it.textOnGlass }) {
            for (fill in listOf(g.c.selected, g.c.glass)) {
                val ratio = contrast(g.c.disabled, fill)
                assertTrue("$name ${g.name} disabled $ratio", ratio >= 1.8 && ratio < contrast(g.c.secondary, fill))
            }
        }
    }

    @Test fun theWorkspaceSidebarAndTheBackdropFollowTheAppearance() {
        // #1113: since Rex for iOS build 1868 (7 Nov 2026) the sessions drawer and the space around the panes take
        // the light or dark appearance. Dark keeps its black and near-black; Light is light with dark text.
        for ((name, colors) in production) for ((group, c) in listOf("sidebar" to colors.sidebar, "backdrop" to colors.backdrop)) {
            val (fill, ink) = luminance(c.surface) to luminance(c.text)
            assertTrue("$name $group: %.3f under %.3f".format(fill, ink), if (colors.dark) fill < 0.01 && ink > 0.6 else fill > 0.6 && ink < 0.05)
        }
        assertEquals(Color(0xFF000000), VeloPalettes.dark.backdrop.surface)
        assertEquals(Color(0xFF0B0C11), VeloPalettes.dark.sidebar.surface)
        // The earlier reading of the light demo video (L06, L09), black there too, stays with the reference only.
        for (c in listOf(ReferencePalettes.light.sidebar, ReferencePalettes.light.backdrop)) assertTrue(luminance(c.surface) < 0.01)
    }

    @Test fun theBackdropStandsApartFromThePanesAndTheSidebar() {
        // Dark's black is 1.11 under chrome (the pane header, the rail) and 1.07 under the sidebar; Light keeps the steps.
        for ((name, colors) in production) {
            val panes = contrast(colors.backdrop.surface, colors.chrome.surface)
            val sidebar = contrast(colors.backdrop.surface, colors.sidebar.surface)
            assertTrue("$name backdrop under chrome %.3f".format(panes), panes >= 1.1)
            assertTrue("$name backdrop under the sidebar %.3f".format(sidebar), sidebar >= 1.05)
        }
    }

    @Test fun theOverviewChipsAndThePaneCaptionReadOnTheirFills() {
        // Pairs outside the groups: a session chip is chrome's glass under the backdrop's ink (SessionStrip), and the
        // caption under the panes is the appearance's textOnRaised on the backdrop (PaneCaption).
        for ((name, colors) in production) {
            val chip = colors.chrome
            val ink = colors.backdrop
            for (p in listOf(
                Pair("chip label", "chip", ink.secondary, chip.glass),
                Pair("current chip label", "current chip", ink.text, chip.glassSelected),
                Pair("caption", "backdrop", colors.textOnRaised, ink.surface),
            )) assertTrue("$name ${p.what} on ${p.on} %.2f".format(contrast(p.fg, p.bg)), contrast(p.fg, p.bg) >= 4.5)
            for (fill in listOf(chip.glass, chip.glassSelected)) {
                assertTrue("$name chip accent %.2f".format(contrast(ink.accent, fill)), contrast(ink.accent, fill) >= 3.0)
            }
            // The cells of the tabs a chip does not show are the backdrop's glass edge, on a chip and on the current one:
            // dim, as disabled text may be, and still there (Dark 3.44 and 2.53).
            for ((on, fill) in listOf("chip" to chip.glass, "current chip" to chip.glassSelected)) {
                val cell = contrast(ink.glassEdge, fill)
                assertTrue("$name unshown tab cell on $on %.2f".format(cell), cell >= 1.8)
            }
        }
    }

    @Test fun aPaneMovesMarksReadOnTheCardTheyAreDrawnOn() {
        // A pane move (PaneDrag) outlines the place under the finger in the accent and draws the floating panes faint, in
        // place, over each card. A card that shows its panes shows the terminal; with no look applied (Server colors,
        // #1174) its marks keep the standard Dark backdrop over the terminal's default background (black, see below), and
        // a card of plain glass and the New Tab card follow the appearance.
        val terminal = Color(0xFF000000)
        val darkFloating = floatingPlace(moveMarks(VeloPalettes.dark, keepsSurface = true), terminal)
        val failures = buildList {
            for ((name, colors) in production) {
                val onPanes = moveMarks(colors, keepsSurface = true)
                val place = contrast(onPanes.accent, terminal)
                if (place < 3.0) add("$name place on the terminal is %.2f".format(place))
                // Faint, not gone: the name on its veil reads 2.46 over the terminal, the same in both appearances.
                val (veil, label) = floatingPlace(onPanes, terminal)
                if (veil to label != darkFloating) add("$name floating pane's name on the terminal is %.2f".format(contrast(label, veil)))
                // A card of glass and the New Tab card, on the backdrop, keep the appearance's own ink.
                val onGlass = moveMarks(colors, keepsSurface = false)
                if (onGlass !== colors.backdrop) add("$name marks on glass are not the appearance's")
                val newTab = contrast(onGlass.accent, colors.backdrop.surface)
                if (newTab < 3.0) add("$name place on the New Tab card is %.2f".format(newTab))
            }
            // Light's own ink reads on its white glass card (8.47 and 17.07), where Dark's accent would read 2.6. Dark's
            // grey glass card is as it was before #1113.
            val light = VeloPalettes.light
            val onLightGlass = moveMarks(light, keepsSurface = false)
            val glassPlace = contrast(onLightGlass.accent, light.backdrop.glass)
            if (glassPlace < 3.0) add("light place on a glass card is %.2f".format(glassPlace))
            val glassName = contrast(onLightGlass.text, light.backdrop.glass)
            if (glassName < 4.5) add("light outline name on a glass card is %.2f".format(glassName))
        }
        assertEquals(emptyList<String>(), failures)
    }

    /** A floating pane's faint place over [under]: its veil, and its name on the veil, at the move's [FloatingAlpha]. */
    private fun floatingPlace(marks: SurfaceColors, under: Color): kotlin.Pair<Color, Color> {
        val veil = marks.surface.copy(alpha = FloatingAlpha).compositeOver(under)
        return veil to marks.text.copy(alpha = FloatingAlpha).compositeOver(veil)
    }

    /** #1153: the built-in looks read at the strength the mark starts at, light and dark, so none of them is strengthened. */
    @Test fun theBuiltInLooksKeepTheirMarksAtTheStartStrength() {
        for (look in terminalPresets) {
            val background = look[TerminalRole.Background]
            val atStart = terminalContrast(markOver(look[TerminalRole.Foreground], background, TerminalMarkAlpha), background)
            assertTrue("${look.name} at the start strength is %.2f".format(atStart), atStart >= TerminalMarkMinContrast)
            assertEquals(look.name, TerminalMarkAlpha, terminalMarkAlpha(look[TerminalRole.Foreground], background), 0f)
        }
    }

    /** #1153: a look whose text is as faint as a saved look may be needs a stronger mark to read, as strong as it takes and no more. */
    @Test fun aFaintLookStrengthensItsMarkAsFarAsItReads() {
        // The faintest text a look is saved with reaches 4.5 on its background; at the start strength its mark would reach about 2.
        for ((ink, background) in listOf(0x767676 to 0x000000, 0x707070 to 0xFFFFFF)) {
            assertTrue(terminalContrast(ink, background) >= 4.5)
            assertTrue(terminalContrast(markOver(ink, background, TerminalMarkAlpha), background) < TerminalMarkMinContrast)
            val alpha = terminalMarkAlpha(ink, background)
            assertTrue("alpha $alpha", alpha > TerminalMarkAlpha && alpha <= 1f)
            assertTrue(terminalContrast(markOver(ink, background, alpha), background) >= TerminalMarkMinContrast)
            assertTrue("$alpha is more than it takes: a hundredth less reads %.3f".format(terminalContrast(markOver(ink, background, alpha - 0.01f), background)),
                terminalContrast(markOver(ink, background, alpha - 0.01f), background) < TerminalMarkMinContrast)
        }
        val faint = TerminalPalette("Faint", List(TerminalRole.entries.size) { 0 }.toMutableList().also { it[TerminalRole.Foreground.ordinal] = 0x767676 })
        val mark = VeloPalettes.light.withTerminalLook(faint).markOnTerminal
        assertEquals(Color(0xFF767676.toInt()), mark.copy(alpha = 1f))
        assertTrue(mark.alpha > TerminalMarkAlpha && mark.alpha <= 1f)
        // Server colors leaves the terminal's look to the host: the palette, and its mark, stay as they are.
        assertEquals(VeloPalettes.light, VeloPalettes.light.withTerminalLook(TerminalPalette.Remote))
    }

    @Test fun theWholeSettingsPanelAndChromeFollowOneAppearance() {
        for ((name, colors) in production) {
            for (c in listOf(colors.sheet, colors.settingsNav, colors.chrome, colors.overlay)) {
                for (fill in listOf(c.surface, c.glass, c.selected, c.glassSelected, c.raised)) {
                    assertTrue("$name $fill", if (colors.dark) luminance(fill) < 0.1 else luminance(fill) > 0.5)
                }
            }
        }
        assertTrue(luminance(ReferencePalettes.light.chrome.surface) > 0.8)
        assertTrue(luminance(ReferencePalettes.light.overlay.surface) > 0.8)
    }

    @Test fun materialComponentsThatRemainAreReadableOnEverySurface() {
        // A switch, a slider, a chip, a text button and a snackbar draw with these pairs of the scheme.
        val failures = buildList {
            for ((appearance, colors) in appearances) for (g in groups(colors)) {
                val m = materialColors(g.c, colors.scrim)
                // Cards keep the parent scheme. Only the physical fill changes.
                for ((role, ink) in listOf("onSurface" to m.onSurface, "onSurfaceVariant" to m.onSurfaceVariant, "error" to m.error)) {
                    val worst = g.surfaces.minOf { contrast(ink, it) }
                    if (worst < 4.5) add("$appearance ${g.name}: $role on actual fill is %.2f".format(worst))
                }
                val pairs = listOf(
                    Pair("onSurface", "surface", m.onSurface, m.surface),
                    Pair("onBackground", "background", m.onBackground, m.background),
                    Pair("onSurfaceVariant", "surfaceVariant", m.onSurfaceVariant, m.surfaceVariant),
                    Pair("onSurfaceVariant", "surface", m.onSurfaceVariant, m.surface),
                    Pair("onSurface", "surfaceContainer", m.onSurface, m.surfaceContainer),
                    Pair("onSurface", "surfaceContainerHigh", m.onSurface, m.surfaceContainerHigh),
                    Pair("onSurface", "surfaceContainerHighest", m.onSurface, m.surfaceContainerHighest),
                    Pair("onSurfaceVariant", "surfaceContainerHighest", m.onSurfaceVariant, m.surfaceContainerHighest),
                    Pair("onPrimaryContainer", "primaryContainer", m.onPrimaryContainer, m.primaryContainer),
                    Pair("onErrorContainer", "errorContainer", m.onErrorContainer, m.errorContainer),
                    Pair("onPrimary", "primary", m.onPrimary, m.primary),
                    Pair("onSecondaryContainer", "secondaryContainer", m.onSecondaryContainer, m.secondaryContainer),
                    Pair("onError", "error", m.onError, m.error),
                    Pair("error", "surface", m.error, m.surface),
                    Pair("inverseOnSurface", "inverseSurface", m.inverseOnSurface, m.inverseSurface),
                )
                for (p in pairs) {
                    val ratio = contrast(p.fg, p.bg)
                    if (ratio < 4.5) add("$appearance ${g.name}: ${p.what} on ${p.on} is %.2f".format(ratio))
                }
                // Marks without text: a switch's track, a slider's, a field's outline.
                for (p in listOf(Pair("primary", "surface", m.primary, m.surface), Pair("outline", "surface", m.outline, m.surface))) {
                    val ratio = contrast(p.fg, p.bg)
                    if (ratio < 3.0) add("$appearance ${g.name}: ${p.what} on ${p.on} is %.2f".format(ratio))
                }
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test fun theFocusBorderReachesThreeOnTheWorkspaceInBothAppearances() {
        // The border is the only mark of the pane that takes the keys. paneFrame composites it over the backdrop and
        // draws it at the pane's edge, beside the gutter and over a strip of the backdrop, so it is held against the
        // backdrop and against the terminal's default background: the renderer's clear colour before a palette
        // arrives, black, `clear_rgb` in native/src/term/Renderer.zig (a palette the server sends replaces it).
        val terminalDefaultBackground = Color(0xFF000000)
        fun over(top: Color, under: Color) = Color(
            top.red * top.alpha + under.red * (1 - top.alpha),
            top.green * top.alpha + under.green * (1 - top.alpha),
            top.blue * top.alpha + under.blue * (1 - top.alpha),
        )
        val failures = buildList {
            for ((appearance, colors) in appearances) {
                val border = over(colors.paneFocus, colors.backdrop.surface)
                for ((on, surface) in listOf("backdrop surface" to colors.backdrop.surface, "terminal default background" to terminalDefaultBackground)) {
                    val ratio = contrast(border, surface)
                    if (ratio < 3.0) add("$appearance: paneFocus on $on is %.2f".format(ratio))
                }
            }
            // A fast pinch's preview (Overview) draws its outline over the panes' surfaces, not composited over the
            // backdrop. With no look applied (Server colors, #1174) it is the standard Dark outline in either appearance.
            for ((appearance, colors) in appearances) {
                val preview = contrast(over(colors.previewEdge, terminalDefaultBackground), terminalDefaultBackground)
                if (preview < 3.0) add("$appearance pinch preview outline on terminal default background is %.2f".format(preview))
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test fun theScrimDimsWithoutHiding() {
        for ((appearance, colors) in appearances) {
            assertTrue(appearance, colors.scrim.alpha in 0.15f..0.6f)
        }
    }

    /** Ordinary ListRow still uses a high-contrast edge, independent of Settings choices. */
    @Test fun listRowEdgesStillReachThree() {
        for ((appearance, colors) in appearances) for ((name, c) in listOf(
            "sheet" to colors.sheet, "sidebar" to colors.sidebar, "settings nav" to colors.settingsNav,
        )) {
            val onGlass = contrast(c.selectedEdge, c.glass)
            assertTrue("$appearance $name: selectedEdge on glass is %.2f".format(onGlass), onGlass >= 3.0)
            val onCell = contrast(c.selectedEdge, c.glassSelected)
            assertTrue("$appearance $name: selectedEdge on the selected cell is %.2f".format(onCell), onCell >= 3.0)
            val onPill = contrast(c.selectedEdge, c.selected)
            assertTrue("$appearance $name: selectedEdge on the selected row is %.2f".format(onPill), onPill >= 3.0)
            val onSurface = contrast(c.selectedEdge, c.surface)
            assertTrue("$appearance $name: selectedEdge on the surface is %.2f".format(onSurface), onSurface >= 3.0)
        }
        val sheet = VeloPalettes.dark.sheet
        assertEquals(Color(0xFF9EA2AA), sheet.selectedEdge)
        assertEquals(5.91, contrast(sheet.selectedEdge, sheet.glass), 0.01)
    }

    @Test fun theOverlayOutlineContrastsWithTheMaterialAndItsControls() {
        for ((name, palette) in production) {
            val c = palette.overlay
            val fills = listOf(c.surface, c.glass, c.glassSelected, c.selected) + anyColour.map(palette::overlayOver)
            val ratio = fills.minOf { contrast(c.selectedEdge, it) }
            assertTrue("$name overlay selectedEdge $ratio", ratio >= 3.0)
        }
        val c = VeloPalettes.dark.overlay
        assertEquals(Color(0xFF9EA2AA), c.selectedEdge)
        assertEquals(4.23, contrast(c.selectedEdge, c.glass), 0.01)
        assertEquals(3.27, contrast(c.selectedEdge, c.glassSelected), 0.01)
    }

    @Test fun aSlidersFocusRingReachesThreeOnTheSheet() {
        for ((name, palette) in production) with(palette.sheet) {
            val ratio = contrast(focus, surface)
            assertTrue("$name focus on the sheet $ratio", ratio >= 3.0)
            assertEquals(if (palette.dark) 7.26 else 5.57, ratio, 0.01)
        }
    }

    @Test fun settingsUseAReadableCheckAndChevronInsteadOfPermanentRings() {
        for ((name, colors) in production) {
            for (c in listOf(colors.sheet, colors.settingsNav, colors.overlay)) {
                assertTrue("$name checked label and check on chosen cell", contrast(c.onGlass, c.glassSelected) >= 4.5)
                assertTrue("$name unselected labels", contrast(c.textOnRaised, c.glass) >= 4.5)
                assertTrue("$name off knob", contrast(c.textOnRaised, c.glassSelected) >= 3.0)
                assertTrue("$name layout mark on selected cell", contrast(c.accent, c.glassSelected) >= 3.0)
            }
            val nav = colors.settingsNav
            assertTrue("$name active category and directional mark", contrast(nav.text, nav.selected) >= 4.5)
            assertTrue("$name other categories", contrast(nav.textOnRaised, nav.surface) >= 4.5)
            assertTrue("$name group titles", contrast(colors.textOnRaised, colors.sheet.surface) >= 4.5)
            assertTrue("$name captions and arrows", contrast(colors.sheet.secondary, colors.raised) >= 4.5)
            assertTrue("$name workspace card", contrast(colors.sidebar.textOnRaised, colors.sidebar.raised) >= 4.5)
        }
    }

    @Test fun keyboardFocusAndErrorRingsReachThreeOnBothSides() {
        for ((name, palette) in production) for (group in groups(palette).filter { it.textOnGlass }) {
            val c = group.c
            val fills = group.surfaces + listOf(c.glass, c.selected, c.glassSelected)
            for ((role, ink) in listOf("focus" to c.focus, "field focus" to c.fieldFocus, "error" to c.danger)) {
                val worst = fills.minOf { contrast(ink, it) }
                assertTrue("$name ${group.name} $role $worst", worst >= 3.0)
            }
        }
    }

    @Test fun textOnActionsAndErrorsUsesItsOwnSurface() {
        for ((name, palette) in production) for (group in groups(palette).filter { it.textOnGlass }) {
            val c = group.c
            val worst = (group.surfaces + c.glass + c.selected).minOf { contrast(c.actionText, it) }
            assertTrue("$name ${group.name} action text $worst", worst >= 4.5)
            assertTrue("$name ${group.name} error on glass", contrast(c.dangerText, c.glass) >= 4.5)
        }
        // Selected Settings and workspace rows can include an error caption. Destructive
        // menu items sit on the material itself (covered by textPairs).
        for ((name, palette) in production) {
            for (c in listOf(palette.sheet, palette.settingsNav, palette.sidebar, palette.chrome)) {
                assertTrue("$name error on selected row", contrast(c.dangerText, c.selected) >= 4.5)
            }
        }
    }

    // Token pairings for the proposed state chip label and slider rim. Existing views
    // still hard-code some colours and require their own rendering checks.
    @Test fun statesOnCardsUseTheCompositeFill() {
        for ((name, palette) in production) {
            val c = palette.sheet
            for (base in listOf(c.surface, c.raised)) {
                val note = c.warning.copy(alpha = 0.10f).compositeOver(base)
                assertTrue("$name warning message", contrast(c.text, note) >= 4.5)
                assertTrue("$name warning indicator", contrast(c.warning, note) >= 3.0)
                for (ink in listOf(c.ok, c.warning, c.danger, c.accent, c.secondary)) {
                    val chip = ink.copy(alpha = 0.12f).compositeOver(base)
                    assertTrue("$name chip mark $ink", contrast(ink, chip) >= 3.0)
                    assertTrue("$name chip label $ink", contrast(c.text, chip) >= 4.5)
                }
                assertTrue("$name slider outline", contrast(c.sliderKnobEdge, base) >= 3.0)
                for (step in 0..10) {
                    val highlighted = c.selected.copy(alpha = step / 10f).compositeOver(base)
                    assertTrue("$name highlighted row at $step/10", contrast(c.secondary, highlighted) >= 4.5)
                }
            }
            assertTrue("$name active vs inactive track", contrast(c.accent, c.glassSelected) >= 3.0)
            assertTrue("$name slider on inactive track", contrast(c.sliderKnobEdge, c.glassSelected) >= 3.0)
        }
    }

    @Test fun searchHighlightAndActiveTokensMeetContrastOverTerminalCellBackgrounds() {
        // Sheet's tested cell backgrounds per theme (#911): default pane bg, pure black/white, and a tinted cell.
        val cellBgs = mapOf(
            "dark" to listOf("default" to Color(0xFF0F1015), "black" to Color(0xFF000000), "tinted" to Color(0xFF1E2028)),
            "reference light" to listOf("default" to Color(0xFFFFFFFF), "chrome" to Color(0xFFF9F9F9), "tinted" to Color(0xFFECEDF1)),
        )
        val failures = buildList {
            for ((appearance, colors) in appearances) {
                val s = colors.search
                // Production shares the terminal search payload regardless of app appearance.
                val sample = if (colors === ReferencePalettes.light) "reference light" else "dark"
                for ((bgName, bg) in cellBgs.getValue(sample)) {
                    val hl = contrast(s.highlight, bg)
                    if (hl < 3.0) add("$appearance search.highlight on $bgName is %.2f".format(hl))
                    val act = contrast(s.active, bg)
                    if (act < 3.0) add("$appearance search.active on $bgName is %.2f".format(act))
                }
                val sep = contrast(s.active, s.highlight)
                if (sep < 3.0) add("$appearance search.active vs search.highlight is %.2f".format(sep))
                val onHl = contrast(s.onHighlight, s.highlight)
                if (onHl < 4.5) add("$appearance search.onHighlight on highlight is %.2f".format(onHl))
                val onAct = contrast(s.onActive, s.active)
                if (onAct < 4.5) add("$appearance search.onActive on active is %.2f".format(onAct))
            }
        }
        assertEquals(emptyList<String>(), failures)
    }
}
