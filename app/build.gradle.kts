import java.io.File
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val baseVersionName = providers.fileContents(rootProject.layout.projectDirectory.file("VERSION"))
    .asText.get().removeSuffix("\n").removeSuffix("\r")
val localVersionCode = run {
    val format = Regex("""(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})""")
    val (major, minor, patch) = format.matchEntire(baseVersionName)?.destructured
        ?: error("VERSION must be MAJOR.MINOR.PATCH without leading zeros; minor and patch must be 0..999")
    val code = major.toLong() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt()
    require(code in 1L..2_100_000_000L) { "VERSION must map to a versionCode in 1..2100000000" }
    code.toInt()
}
val releaseVersionName = providers.environmentVariable("RELEASE_VERSION_NAME").orNull
val releaseVersionCode = providers.environmentVariable("RELEASE_VERSION_CODE").orNull
require((releaseVersionName == null) == (releaseVersionCode == null)) {
    "Set RELEASE_VERSION_NAME and RELEASE_VERSION_CODE together"
}
val appVersionName = releaseVersionName?.also { name ->
    require(localVersionCode > 2_005_003) { "New release tags must be above 2.5.3" }
    require(name == baseVersionName || Regex("""${Regex.escape(baseVersionName)}-(preview|edge)\.[1-9][0-9]{0,8}""").matches(name)) {
        "RELEASE_VERSION_NAME must match VERSION, optionally followed by -preview.N or -edge.N"
    }
} ?: baseVersionName
val appVersionCode = releaseVersionCode?.let { raw ->
    val code = raw.toIntOrNull()
    require(code != null && code in 3_000_001..2_100_000_000 && raw == code.toString()) {
        "RELEASE_VERSION_CODE must be a canonical decimal in 3000001..2100000000"
    }
    code
} ?: localVersionCode

val noticeAssets = layout.buildDirectory.dir("generated/notice-assets")
val copyNotices by tasks.registering(Sync::class) {
    into(noticeAssets.map { it.dir("notices") })
    from(rootProject.file("LICENSE"), rootProject.file("NOTICE"))
    from(rootProject.file("licenses")) { into("third-party") }
}
tasks.named("preBuild") { dependsOn(copyNotices) }

// Build-time only. Python 3.11's tomllib needs no packages or network access.
abstract class GenerateThemeTokens : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val configDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val operations: ExecOperations

    @TaskAction
    fun generate() {
        operations.exec {
            workingDir(configDir.get().asFile)
            commandLine("python3", "-B", "generate.py", outputDir.get().asFile)
        }
    }
}

androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercaseChar() }
    val generate = tasks.register<GenerateThemeTokens>("generate${name}ThemeTokens") {
        configDir.set(layout.projectDirectory.dir("theme"))
    }
    requireNotNull(variant.sources.kotlin).addGeneratedSourceDirectory(generate, GenerateThemeTokens::outputDir)
}

val testThemeConfig = tasks.register<Exec>("testThemeConfig") {
    workingDir("theme")
    commandLine("python3", "-B", "test_generate.py")
}

