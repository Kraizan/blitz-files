plugins {
    alias(libs.plugins.android.application)
}

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.File
import java.util.Properties
import javax.inject.Inject

abstract class CargoBuildTask @Inject constructor(private val execOps: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Input
    abstract val release: Property<Boolean>

    @get:Input
    abstract val minApi: Property<Int>

    @get:Input
    abstract val ndkVersionName: Property<String>

    @get:Input
    abstract val abis: MapProperty<String, String>

    /** The folder a test build is held to, or empty. */
    @get:Input
    abstract val testRoot: Property<String>

    @get:Internal
    abstract val crateDir: DirectoryProperty

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    /** -Pblitz.cargoBin, where cargo isn't to be looked for. */
    @get:Internal
    abstract val cargoBin: Property<String>

    @get:Internal
    abstract val targetDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    /**
     * The folder of the cargo to use: the one asked for, or else rustup's, which has the Android
     * targets, or else the first on the PATH.
     */
    private fun findCargo(name: String): File {
        val home = File(System.getProperty("user.home"))
        val path = System.getenv("PATH").orEmpty().split(File.pathSeparator).map(::File)
        val rustup = name.replace("cargo", "rustup")
        val asked = cargoBin.orNull?.let(::File)
        val usual = listOfNotNull(
            System.getenv("CARGO_HOME")?.let { File(it, "bin") }, File(home, ".cargo/bin"),
            // Homebrew's rustup is not linked onto the PATH.
            File("/opt/homebrew/opt/rustup/bin"), File("/usr/local/opt/rustup/bin"))
        val found = if (asked != null) listOf(asked)
            else path.filter { it.resolve(rustup).isFile } + usual + path
        return found.firstOrNull { it.resolve(name).isFile } ?: throw GradleException(
            "cargo was not found. Install Rust with rustup (https://rustup.rs), add the targets " +
                "with: rustup target add ${abis.get().values.joinToString(" ")} and put cargo " +
                "on the PATH, or pass -Pblitz.cargoBin=<folder>.")
    }

    @TaskAction
    fun build() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val windows = System.getProperty("os.name").startsWith("Windows")
        val exe = if (windows) ".exe" else ""
        val prebuilt = ndkDir.get().asFile.resolve("toolchains/llvm/prebuilt")
        // One folder, named for the computer the NDK was made for.
        val llvm = prebuilt.listFiles()?.firstOrNull { it.isDirectory }?.resolve("bin")
            ?: throw GradleException("No Android NDK ${ndkVersionName.get()} at " +
                "${ndkDir.get().asFile}. Install it with: sdkmanager " +
                "\"ndk;${ndkVersionName.get()}\"")
        val bin = findCargo("cargo$exe")
        abis.get().forEach { (abi, target) ->
            val linkerVar = "CARGO_TARGET_" + target.uppercase().replace('-', '_') + "_LINKER"
            // The NDK names its 32-bit ARM compiler differently from Rust's target.
            val clang = target.replace("armv7-", "armv7a-")
            execOps.exec {
                workingDir = crateDir.get().asFile
                environment("PATH", bin.path + ":" + System.getenv("PATH"))
                environment("CARGO_TARGET_DIR", targetDir.get().asFile.path)
                // Symbols stay for the bundle; Gradle strips what goes on a phone.
                environment("CARGO_PROFILE_RELEASE_STRIP", "false")
                environment(linkerVar,
                    llvm.resolve("$clang${minApi.get()}-clang${if (windows) ".cmd" else ""}").path)
                // Never inherited from the shell: only the property may confine a build.
                environment.remove("BLITZ_TEST_ROOT")
                if (testRoot.get().isNotEmpty()) environment("BLITZ_TEST_ROOT", testRoot.get())
                val args = mutableListOf(bin.resolve("cargo$exe").path, "build", "--locked", "--lib", "--target", target)
                if (release.get()) args += "--release"
                commandLine(args)
            }
            val profile = if (release.get()) "release" else "debug"
            targetDir.get().asFile.resolve("$target/$profile/libblitz.so")
                .copyTo(out.resolve("$abi/libblitz.so"), overwrite = true)
        }
    }
}

// -PtestRoot=<folder> makes a debug build that can't reach anything but that folder.
val testBuildRoot: String? = providers.gradleProperty("testRoot").orNull
if (testBuildRoot != null) {
    val below = Regex("/storage/emulated/0/BlitzBench/ops-test(/[A-Za-z0-9_-][A-Za-z0-9 _.-]*)+")
    if (!below.matches(testBuildRoot)) throw GradleException(
        "testRoot must be a folder below /storage/emulated/0/BlitzBench/ops-test, not '$testBuildRoot'")
}

// The release key, kept outside the project. Without it a release build comes out unsigned,
// never signed with the debug key. Test builds keep the debug key.
val signingFile = File(providers.gradleProperty("blitz.signingDir").orNull
    ?: "${System.getProperty("user.home")}/.blitzfiles-signing", "keystore.properties")
val signing = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use(::load) }

