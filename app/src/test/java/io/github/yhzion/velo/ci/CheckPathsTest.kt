package io.github.yhzion.velo.ci

import io.github.yhzion.velo.ci.CheckPaths.Read
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The rules [UnitTestReadsOnPathsTest] applies, on made-up sources, workflows and trees (#588). */
class CheckPathsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aStarStaysInOneFolderAndTwoStarsCrossFolders() {
        assertTrue(CheckPaths.globMatches("app/**", "app/src/test/A.kt"))
        assertFalse(CheckPaths.globMatches("app/**", "apps/A.kt"))
        assertTrue(CheckPaths.globMatches("native/src/input/*.zig", "native/src/input/KeyFeel.zig"))
        assertFalse(CheckPaths.globMatches("native/src/input/*.zig", "native/src/input/sub/KeyFeel.zig"))
        assertTrue(CheckPaths.globMatches("native/src/input/**", "native/src/input/sub/KeyFeel.zig"))
        assertTrue(CheckPaths.globMatches("*.gradle.kts", "build.gradle.kts"))
        assertFalse(CheckPaths.globMatches("*.gradle.kts", "app/build.gradle.kts"))
    }

    @Test fun twoStarsAndASlashAlsoMatchAtTheTop() {
        assertTrue(CheckPaths.globMatches("**/jni.zig", "jni.zig"))
        assertTrue(CheckPaths.globMatches("**/jni.zig", "native/src/jni.zig"))
        assertFalse(CheckPaths.globMatches("**/jni.zig", "native/src/jni_rail.zig"))
    }

    @Test fun twoStarsAndASlashAreSpecialOnlyAtTheStartOfAFolder() {
        assertFalse(CheckPaths.globMatches("native/src**/jni.zig", "native/srcjni.zig"))
        assertTrue(CheckPaths.globMatches("native/src**/jni.zig", "native/src/jni.zig"))
        assertTrue(CheckPaths.globMatches("native/**/jni.zig", "native/jni.zig"))
    }

    @Test fun anythingElseIsTakenLetterForLetter() {
        assertTrue(CheckPaths.globMatches("NOTICE", "NOTICE"))
        assertFalse(CheckPaths.globMatches("NOTICE", "NOTICE.md"))
        assertFalse(CheckPaths.globMatches("native/build.zig", "native/buildXzig"))
        assertTrue(CheckPaths.globMatches(".github/scripts/changelog.sh", ".github/scripts/changelog.sh"))
    }

    @Test fun aPatternThisReaderDoesNotKnowIsAnErrorNotAMiss() {
        // GitHub's ?, +, [] and ! mean more than this reader handles; none is on the paths today.
        for (pattern in listOf("!app/**", "app/?.kt", "app/a+.kt", "app/[ab].kt")) {
            assertThrows(pattern, IllegalArgumentException::class.java) { CheckPaths.globMatches(pattern, "app/a.kt") }
        }
    }

    @Test fun anAnchoredListIsReadForBothEvents() {
        val yaml = """
            on:
              push:
                branches: [main]
                paths: &paths
                  - 'app/**'
                  # Why the next one is here.
                  - "native/build.zig"

                  - NOTICE
              pull_request:
                branches: [main]
                paths: *paths

            jobs:
              unit-test:
        """.trimIndent()
        val expected = listOf("app/**", "native/build.zig", "NOTICE")
        assertEquals(mapOf("push" to expected, "pull_request" to expected), CheckPaths.workflowPaths(yaml))
    }

    @Test fun twoPlainListsAreReadApart() {
        val yaml = "on:\n  push:\n    paths:\n      - 'a/**'\n  pull_request:\n    paths:\n      - 'b/**'\n"
        assertEquals(mapOf("push" to listOf("a/**"), "pull_request" to listOf("b/**")), CheckPaths.workflowPaths(yaml))
    }

    @Test fun aPatternTheReaderDoesNotKnowIsAnErrorAnywhereInTheList() {
        // A file matched by an earlier pattern must not let a later ! pattern through unread.
        val yaml = "on:\n  pull_request:\n    paths:\n      - 'licenses/**'\n      - '!licenses/**'\n"
        assertThrows(IllegalArgumentException::class.java) { CheckPaths.workflowPaths(yaml) }
    }

    @Test fun anIgnoreListOrAnUnknownAliasIsAnError() {
        assertThrows(IllegalArgumentException::class.java) {
            CheckPaths.workflowPaths("on:\n  push:\n    paths-ignore:\n      - 'a/**'\n")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CheckPaths.workflowPaths("on:\n  pull_request:\n    paths: *other\n")
        }
    }

    @Test fun aPathFromAppUpIsARead() {
        val scan = CheckPaths.scan("""val a = source("../native/src/jni.zig", "native/src/jni.zig")""")
        assertEquals(setOf(Read("native/src/jni.zig")), scan.reads)
        assertEquals(emptyList<String>(), scan.unnamed)
    }

    @Test fun aBuiltNameIsAReadOfEveryFileUnderItsStart() {
        val scan = CheckPaths.scan("""listOf("../native/src/input/${'$'}file", "native/src/input/${'$'}file")""")
        assertEquals(setOf(Read("native/src/input/", prefix = true)), scan.reads)
    }

    @Test fun aWayOutThatNamesNoFolderIsUnnamed() {
        assertEquals(listOf("\"..\""), CheckPaths.scan("""private val root = File("..")""").unnamed)
        assertEquals(listOf("\"user.dir\""), CheckPaths.scan("""System.getProperty("user.dir")""").unnamed)
        assertEquals(listOf("\"../${'$'}name\""), CheckPaths.scan("""File("../${'$'}name")""").unnamed)
        assertEquals(emptySet<Read>(), CheckPaths.scan("""File("../${'$'}name")""").reads)
        assertEquals(listOf("\"../\""), CheckPaths.scan("""File("../")""").unnamed)
        assertEquals(emptySet<Read>(), CheckPaths.scan("""File("../")""").reads)
    }

    @Test fun aStringNamedAsNoPathIsLeftAlone() {
        val text = """for (name in listOf(null, "..", "../log")) clipboardFileName("../x")"""
        val scan = CheckPaths.scan(text, notPaths = setOf("..", "../log", "../x"))
        assertEquals(emptySet<Read>(), scan.reads)
        assertEquals(emptyList<String>(), scan.unnamed)
        assertEquals(setOf(Read("log"), Read("x")), CheckPaths.scan(text).reads)
    }

    @Test fun theBuildScriptReadsWhatItNamesAtTheRoot() {
        val script = """
            val v = providers.fileContents(rootProject.layout.projectDirectory.file("VERSION"))
            from(rootProject.file("LICENSE"), rootProject.file("NOTICE"))
            from(rootProject.file("licenses")) { into("third-party") }
            storeFile = rootProject.file(requireNotNull(storePath))
        """.trimIndent()
        assertEquals(setOf(Read("VERSION"), Read("LICENSE"), Read("NOTICE"), Read("licenses")), CheckPaths.buildScriptReads(script))
    }

    @Test fun aCallWithSpacesOrLineBreaksInsideIsStillARead() {
        val script = """
            from(rootProject.file( "NOTICE" ))
            from(rootProject.file(
                "LICENSE"
            ))
            val v = rootProject.layout.projectDirectory.file( "VERSION" )
            val d = rootProject.layout.projectDirectory.dir(	"licenses"	)
        """.trimIndent()
        assertEquals(setOf(Read("NOTICE"), Read("LICENSE"), Read("VERSION"), Read("licenses")), CheckPaths.buildScriptReads(script))
    }

    @Test fun aCallBrokenAtItsDotsIsStillARead() {
        val script = "val v = rootProject\n    .layout.projectDirectory\n    .file(\"VERSION\")\nval n = rootProject.file(\"NOTICE\")"
        assertEquals(setOf(Read("VERSION"), Read("NOTICE")), CheckPaths.buildScriptReads(script))
    }

    @Test fun aSourceIsLeftOutByItsPathNotItsName() {
        val root = tmp.root
        for (path in listOf("app/src/test/a/CheckPathsTest.kt", "app/src/test/b/CheckPathsTest.kt", "app/src/test/b/Other.java", "app/src/test/c/Notes.md")) {
            root.resolve(path).apply { parentFile!!.mkdirs(); writeText(path) }
        }
        val kept = CheckPaths.testSources(root, leaveOut = setOf("app/src/test/a/CheckPathsTest.kt")).map { it.relativeTo(root).invariantSeparatorsPath }
        assertEquals(listOf("app/src/test/b/CheckPathsTest.kt", "app/src/test/b/Other.java"), kept)
    }

    @Test fun aNameTwoSourcesShareIsFoundSoAListByNameCannotMeanTheWrongOne() {
        val paths = listOf("app/src/test/a/FooTest.kt", "app/src/test/b/FooTest.kt", "app/src/test/a/BarTest.kt")
        assertEquals(setOf("FooTest.kt"), CheckPaths.sharedNames(paths, setOf("FooTest.kt", "BarTest.kt", "GoneTest.kt")))
        assertEquals(emptySet<String>(), CheckPaths.sharedNames(paths, setOf("BarTest.kt")))
    }

    @Test fun theDeclaredInputsAreTheCommaSeparatedEntriesOfTheProperty() {
        assertEquals(listOf("NOTICE", "licenses/**", ".github/scripts/changelog.sh"), CheckPaths.declaredInputs("NOTICE,licenses/**,.github/scripts/changelog.sh"))
    }

    @Test fun noPropertyIsAnErrorThatSaysWhatIsMissing() {
        // Run from an IDE, the tests get no list from Gradle: they must fail, not pass unchecked.
        for (value in listOf(null, "", "  ")) {
            val error = assertThrows(IllegalArgumentException::class.java) { CheckPaths.declaredInputs(value) }
            assertTrue(error.message, "velo.readOutsideApp" in error.message.orEmpty())
        }
    }

    @Test fun aStarOtherThanAFinalFolderGlobIsRefusedAsAnInput() {
        // The build script turns "dir/**" into a folder and takes every other entry as one file: "docs/*.md" would name none.
        for (entry in listOf("docs/*.md", "**/jni.zig", "native/*/jni.zig", "licenses/**/x")) {
            assertThrows(entry, IllegalArgumentException::class.java) { CheckPaths.declaredInputs("NOTICE,$entry") }
        }
    }

    @Test fun aReadBecomesTheFilesItCovers() {
        val root = tmp.root
        for (path in listOf("NOTICE", "licenses/a.txt", "licenses/native/b.txt", "native/src/input/A.zig", "native/src/input/B.zig", "native/src/jni.zig")) {
            root.resolve(path).apply { parentFile!!.mkdirs(); writeText(path) }
        }
        assertEquals(listOf("NOTICE"), CheckPaths.files(root, Read("NOTICE")))
        assertEquals(listOf("licenses/a.txt", "licenses/native/b.txt"), CheckPaths.files(root, Read("licenses")))
        assertEquals(listOf("native/src/input/A.zig", "native/src/input/B.zig"), CheckPaths.files(root, Read("native/src/input/", prefix = true)))
        assertEquals(listOf("native/src/input/B.zig"), CheckPaths.files(root, Read("native/src/input/B", prefix = true)))
        assertEquals(emptyList<String>(), CheckPaths.files(root, Read("native/gone.zig")))
    }
}
