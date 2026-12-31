import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * The whole user interface and app logic above :core, shared by the Android and the iOS app (Compose Multiplatform).
 * What differs between the phones is behind `Phone` and a few `expect` functions in the `platform` package.
 */
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    applyDefaultHierarchyTemplate()
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    // Not shipped: runs the interface with the renderer iOS uses (Skia) on a computer, for tests and screenshots.
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "SmartCheatKit" // the app target itself is the module SmartCheat
            isStatic = true
            binaryOption("bundleId", "com.ps4smartcheat.app.shared")
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
            api(compose.runtime)
            api(compose.foundation)
            api(compose.ui)
            api(libs.cmp.material3)
            api(libs.cmp.material.icons)
            api(libs.cmp.lifecycle.viewmodel.compose)
            api(libs.cmp.lifecycle.runtime.compose)
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.coroutines.android)
        }
        iosMain.dependencies { implementation(libs.cmp.backhandler) }

        // The user journeys (src/journeys, also run by :app on Android) with the iOS renderer.
        val skiaTest by creating {
            dependsOn(commonTest.get())
            kotlin.srcDir("src/journeys/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation(project(":mockserver"))
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }
        jvmTest {
            dependsOn(skiaTest)
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.coroutines.swing)
            }
        }
        iosTest { dependsOn(skiaTest) }
    }
}

android {
    namespace = "com.ps4smartcheat.app.shared"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named<Test>("jvmTest") {
    systemProperty("java.awt.headless", "true")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
}
