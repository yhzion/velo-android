package io.github.yhzion.velo.ci

import io.github.yhzion.velo.ci.CheckPaths.Read
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every file outside app/ that the JVM unit tests read is on the paths of the Android pull request check (#588).
 * That check runs the tests only when a file on its paths changes, so a pull request that changes only a file
 * a test reads, and is not on them, passes its checks and first fails at the release's unit tests.
 *
 * What the tests read is found in their sources, not listed by hand: every string that goes up from app/
 * (`"../native/src/jni.zig"`; a name built at run time, `"../native/src/input/$file"`, stands for every file
 * under its start), and what app/build.gradle.kts names at the root. A test that leaves app/ without naming
 * the file (`File("..")`, the working directory) must say what it reads in [READS_BY_HAND], or it fails here.
 *
 * What it cannot see:
 * - a new read in a test of [READS_BY_HAND], or in one whose `".."` is excused in [NOT_PATHS];
 * - a way out of app/ that uses none of `"../"`, `".."` and `"user.dir"` (`absoluteFile.parentFile`, `getenv`,
 *   a path joined with `File.separator`);
 * - in the build script, anything but `rootProject.file` and `rootProject.layout.projectDirectory.file` or `.dir`;
 * - sources other than the `.kt` and `.java` files under app/src/test.
 */
class UnitTestReadsOnPathsTest {
    private val root: File = listOf(File(".."), File(".")).map { it.canonicalFile }
        .first { File(it, CheckPaths.WORKFLOW).isFile }

    /** The files whose sources this check does not scan: they hold made-up paths to test the rules on. */
    private val self = setOf("CheckPaths.kt", "CheckPathsTest.kt", "UnitTestReadsOnPathsTest.kt")

    /** This test itself reads the workflow from the root. */
    private val selfReads = setOf(Read(CheckPaths.WORKFLOW))

    /** Tests that leave app/ without naming the file, with the files they read that way. */
    private val READS_BY_HAND = mapOf(
        // root = File(".."): each listed notice's source, and every file under licenses/.
        "OpenSourceLicensesTest.kt" to setOf(Read("LICENSE"), Read("NOTICE"), Read("licenses")),
        // Walks up from the working directory to the first folder that holds the script.
        "ChangeNotesTest.kt" to setOf(Read(".github/scripts/changelog.sh")),
    )

    /** Strings that start like a way out of app/ but are inputs of the code under test, never read as files. */
    private val NOT_PATHS = mapOf(
        // File names an attachment must not take: ".." and a name that climbs out of the folder.
        "ComposerTest.kt" to setOf("..", "../log"),
        // A file name the clipboard must replace with its own.
        "ClipboardFileTest.kt" to setOf("../x"),
        // A name a downloaded file must not keep.
        "RemoteFilesTest.kt" to setOf(".."),
        // A release whose sha256 is not a hash: the installer must refuse it.
        "UpdateInstallerTest.kt" to setOf("../other"),
    )

    private val sources: List<File> by lazy {
        File(root, "app/src/test").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { it.name !in self }.sortedBy { it.path }.toList()
    }

    private val scans: Map<String, CheckPaths.Scan> by lazy {
        sources.associate { it.relativeTo(root).invariantSeparatorsPath to CheckPaths.scan(it.readText(), NOT_PATHS[it.name].orEmpty()) }
    }

    /** Each file outside app/ that a unit test reads, with who reads it. */
    private fun readers(): Map<String, Set<String>> {
        val byRead = mutableMapOf<Read, MutableSet<String>>()
        for ((source, scan) in scans) for (read in scan.reads) byRead.getOrPut(read) { mutableSetOf() } += source.substringAfterLast('/')
        for ((name, reads) in READS_BY_HAND) for (read in reads) byRead.getOrPut(read) { mutableSetOf() } += name
        for (read in CheckPaths.buildScriptReads(File(root, "app/build.gradle.kts").readText())) {
            byRead.getOrPut(read) { mutableSetOf() } += "app/build.gradle.kts"
        }
        for (read in selfReads) byRead.getOrPut(read) { mutableSetOf() } += "UnitTestReadsOnPathsTest.kt"
        val files = sortedMapOf<String, MutableSet<String>>()
        for ((read, by) in byRead) {
            val covered = CheckPaths.files(root, read)
            assertTrue(
                "${read.path}, read by ${by.sorted()}, names no file in the repository: a path gone stale, or a " +
                    "string that is no path (list it in NOT_PATHS)",
                covered.isNotEmpty(),
            )
            for (file in covered) files.getOrPut(file) { sortedSetOf() } += by
        }
        return files.filterKeys { !it.startsWith("app/") }
    }

    private fun paths(): Map<String, List<String>> = CheckPaths.workflowPaths(File(root, CheckPaths.WORKFLOW).readText())

    @Test fun pushAndPullRequestRunOnTheSamePaths() {
        val paths = paths()
        assertEquals(setOf("push", "pull_request"), paths.keys)
        assertEquals(paths.getValue("push"), paths.getValue("pull_request"))
    }

    @Test fun everyFileTheUnitTestsReadOutsideAppIsOnThePaths() {
        val patterns = paths().getValue("pull_request")
        val missing = readers().filterKeys { file -> patterns.none { CheckPaths.globMatches(it, file) } }
        assertEquals(
            "The JVM unit tests read these files, but they are not on the paths of ${CheckPaths.WORKFLOW}, so a pull " +
                "request that changes only one of them skips the tests. Add each to the paths (a file, or its folder " +
                "when a test builds the name):\n" + missing.entries.joinToString("\n") { (file, by) -> "  $file  (read by ${by.joinToString()})" },
            emptyMap<String, Set<String>>(), missing,
        )
    }

    @Test fun noTestLeavesAppWithoutNamingTheFile() {
        val unnamed = scans.filter { (source, scan) -> scan.unnamed.isNotEmpty() && source.substringAfterLast('/') !in READS_BY_HAND }
            .mapValues { it.value.unnamed }
        assertEquals(
            "These tests leave app/ without a path this check can read. Name the file as \"../<path from the root>\", " +
                "or list what the test reads in READS_BY_HAND of UnitTestReadsOnPathsTest",
            emptyMap<String, List<String>>(), unnamed,
        )
    }

    @Test fun theHandListsStillDescribeTheirTests() {
        // A list entry whose test changed would hide a read or excuse a string no test has any more.
        val byName = sources.associateBy { it.name }
        for (name in READS_BY_HAND.keys + NOT_PATHS.keys) assertTrue("$name is gone; drop it from the lists", name in byName)
        for (name in READS_BY_HAND.keys) {
            assertTrue("$name no longer leaves app/ that way; drop it from READS_BY_HAND", CheckPaths.scan(byName.getValue(name).readText()).unnamed.isNotEmpty())
        }
        for ((name, strings) in NOT_PATHS) {
            val text = byName.getValue(name).readText()
            for (string in strings) assertTrue("$name no longer has \"$string\"; drop it from NOT_PATHS", text.contains("\"$string\""))
        }
    }
}
