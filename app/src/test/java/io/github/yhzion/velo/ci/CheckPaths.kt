package io.github.yhzion.velo.ci

import java.io.File

/**
 * What the JVM unit tests read outside app/, and the paths a workflow runs on (#588). [UnitTestReadsOnPathsTest]
 * puts the two together; [CheckPathsTest] tests the rules here.
 */
internal object CheckPaths {
    const val WORKFLOW = ".github/workflows/pr-check-android.yml"

    /** A file or folder at [path] from the repository root, or every file whose path starts with it when [prefix]. */
    data class Read(val path: String, val prefix: Boolean = false)

    /** What a test source names outside app/ ([reads]), and the strings by which it leaves app/ naming no file ([unnamed]). */
    data class Scan(val reads: Set<Read>, val unnamed: List<String>)

    // A string that goes up from app/, where Gradle runs the unit tests: "../native/src/jni.zig".
    private val upward = Regex("\"(\\.\\./[^\"\\n]*)\"")

    // Strings that leave app/ but name no file: the parent folder alone, the working directory.
    private val unnamedWays = Regex("\"(\\.\\.|user\\.dir)\"")

    /** The reads of a test source. A `$` ends a name built at run time: what comes before it is a prefix. */
    fun scan(text: String, notPaths: Set<String> = emptySet()): Scan {
        val reads = mutableSetOf<Read>()
        val unnamed = mutableListOf<String>()
        for (match in upward.findAll(text)) {
            val string = match.groupValues[1]
            if (string in notPaths) continue
            val path = string.removePrefix("../")
            val built = path.indexOf('$')
            when {
                // "../" is the root itself.
                path.isEmpty() -> unnamed += match.value
                built < 0 -> reads += Read(path)
                // "../$name" names not even a folder.
                '/' !in path.substring(0, built) -> unnamed += match.value
                else -> reads += Read(path.substring(0, built), prefix = true)
            }
        }
        for (match in unnamedWays.findAll(text)) if (match.groupValues[1] !in notPaths) unnamed += match.value
        return Scan(reads, unnamed)
    }

    // rootProject.file("LICENSE"), rootProject.layout.projectDirectory.file("VERSION") and .dir(...), with
    // spaces or line breaks anywhere between the parts: Kotlin reads `file( "NOTICE" )` and a call broken at its dots.
    private val rootFile = Regex(
        "rootProject\\s*\\.\\s*(?:file|layout\\s*\\.\\s*projectDirectory\\s*\\.\\s*(?:file|dir))\\s*\\(\\s*\"([^\"]+)\"\\s*\\)",
    )

    /**
     * The root files a module's build script names. The zig and tailscale tasks reach native/ another way, but the
     * check runs the tests without them (`-x zigCore -x tailscale`).
     */
    fun buildScriptReads(script: String): Set<Read> = rootFile.findAll(script).map { Read(it.groupValues[1]) }.toSet()

    /** The files [read] covers under [root], as paths from it, sorted: a file, the files under a folder or a prefix. */
    fun files(root: File, read: Read): List<String> {
        val start = if (read.prefix) File(root, read.path.substringBeforeLast('/', "")) else File(root, read.path)
        val found = when {
            start.isFile -> sequenceOf(start)
            start.isDirectory -> start.walkTopDown().filter { it.isFile }
            else -> emptySequence()
        }
        return found.map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { !read.prefix || it.startsWith(read.path) }.sorted().toList()
    }

    /**
     * Whether [path] is on [pattern] as GitHub reads the paths of a workflow: `*` matches within a folder, `**` across
     * folders, and `**` and a slash at the start of a folder also match no folder at all. GitHub's `?`, `+`, `[]` and `!` are
     * refused, not guessed: none is on the paths today.
     */
    fun globMatches(pattern: String, path: String): Boolean = glob(pattern).matches(path)

