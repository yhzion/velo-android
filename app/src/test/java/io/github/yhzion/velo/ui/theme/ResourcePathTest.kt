package io.github.yhzion.velo.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Java resource read through a class must be named by its absolute path. R8 moves and renames classes in a release
 * build and leaves the resource files where they are, so a path relative to a class finds nothing there: the unit
 * tests and debug builds, which R8 does not touch, never see it (v2.18.0-edge.2 crashed on its first key cap).
 */
class ResourcePathTest {
    @Test
    fun theGrainTileIsNamedByItsAbsolutePath() {
        assertTrue(KeyCapGrain.TilePath.startsWith("/"))
        assertNotNull(KeyCapGrain::class.java.getResourceAsStream(KeyCapGrain.TilePath))
        // The same file seen from the class loader's root, as a release build sees it whatever the class is called.
        assertNotNull(ClassLoader.getSystemClassLoader().getResourceAsStream(KeyCapGrain.TilePath.removePrefix("/")))
    }

    @Test
    fun noSourceReadsAResourceRelativeToItsClass() {
        val call = Regex("""getResource(AsStream)?\(\s*"([^"]*)"""")
        val relative = File("src/main/java").walk()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .flatMap { file -> call.findAll(file.readText()).map { file.name to it.groupValues[2] } }
            .filterNot { (_, path) -> path.startsWith("/") }
            .toList()
        assertEquals(emptyList<Pair<String, String>>(), relative)
    }
}
