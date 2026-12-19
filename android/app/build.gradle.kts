import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.process.ExecOperations
import java.util.Properties
import javax.inject.Inject

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The Rust workspace is the parent of this Gradle project.
val workspaceDir: File = rootDir.parentFile
val exe = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
val cargoPath = File(System.getProperty("user.home"), ".cargo/bin/cargo$exe").takeIf { it.exists() }?.path ?: "cargo"
val ndkVersionPinned = "28.2.13676358"

/**
 * The release signing key, from android/keystore.properties (never committed) or, on CI, from
 * environment variables. Without one, release builds are signed with the debug key so they can
 * still be installed for testing; the release workflow refuses to publish those.
 */
val releaseKey: Map<String, String>? = run {
    val file = rootProject.file("keystore.properties")
    val props = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }
    fun value(prop: String, env: String) = props.getProperty(prop) ?: System.getenv(env)
    val store = value("storeFile", "CHECKSUM_KEYSTORE") ?: return@run null
    mapOf(
        "storeFile" to rootProject.file(store).path,
        "storePassword" to (value("storePassword", "CHECKSUM_KEYSTORE_PASSWORD") ?: error("No keystore password")),
        "keyAlias" to (value("keyAlias", "CHECKSUM_KEY_ALIAS") ?: "checksum"),
        "keyPassword" to (value("keyPassword", "CHECKSUM_KEY_PASSWORD") ?: error("No key password")),
    )
}

android {
    namespace = "app.dac"
    // 2026 AndroidX (Compose BOM 2026.12) needs API 37.1 to compile against; targetSdk stays 36.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = ndkVersionPinned

    defaultConfig {
        applicationId = "app.dac"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        if (releaseKey != null) create("release") {
            storeFile = file(releaseKey.getValue("storeFile"))
            storePassword = releaseKey.getValue("storePassword")
            keyAlias = releaseKey.getValue("keyAlias")
            keyPassword = releaseKey.getValue("keyPassword")
        }
    }

    buildTypes {
        // the Rust core is built for these ABIs only (cargoNdk below); native libraries from
        // dependencies (ONNX Runtime, JNA) are kept to the same, so the APK carries no dead weight
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }   // phones and the emulator
        release {
            // phones only; -PemulatorToo adds x86_64 to try a release build on the emulator
            ndk { abiFilters += if (project.hasProperty("emulatorToo")) listOf("arm64-v8a", "x86_64") else listOf("arm64-v8a") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (releaseKey != null) "release" else "debug")
        }
    }

    buildFeatures {
        compose = true
    }

    // the unit tests cover the app's own logic in plain Kotlin; anything that calls into the
    // Rust library is tested in Rust
    testOptions { unitTests.isReturnDefaultValues = true }

    // native libraries stored compressed (ONNX Runtime for Checksum Reader is ~40 MB raw, ~15 MB
    // packed); unpacked once at install. The Play Store's bundles send each phone one ABI.
    packaging { jniLibs { useLegacyPackaging = true } }
    // the reader's models barely compress (they're floats): stored as they are, read without unpacking
    androidResources { noCompress += "ort" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

/** Builds libdac.so for each ABI with cargo-ndk (always optimised: Ed25519 is slow unoptimised). */
abstract class CargoNdkTask : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:InputFiles abstract val sources: ConfigurableFileCollection
    @get:Input abstract val cargo: Property<String>
    @get:Input abstract val workspace: Property<String>
    @get:Input abstract val ndkDir: Property<String>
    @get:Input abstract val abis: ListProperty<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun build() {
        val args = mutableListOf("ndk")
        abis.get().forEach { args += listOf("-t", it) }
        args += listOf("-P", "26", "-o", outDir.get().asFile.path, "build", "--release", "-p", "dac-app")
        exec.exec {
            workingDir(workspace.get())
            executable(cargo.get())
            args(args)
            environment("ANDROID_NDK_HOME", ndkDir.get())
        }
    }
}

/** Generates the Kotlin bindings from the built library (UniFFI library mode). */
abstract class UniffiBindgenTask : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:InputDirectory abstract val libs: DirectoryProperty
    @get:Input abstract val cargo: Property<String>
    @get:Input abstract val workspace: Property<String>
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val lib = libs.get().asFile.walk().first { it.name == "libdac.so" }
        exec.exec {
            workingDir(workspace.get())
            executable(cargo.get())
            args(
                "run", "-q", "-p", "uniffi-bindgen", "--",
                "generate", "--library", lib.path, "--language", "kotlin",
                "--out-dir", outDir.get().asFile.path, "--no-format",
            )
        }
    }
}

/** Puts the licence files the app shows in Settings into its assets, under licences/. */
abstract class LicenceAssetsTask : DefaultTask() {
    @get:InputFiles abstract val files: ConfigurableFileCollection
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = outDir.get().asFile.resolve("licences").apply { deleteRecursively(); mkdirs() }
        files.forEach { it.copyTo(dir.resolve(it.name)) }
    }
}

val licenceAssets = tasks.register<LicenceAssetsTask>("licenceAssets") {
    files.from(File(workspaceDir, "LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.md"), rootProject.file("third_party/rust-crates.txt"))
    outDir.set(layout.buildDirectory.dir("generated/licences"))
}

val sdkDir: File = extensions.getByType(ApplicationAndroidComponentsExtension::class.java).sdkComponents.sdkDirectory.get().asFile

val cargoNdk = tasks.register<CargoNdkTask>("cargoNdk") {
    sources.from(fileTree(workspaceDir) {
        include("core/src/**", "app/src/**", "Cargo.toml", "Cargo.lock", "core/Cargo.toml", "app/Cargo.toml")
    })
    cargo.set(cargoPath)
    workspace.set(workspaceDir.path)
    ndkDir.set(File(sdkDir, "ndk/$ndkVersionPinned").path)
    // arm64 for phones, x86_64 for the emulator. Add "armeabi-v7a" for old 32-bit phones.
    abis.set(listOf("arm64-v8a", "x86_64"))
    outDir.set(layout.buildDirectory.dir("rust/jniLibs"))
}

val uniffiBindgen = tasks.register<UniffiBindgenTask>("uniffiBindgen") {
    libs.set(cargoNdk.flatMap { it.outDir })
    cargo.set(cargoPath)
    workspace.set(workspaceDir.path)
    outDir.set(layout.buildDirectory.dir("generated/uniffi"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoNdk, CargoNdkTask::outDir)
        variant.sources.java?.addGeneratedSourceDirectory(uniffiBindgen, UniffiBindgenTask::outDir)
        variant.sources.assets?.addGeneratedSourceDirectory(licenceAssets, LicenceAssetsTask::outDir)
    }
}

dependencies {
    // plugins: the contract, and each plugin compiled in (enabled or not per phone, in Settings)
    implementation(project(":plugin-api"))
    implementation(project(":plugins:receipts"))
    implementation(project(":plugins:upi"))
    implementation(project(":plugins:cloud"))
    implementation(project(":plugins:splitwise"))
    // cloud file sync in the background (about every 15 minutes, only with a connection)
    implementation("androidx.work:work-runtime-ktx:2.11.0")
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // UniFFI's generated Kotlin calls into libdac.so through JNA.
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // QR: generate with zxing core, scan with the embedded scanner (no Play Services).
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