android {
    namespace = "io.github.yhzion.velo"
    // Compose 1.13 (BOM 2026.12.00) needs android-37.1 to compile against; targetSdk stays 37.
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "io.github.yhzion.velo"
        minSdk = 30
        targetSdk = 37
        testInstrumentationRunner = "io.github.yhzion.velo.ui.TerminalEditorInstrumentation"
        versionCode = appVersionCode
        versionName = appVersionName
        ndk { abiFilters += "arm64-v8a" }
    }
    val storePath = providers.environmentVariable("RELEASE_STORE_FILE").orNull
    val storePass = providers.environmentVariable("RELEASE_STORE_PASSWORD").orNull
    val alias = providers.environmentVariable("RELEASE_KEY_ALIAS").orNull
    val keyPass = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull
    val credentials = listOf(storePath, storePass, alias, keyPass)
    val releaseSigning = if (credentials.all { it == null }) null else {
        require(credentials.none { it.isNullOrBlank() }) {
            "Release signing requires RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS and RELEASE_KEY_PASSWORD together"
        }
        signingConfigs.create("release") {
            storeFile = rootProject.file(requireNotNull(storePath))
            storePassword = storePass
            keyAlias = alias
            keyPassword = keyPass
        }
    }
    buildTypes {
        // x86_64 lets debug builds run on an x86_64 emulator.
        debug { ndk { abiFilters += "x86_64" } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = releaseSigning
        }
    }
    buildFeatures { compose = true }
    // Robolectric reads the merged resources; the fidelity capture tests (docs/fidelity.md) need them.
    testOptions { unitTests { isIncludeAndroidResources = true } }
    // Velo is installed from its APK, so it is the download that is kept small: the installer extracts the native
    // libraries and the dex instead of Android mapping them from the APK.
    packaging {
        jniLibs { useLegacyPackaging = true }
        dex { useLegacyPackaging = true }
    }
    sourceSets["main"].assets.directories.add(noticeAssets.get().asFile.path)
    sourceSets["main"].jniLibs.directories.add(layout.buildDirectory.dir("zig/jniLibs").get().asFile.path)
    sourceSets["main"].jniLibs.directories.add(layout.buildDirectory.dir("tailscale/jniLibs").get().asFile.path)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Applies the Baseline Profiles (app/src/main/baseline-prof.txt and the libraries' own) to an
    // APK installed outside Play, which is how Velo is installed. Other libraries bring it in only
    // by the way.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    // Fidelity measurement (docs/fidelity.md): test classpath only, never in a release build.
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
}

// The Android framework jar Robolectric runs the tests on, for the SDK every test names with
// @Config(sdk = [34]). Robolectric would download it itself inside the test JVM, outside Gradle,
// so a 429 there would end as a failing test that gradle-retry.sh does not retry (#214). Gradle
// resolves it instead, and Robolectric reads it offline from robolectricSdkDir. The "-i7" is the
// instrumentation version of Robolectric 4.18.1: a Robolectric upgrade or another sdk in @Config
// fails the tests with "Unable to locate dependency" until this line names the jar it asks for.
val robolectricSdk = configurations.create("robolectricSdk") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    robolectricSdk("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
}
// Robolectric's offline resolver looks for <artifact>-<version>.jar in one directory.
val robolectricSdkPath = layout.buildDirectory.dir("robolectric")
val robolectricSdkDir = tasks.register<Sync>("robolectricSdkDir") {
    from(robolectricSdk)
    into(robolectricSdkPath)
}

