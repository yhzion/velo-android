package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.BlockInfo
import io.github.yhzion.velo.core.LayoutNode
import io.github.yhzion.velo.core.UiState
import io.github.yhzion.velo.core.WindowInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A pane whose terminal has a resume record says on its row that its program resumes after a restart, with the program's
 * name, and a pane without one says nothing of it (#800). The row is [WindowInfo.paneRow], which the places that list a
 * pane alone read: the hardware keys' pane switcher and the full-screen picker's cells ([zoomPaneResumeLine]).
 */
class ResumeLineTest {
    /** A pane whose program reported a record, a plain shell, and a pane the core knows nothing of yet. */
    private val panes = mapOf(
        "resumes" to BlockInfo(title = "Deploy check", icon = "claude", program = "/usr/bin/claude", resume = "claude"),
        "shell" to BlockInfo(title = "~/src/velo", program = "/bin/zsh", resume = ""),
        "unknown" to BlockInfo(),
    )
    private val window = WindowInfo("window:w", layout = panes.keys.toList().fold<String, LayoutNode?>(null) { left, b ->
        val leaf = LayoutNode(block = b)
        if (left == null) leaf else LayoutNode(dir = "row", first = left, second = leaf)
    })
    private val state = UiState(status = "connected", session = "s", window = window.id, windows = listOf(window), blocks = panes)

    @Test fun aPaneRowWithAResumeRecordSaysItsProgramResumesAfterARestart() {
        val row = window.paneRow(state, "s", "resumes")
        assertEquals("claude", row.resume)
        assertEquals("claude resumes after a restart", resumeLine(row.resume))
        assertEquals("claude resumes after a restart", zoomPaneResumeLine(state, window, "resumes"))
    }

    @Test fun aPaneRowWithoutAResumeRecordSaysNothingOfIt() {
        for (block in listOf("shell", "unknown")) {
            assertEquals(block, "", window.paneRow(state, "s", block).resume)
            assertNull(resumeLine(window.paneRow(state, "s", block).resume))
            assertNull(zoomPaneResumeLine(state, window, block))
        }
        // The record names the program by one rule: the line is the record's words or none, never a placeholder.
        assertNull(resumeLine("  "))
    }

    @Test fun aTabRowSaysNothingOfWhatItsLeadPaneResumes() {
        // The mark is on a pane's row, in the lists of panes (#800): a tab's row in the sidebar is left as it was.
        assertEquals("", window.row(state, "s", shown = true).resume)
    }

    @Test fun theLineSaysARecordOnOneLine() {
        // A title's rule: a line break or a control in what the server sent is a space there.
        assertEquals("claude resumes after a restart", resumeLine("claude\r\n\u0007"))
    }

    @Test fun aPickersCellSaysTheLineUnderItsNumberAndToAScreenReader() {
        // The tab is zoomed on the shell: every pane is a cell of the picker, in layout order.
        val zoomed = window.copy(zoomed = "shell")
        val cells = panes.keys.mapIndexed { i, block -> ZoomCell(block, PaneRect(block, i / 3f, 0f, (i + 1) / 3f, 1f), null) }
        val map = ZoomMap(window.id, zoomed = "shell", cells = cells)
        assertEquals(listOf("resumes", "shell", "unknown"), map.cells.map { it.block })
        val record = 0
        val recordLine = zoomPaneResumeLine(state, zoomed, "resumes")
        assertEquals("Pane 1 · claude resumes after a restart", zoomCellLine(record, recordLine))
        assertEquals("Pane 1 of 3, Deploy check, claude resumes after a restart",
            zoomCellDescription(map, record, cells[record], "Deploy check", recordLine))
        // A pane without a record is as it was, and a report not yet seen is still said after the line.
        val plainLine = zoomPaneResumeLine(state, zoomed, "shell")
        assertEquals("Pane 2", zoomCellLine(1, plainLine))
        assertEquals("Pane 2 of 3, ~/src/velo", zoomCellDescription(map, 1, cells[1], "~/src/velo", plainLine))
        val waiting = cells[2].copy(alert = TabIndicator.Waiting)
        assertEquals("Pane 3 of 3, Terminal, Waiting for input", zoomCellDescription(map, 2, waiting, "Terminal", null))
    }
}
