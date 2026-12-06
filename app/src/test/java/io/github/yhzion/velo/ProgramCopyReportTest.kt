package io.github.yhzion.velo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The core hands a program's copy to the app as a pane report of its own (#650): `{"copy":…}`. */
class ProgramCopyReportTest {
    @Test fun aCopyReportGivesItsTextAsTheCoreWroteIt() {
        assertEquals("日本 \"ok\"\n", programCopy("{\"copy\":\"日本 \\\"ok\\\"\\n\"}"))
    }

    @Test fun anActivityReportIsNoCopy() {
        assertNull(programCopy("{\"target\":{\"session\":\"s\",\"window\":\"w\",\"block\":\"b\"},\"id\":\"copy\",\"state\":\"done\"}"))
        assertNull(programCopy("{\"copy\":{\"text\":\"x\"}}"))
    }
}
