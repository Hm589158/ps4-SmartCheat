// Root build file. Module configuration lives in each module's build.gradle.kts. The plugins are loaded once here:
// the Kotlin plugin's native build services cannot be shared between modules that load it separately.
plugins {
    id("com.android.application") apply false
    id("com.android.library") apply false
    id("org.jetbrains.compose") apply false
    id("org.jetbrains.kotlin.multiplatform") apply false
    id("org.jetbrains.kotlin.plugin.compose") apply false
    id("org.jetbrains.kotlin.plugin.serialization") apply false
}