    private fun glob(pattern: String): Regex {
        require(pattern.none { it in "?+[]!" }) { "$pattern: this reader knows * and ** only" }
        val regex = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            when {
                pattern.startsWith("**/", i) && (i == 0 || pattern[i - 1] == '/') -> { regex.append("(?:.*/)?"); i += 3 }
                pattern.startsWith("**", i) -> { regex.append(".*"); i += 2 }
                pattern[i] == '*' -> { regex.append("[^/]*"); i += 1 }
                else -> { regex.append(Regex.escape(pattern[i].toString())); i += 1 }
            }
        }
        return Regex(regex.toString())
    }

    private val pathsKey = Regex("^(\\s*)paths(-ignore)?:\\s*(.*)$")
    private val eventKey = Regex("^ {2}([\\w-]+):\\s*$")
    private val listItem = Regex("^(\\s*)- (.+)$")

    /**
     * The paths of each event under `on:` of a workflow, read line by line: a list under `paths:`, one named with
     * `&name`, or `*name` for a list named before. paths-ignore is refused, and so is any pattern [globMatches]
     * does not read: a check stops at the first pattern that matches, so it would never reach a later `!`.
     */
    fun workflowPaths(yaml: String): Map<String, List<String>> {
        val lines = yaml.lines()
        val named = mutableMapOf<String, List<String>>()
        val byEvent = linkedMapOf<String, List<String>>()
        for ((i, line) in lines.withIndex()) {
            val key = pathsKey.matchEntire(line) ?: continue
            require(key.groupValues[2].isEmpty()) { "line ${i + 1}: this reader does not read paths-ignore" }
            val event = (i - 1 downTo 0).firstNotNullOfOrNull { eventKey.matchEntire(lines[it])?.groupValues?.get(1) }
            requireNotNull(event) { "line ${i + 1}: paths outside an event" }
            val value = key.groupValues[3].substringBefore(" #").trim()
            byEvent[event] = if (value.startsWith("*")) {
                requireNotNull(named[value.removePrefix("*")]) { "line ${i + 1}: no list named ${value.removePrefix("*")} before" }
            } else {
                require(value.isEmpty() || value.startsWith("&")) { "line ${i + 1}: this reader reads a list under paths:" }
                listUnder(lines, i, key.groupValues[1].length).also { if (value.isNotEmpty()) named[value.removePrefix("&")] = it }
            }
        }
        for (pattern in byEvent.values.flatten()) glob(pattern)
        return byEvent
    }

    /** The items of the list under the key on line [at], skipping blank lines and comments. */
    private fun listUnder(lines: List<String>, at: Int, indent: Int): List<String> {
        val items = mutableListOf<String>()
        for (line in lines.drop(at + 1)) {
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val item = listItem.matchEntire(line) ?: break
            if (item.groupValues[1].length <= indent) break
            items += item.groupValues[2].substringBefore(" #").trim().removeSurrounding("'").removeSurrounding("\"")
        }
        return items
    }

    /** The `.kt` and `.java` sources under app/src/test, but the ones named in [leaveOut] by their path from [root]. */
    fun testSources(root: File, leaveOut: Set<String>): List<File> =
        File(root, "app/src/test").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { it.relativeTo(root).invariantSeparatorsPath !in leaveOut }.sortedBy { it.path }.toList()

    /** The file names in [names] that more than one of [paths] has: a list by name would mean all of them. */
    fun sharedNames(paths: List<String>, names: Set<String>): Set<String> =
        paths.groupingBy { it.substringAfterLast('/') }.eachCount().filter { (name, count) -> name in names && count > 1 }.keys

    /** The system property by which app/build.gradle.kts hands its `readOutsideApp` list to the unit tests. */
    const val INPUTS_PROPERTY = "velo.readOutsideApp"

    /**
     * The files and folders outside app/ that the build script declares as inputs of the unit tests: the entries of
     * [INPUTS_PROPERTY], a folder written as the workflow does, with a slash and two stars at its end. The build script takes any other entry as
     * one file, so a star anywhere else is refused. No property means the tests were not started by Gradle, and nothing was compared.
     */
    fun declaredInputs(property: String?): List<String> {
        require(!property.isNullOrBlank()) { "system property $INPUTS_PROPERTY is not set: run the unit tests through Gradle (:app:testDebugUnitTest)" }
        return property.split(',').map { entry ->
            require('*' !in entry.removeSuffix("/**")) { "$entry: a star is read only as the two at the end of a folder (dir/**) in readOutsideApp" }
            entry
        }
    }
}
