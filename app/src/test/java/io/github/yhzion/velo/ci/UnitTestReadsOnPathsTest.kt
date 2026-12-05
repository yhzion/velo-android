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

    /**
     * The sources this check does not scan, by their path from the root: they hold made-up paths to test the rules on.
     * A test of the same name in another package is still scanned.
     */
    private val self = listOf("CheckPaths.kt", "CheckPathsTest.kt", "UnitTestReadsOnPathsTest.kt")
        .map { "app/src/test/java/io/github/yhzion/velo/ci/$it" }.toSet()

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

    private val sources: List<File> by lazy { CheckPaths.testSources(root, self) }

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
                "when a test builds the name) and to readOutsideApp in app/build.gradle.kts:\n" + missing.entries.joinToString("\n") { (file, by) -> "  $file  (read by ${by.joinToString()})" },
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
        // The lists name a test by its file name, so a second test of that name would be read as the first.
        val shared = CheckPaths.sharedNames(sources.map { it.relativeTo(root).invariantSeparatorsPath }, READS_BY_HAND.keys + NOT_PATHS.keys)
        assertEquals("These names are shared by tests in two packages; key the lists by path from the root", emptySet<String>(), shared)
        for (name in READS_BY_HAND.keys) {
            assertTrue("$name no longer leaves app/ that way; drop it from READS_BY_HAND", CheckPaths.scan(byName.getValue(name).readText()).unnamed.isNotEmpty())
        }
        for ((name, strings) in NOT_PATHS) {
            val text = byName.getValue(name).readText()
            for (string in strings) assertTrue("$name no longer has \"$string\"; drop it from NOT_PATHS", text.contains("\"$string\""))
        }
    }

    /** Paths no unit test reads outside Gradle's own work: app/ is the build, and so are the Gradle files, so readOutsideApp leaves them out. */
    private val gradleTracked = setOf("app/**", "build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradle/**")

    @Test fun theBuildScriptDeclaresTheFilesOnThePathsOutsideAppAsInputsOfTheUnitTests() {
        // Without them a local run after a change to only one of these files is UP-TO-DATE and skips the tests (#590).
        val declared = CheckPaths.declaredInputs(System.getProperty(CheckPaths.INPUTS_PROPERTY)).toSet()
        val expected = paths().getValue("pull_request").filter { it !in gradleTracked }.toSet()
        assertEquals(
            "readOutsideApp in app/build.gradle.kts and the paths of ${CheckPaths.WORKFLOW} outside app/ must be the same list. " +
                "In the script only: ${declared - expected}. On the paths only: ${expected - declared}",
            expected, declared,
        )
    }
}