// The fidelity capture (FidelityCaptureTest) draws every app scene at each redesign board's size,
// which takes minutes, so it runs only when asked: -Pvelo.fidelity.out=<dir> (tools/fidelity/fidelity.py).
val fidelityOut = providers.gradleProperty("velo.fidelity.out").orNull
// What the tests read outside app/ (ChangeNotesTest reads changelog.sh), and the workflow that runs them: the paths of
// pr-check-android.yml beyond app/ and the Gradle files, as written there (a folder as `dir/**`, every other entry one
// file). The tests get the list as a system property, and UnitTestReadsOnPathsTest fails when it differs from the paths (#590).
val readOutsideApp = listOf(
    ".github/scripts/changelog.sh", ".github/scripts/gradle-retry.sh", ".github/scripts/stall-retry.sh", ".github/workflows/pr-check-android.yml",
    "native/build.zig", "native/src/jni.zig", "native/src/jni_rail.zig", "native/src/input/**",
    "native/src/net/QrCode.zig",
    "native/src/rex/FloatMove.zig", "native/src/rex/FloatResize.zig", "native/src/rex/HostLinks.zig", "native/src/rex/test_model.zig", "native/src/rex/PaneOpen.zig", "native/src/rex/Shortcut.zig", "native/src/rex/ServerVersion.zig", "native/src/rex/SshQuestionPoll.zig",
    "native/src/audio/KeyGate.zig", "native/src/audio/KeyMixer.zig", "native/src/audio/KeyStream.zig", "native/src/audio/KeySynth.zig",
    "VERSION", "LICENSE", "NOTICE", "licenses/**", "tools/rex-icons/shapes.json",
)
tasks.withType<Test>().configureEach {
    dependsOn(testThemeConfig)
    // Pull request checks pass -Pvelo.testForks so test classes run in parallel (#1168). Each test
    // JVM can hold several GB, so local runs keep Gradle's default of one fork.
    maxParallelForks = providers.gradleProperty("velo.testForks").orNull?.toInt() ?: 1
    inputs.files(robolectricSdkDir)
        .withPropertyName("robolectricSdk")
        .withPathSensitivity(PathSensitivity.NAME_ONLY)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricSdkPath.get().asFile.path)
    // Editing one of them alone, say the workflow, a native signature the tests read or the max_item_length of
    // changelog.sh, must rerun the tests.
    inputs.files(readOutsideApp.map { rootProject.file(it.removeSuffix("/**")) })
        .withPropertyName("readOutsideApp")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // The list above and the root files this script names (rootProject.file(...)) are read from this script.
    inputs.file(buildFile)
        .withPropertyName("buildScript")
        .withPathSensitivity(PathSensitivity.NONE)
    systemProperty("velo.readOutsideApp", readOutsideApp.joinToString(","))
    if (fidelityOut == null) {
        exclude("**/fidelity/FidelityCaptureTest*")
    } else {
        systemProperty("velo.fidelity.out", fidelityOut)
        systemProperty("roborazzi.test.record", "true")
        for (name in listOf("velo.fidelity.plan", "velo.fidelity.screens")) {
            providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
        }
        inputs.property("velo.fidelity.out", fidelityOut)
        outputs.upToDateWhen { false }
    }
}

// The Zig core (native/) builds libvelocore.so, linking libghostty-vt statically.
// Baseline CPUs on purpose (#337): arm64 crypto extensions are optional, and a core built with
// them dies with SIGILL on a device without them. TLS then asks for ChaCha20 first; see
// "TLS cipher" in docs/native-core.md.
val zigCoreAbis = mapOf("arm64-v8a" to "aarch64-linux-android.30", "x86_64" to "x86_64-linux-android.30")
val zigCoreTasks = zigCoreAbis.map { (abi, target) ->
    tasks.register<Exec>("zigCore_${abi.replace('-', '_')}") {
        val root = rootProject.projectDir
        val out = layout.buildDirectory.dir("zig/jniLibs/$abi").get().asFile
        inputs.dir(File(root, "native/src"))
        inputs.file(File(root, "native/build.zig"))
        inputs.file(File(root, "native/build.zig.zon"))
        outputs.dir(out)
        workingDir = File(root, "native")
        environment("ANDROID_HOME", androidComponents.sdkComponents.sdkDirectory.get().asFile.path)
        commandLine("zig", "build", "-Doptimize=ReleaseFast", "-Dtarget=$target",
            "--prefix", out.path, "--prefix-lib-dir", ".")
    }
}
val zigCore by tasks.registering { dependsOn(zigCoreTasks) }
tasks.named("preBuild") { dependsOn(zigCore) }

// The app's Tailscale node: libtailscale (tsnet as a C library) at the commit pinned in
// native/tailscale/go.mod, built with Go and the NDK (native/tailscale/build.sh).
val tailscaleTasks = zigCoreAbis.keys.map { abi ->
    tasks.register<Exec>("tailscale_${abi.replace('-', '_')}") {
        val dir = File(rootProject.projectDir, "native/tailscale")
        val out = layout.buildDirectory.dir("tailscale/jniLibs/$abi").get().asFile
        inputs.files(fileTree(dir) { include("go.mod", "go.sum", "build.sh", "**/*.go"); exclude("**/*_test.go") })
        outputs.dir(out)
        environment("ANDROID_HOME", androidComponents.sdkComponents.sdkDirectory.get().asFile.path)
        commandLine(File(dir, "build.sh").path, abi, out.path)
    }
}
val tailscale by tasks.registering { dependsOn(tailscaleTasks) }
tasks.named("preBuild") { dependsOn(tailscale) }