private val phoneAbis = listOf("arm64-v8a", "armeabi-v7a")
// One variant makes both the APK and the bundle, so what is asked for decides what goes in.
val asked = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
val bundling = asked.any { it.startsWith("bundle") }
if (bundling && asked.any { it.startsWith("assemble") || it.startsWith("install") }) {
    throw GradleException("Build the App Bundle by itself: APKs are split, and it is not.")
}

android {
    namespace = "app.blitzfiles"
    compileSdk = 36
    buildToolsVersion = "37.0.0"
    ndkVersion = "29.0.14206865"

    lint {
        disable += "GestureBackNavigation"
        // A colour, drawable or string id passed as the value, or the other way round, crashes
        // when the view is made.
        error += listOf("ResourceType", "ResourceAsColor")
    }

    defaultConfig {
        applicationId = "app.blitzfiles"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 30
        targetSdk = 36
        versionCode = 9
        versionName = "0.7.0"

        vectorDrawables.useSupportLibrary = true

        buildConfigField("String", "TEST_ROOT", "\"\"")
        buildConfigField("String", "TEST_LABEL", "\"\"")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    // Only Kotlin reflection, coroutine debugging and build tools read these, and the app uses
    // none of them. Keeps the APK small.
    packaging {
        resources.excludes += listOf("kotlin/**", "DebugProbesKt.bin", "META-INF/*.version")
        // Compressed in the APK and unpacked at install, which keeps the download small.
        jniLibs.useLegacyPackaging = true
        // Compressed too, for the size of the audio player's library. Android
        // unpacks it once, at install.
        dex.useLegacyPackaging = true
    }

    // The app is in English only; the libraries' other languages would never show.
    androidResources {
        localeFilters += "en"
    }

    signingConfigs {
        if (signingFile.isFile) create("release") {
            storeFile = File(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    // An APK for each kind of processor, so that a phone downloads only its own library. The App
    // Bundle is split by Play, and names what it holds with abiFilters below.
    splits {
        abi {
            isEnable = !bundling
            reset()
            include(*(phoneAbis + "x86_64").toTypedArray())
            isUniversalApk = false
        }
    }

    buildTypes {
        getByName("debug") {
            if (bundling) ndk { abiFilters.addAll(phoneAbis + "x86_64") }
            if (testBuildRoot != null) {
                buildConfigField("String", "TEST_ROOT", "\"$testBuildRoot\"")
                buildConfigField("String", "TEST_LABEL", "\"TEST BUILD\"")
                // An app of its own, beside the real one, which it can then never replace.
                applicationIdSuffix = ".test"
                manifestPlaceholders["appLabel"] = "Blitz TEST"
            }
        }

        getByName("release") {
            // The APKs that are passed around are for phones; the App Bundle has x86_64 too.
            ndk {
                if (bundling) abiFilters.addAll(phoneAbis + "x86_64")
                // Kept in the bundle for Play's crash reports, and out of what is installed.
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

dependencies {
    implementation(libs.androidx.recyclerview)
    // The audio player. Only what AudioPlayer.kt names stays in the release.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.profileinstaller)
    testImplementation(libs.junit)
}

// Leaves the run-time null checks of parameters out, which saves space.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.freeCompilerArgs.addAll("-Xno-param-assertions", "-Xno-call-assertions",
        "-Xno-receiver-assertions")
}

androidComponents {
    // x86_64 is for emulators, which run test builds.
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.filter { output -> output.filters.any { it.identifier == "x86_64" } }
            .forEach { it.enabled.set(false) }
    }
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val task = tasks.register<CargoBuildTask>("cargoBuild$name") {
            val crate = rootProject.layout.projectDirectory.dir("native")
            val core = rootProject.layout.projectDirectory.dir("native/core")
            crateDir.set(crate)
            sources.from(
                crate.dir("src"),
                crate.file("Cargo.toml"),
                crate.file("Cargo.lock"),
                crate.dir(".cargo"),
                core.dir("src"),
                core.file("Cargo.toml"),
                crate.dir("ops/src"),
                crate.file("ops/Cargo.toml")
            )
            val confinedTo = testBuildRoot?.takeIf { variant.buildType == "debug" }.orEmpty()
            testRoot.set(confinedTo)
            release.set(variant.buildType != "debug")
            minApi.set(30)
            ndkVersionName.set("29.0.14206865")
            abis.set(mapOf("arm64-v8a" to "aarch64-linux-android",
                "armeabi-v7a" to "armv7-linux-androideabi", "x86_64" to "x86_64-linux-android"))
            ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
            cargoBin.set(providers.gradleProperty("blitz.cargoBin"))
            targetDir.set(layout.buildDirectory.dir(
                if (confinedTo.isEmpty()) "cargo" else "cargo-test-root"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(task, CargoBuildTask::outputDir)
        if (variant.buildType == "release" && !signingFile.isFile) {
            val note = "No release key at $signingFile: this release build is UNSIGNED and " +
                "can't be installed until it is signed."
            tasks.matching { it.name == "assemble$name" || it.name == "bundle$name" }.configureEach {
                doLast { logger.warn(note) }
            }
        }
    }
}
