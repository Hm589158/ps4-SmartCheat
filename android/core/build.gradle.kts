import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    applyDefaultHierarchyTemplate()
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    linuxX64()
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":platform"))
            api(libs.coroutines.core)
            api(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(project(":mockserver"))
            implementation(libs.coroutines.test)
        }
    }
}

// Benchmarks are slow and machine-dependent: excluded from `jvmTest`, run with `./gradlew :core:benchmark`.
val jvmTest = tasks.named<Test>("jvmTest") {
    exclude("**/ScanBenchmark*")
    maxParallelForks = 2 // most tests wait for the mock PS4
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register("test") {
    description = "The core tests on the JVM (what Android runs). `linuxX64Test` / `iosSimulatorArm64Test` run them natively."
    group = "verification"
    dependsOn(jvmTest)
}

tasks.register<Test>("benchmark") {
    description = "Compares Turbo / server-side / Android scan backends on an identical mock dataset."
    group = "verification"
    testClassesDirs = jvmTest.get().testClassesDirs
    classpath = jvmTest.get().classpath
    filter { includeTestsMatching("*ScanBenchmark*") }
    systemProperty("benchmark.out", layout.buildDirectory.dir("reports/benchmark").get().asFile.absolutePath)
    maxHeapSize = "1g"
    outputs.upToDateWhen { false }
    testLogging { showStandardStreams = true }
}
