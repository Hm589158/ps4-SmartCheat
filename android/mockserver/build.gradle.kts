import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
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
        // The decoder in :platform also serves the emulated assembler, CPU and cross-reference search.
        commonMain.dependencies { api(project(":platform")) }
    }
}

tasks.register<JavaExec>("run") {
    description = "Starts the mock PS4 (see Main.kt). Example: --args=\"7440\""
    group = "application"
    val main = kotlin.jvm().compilations.getByName("main")
    classpath(main.output.allOutputs, main.runtimeDependencyFiles)
    mainClass.set("com.ps4smartcheat.mockserver.MainKt")
    standardInput = System.`in`
}
