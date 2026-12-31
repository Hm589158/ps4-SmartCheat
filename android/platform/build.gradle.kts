import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

// Everything that differs between Android (JVM) and iOS (Kotlin/Native) below the UI: sockets, files, locks, the
// x86 decoder. linuxX64 is not shipped; it runs the native code and all tests on a Linux machine.

/** Rust target of native/iced for a Kotlin target. */
val rustTargets = mapOf(
    "linuxX64" to "x86_64-unknown-linux-gnu",
    "iosArm64" to "aarch64-apple-ios",
    "iosSimulatorArm64" to "aarch64-apple-ios-sim",
)
val crate = layout.projectDirectory.dir("native/iced")

fun KotlinNativeTarget.linkIced() {
    val rust = rustTargets.getValue(name)
    val build = tasks.register<Exec>("cargoBuild${name.replaceFirstChar { it.uppercase() }}") {
        description = "Builds the iced-x86 static library for $rust (needs `rustup target add $rust`)."
        workingDir(crate)
        commandLine("cargo", "build", "--release", "--locked", "--target", rust)
        if (rust.contains("ios")) environment("IPHONEOS_DEPLOYMENT_TARGET", "14.0")
        inputs.files(crate.file("Cargo.toml"), crate.file("Cargo.lock"), crate.file("src/lib.rs"))
        outputs.file(crate.file("target/$rust/release/libsmartcheat_x86.a"))
    }
    compilations.getByName("main").cinterops.create("smartcheat_x86") {
        extraOpts("-libraryPath", crate.dir("target/$rust/release").asFile.absolutePath)
        tasks.named(interopProcessingTaskName) { dependsOn(build); inputs.file(build.map { it.outputs.files.singleFile }) }
    }
}

/** The Apple linker and headers exist only on a Mac. Elsewhere the iOS code can still be type-checked, with a stub decoder. */
val onMac = org.gradle.internal.os.OperatingSystem.current().isMacOsX

kotlin {
    applyDefaultHierarchyTemplate()
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    linuxX64 { linkIced() }
    val ios = listOf(iosArm64(), iosSimulatorArm64())
    if (onMac) ios.forEach { it.linkIced() }

    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    sourceSets {
        // Per target, because each one has its own binding to the static library.
        linuxX64Main { kotlin.srcDir("src/icedMain/kotlin") }
        for (t in ios) getByName("${t.name}Main").kotlin.srcDir(if (onMac) "src/icedMain/kotlin" else "src/icedStub/kotlin")
        commonMain.dependencies {
            api(libs.okio)
            api(libs.coroutines.core)
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmMain.dependencies {
            // x86-64 decoder/formatter (MIT). Text is rendered on the phone; ps4debug-NG's disassembler sends no mnemonics.
            implementation(libs.iced.x86)
        }
    }
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
