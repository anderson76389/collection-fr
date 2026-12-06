plugins {
    alias(libs.plugins.android.library)

    alias(kei.plugins.android.base)
    alias(kei.plugins.spotless)
}

val stubSources = rootProject.file("vendor/extensions-lib/stubs/v14/src/main")

android {
    namespace = "eu.kanade.tachiyomi.extensions"

    sourceSets {
        named("main") {
            manifest.srcFile(stubSources.resolve("AndroidManifest.xml"))
            java.directories.clear()
            java.directories.add(stubSources.resolve("java").absolutePath)
            kotlin.directories.clear()
            kotlin.directories.add(stubSources.resolve("java").absolutePath)
        }
    }
}

dependencies {
    compileOnly(libs.bundles.common)
}
